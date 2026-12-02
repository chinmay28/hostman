package powersched

import (
	"context"
	"fmt"
	"log/slog"
	"sync"
	"time"

	"github.com/chinmay28/hostman/server/internal/store"
)

// FromStore reads a schedule out of its stored form.
func FromStore(p *store.PowerSchedule) Schedule {
	return Schedule{SleepAt: ClockAt(p.SleepAt), WakeAt: ClockAt(p.WakeAt), Days: Days(p.Days) & EveryDay}
}

// ToStore is the schedule in its stored form, for one host.
func (s Schedule) ToStore(hostID int64) *store.PowerSchedule {
	return &store.PowerSchedule{HostID: hostID, SleepAt: s.SleepAt.Minutes(), WakeAt: s.WakeAt.Minutes(), Days: int(s.Days)}
}

// Actor does to a host what a schedule asks. Both are what the buttons on the
// host's page do, with everything that goes with them; an error is why the
// host could not be asked, in words fit to show.
type Actor interface {
	// Sleep puts a host that is answering to sleep.
	Sleep(ctx context.Context, h *store.Host) error
	// Wake sends for a host that is not answering. No error means the
	// packet left, not that the machine woke.
	Wake(ctx context.Context, h *store.Host) error
}

// Store is the part of the database the runner reads and writes.
type Store interface {
	ListPowerSchedules(ctx context.Context) ([]*store.PowerSchedule, error)
	GetHost(ctx context.Context, id int64) (*store.Host, error)
	RecordPowerScheduleRun(ctx context.Context, hostID int64, action string, at time.Time, failure string) error
}

const (
	// tickInterval is how often the schedules are looked at. An event runs
	// within this long of its minute.
	tickInterval = 20 * time.Second
	// MaxLate is how long after its minute an event is still worth running.
	// Past that it is dropped: a HostMan that was itself off, or asleep on a
	// laptop, should not put a machine to sleep at ten in the morning
	// because it missed eleven the night before.
	MaxLate = 5 * time.Minute
	// actTimeout bounds one sleep or wake.
	actTimeout = 45 * time.Second
	// VerifyAfter is how long after a host accepts a sleep it is looked at
	// again to see whether it went. It has to be longer than the quiet the
	// poller gives a host on its way down, plus a poll.
	VerifyAfter = 3 * time.Minute
)

// Runner acts on every host's schedule as its times come round. It keeps no
// schedules itself: each look reads them from the store, so one that was set,
// changed or removed a moment ago is the one that counts.
type Runner struct {
	DB    Store
	Actor Actor
	Log   *slog.Logger

	// last is the moment up to which events have been run.
	last time.Time

	// asked holds the sleeps hosts accepted that have not yet been looked at
	// again, by host.
	mu    sync.Mutex
	asked map[int64]Event
}

// Run looks at the schedules until ctx is cancelled. Nothing that fell due
// before Run started is run.
func (r *Runner) Run(ctx context.Context) {
	ticker := time.NewTicker(tickInterval)
	defer ticker.Stop()
	r.Tick(ctx, time.Now())
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			r.Tick(ctx, time.Now())
		}
	}
}

// Tick runs what fell due since the last Tick and up to now, on now's own
// clock, and returns when it has all been done. The first Tick only marks the
// start. Each host gets at most one action — the latest it is owed — and
// nothing more than MaxLate old. Tick is not safe to call concurrently.
//
// A host that accepted a sleep is looked at again VerifyAfter later. One that
// is answering then did not go — a suspend can be accepted and still fail, in
// the kernel, half a minute on — and its record is changed to say so, since
// "put to sleep" on the page of a machine that is wide awake is worse than
// nothing.
func (r *Runner) Tick(ctx context.Context, now time.Time) {
	from := r.last
	r.last = now
	// The first look, or a clock that was set back: nothing is owed.
	if from.IsZero() || !now.After(from) {
		return
	}
	if earliest := now.Add(-MaxLate); from.Before(earliest) {
		from = earliest
	}
	schedules, err := r.DB.ListPowerSchedules(ctx)
	if err != nil {
		r.Log.Error("power schedule: list", "err", err)
		return
	}
	r.verify(ctx, schedules, now)
	var wg sync.WaitGroup
	for _, p := range schedules {
		event, due := FromStore(p).Latest(from, now)
		if !due {
			continue
		}
		wg.Add(1)
		go func() {
			defer wg.Done()
			r.act(ctx, p.HostID, event)
		}()
	}
	wg.Wait()
}

// verify looks again at the hosts whose sleep is old enough to judge.
func (r *Runner) verify(ctx context.Context, schedules []*store.PowerSchedule, now time.Time) {
	r.mu.Lock()
	var due []Event
	var hosts []int64
	for hostID, e := range r.asked {
		if !now.Before(e.At.Add(VerifyAfter)) {
			due, hosts = append(due, e), append(hosts, hostID)
			delete(r.asked, hostID)
		}
	}
	r.mu.Unlock()

	for i, hostID := range hosts {
		e := due[i]
		// Only where the record still says that sleep went well: a schedule
		// changed or removed since has nothing to correct.
		var current *store.PowerSchedule
		for _, p := range schedules {
			if p.HostID == hostID {
				current = p
			}
		}
		if current == nil || current.LastAction != string(Sleep) || current.LastError != "" ||
			current.LastAt == nil || !current.LastAt.Equal(e.At) {
			continue
		}
		h, err := r.DB.GetHost(ctx, hostID)
		if err != nil || h.Status != store.StatusOnline {
			continue
		}
		failure := fmt.Sprintf("%s accepted it and was still answering %s later, so it did not go to sleep. "+
			"Its own log says why: journalctl -b -u systemd-suspend", h.Name, shortly(VerifyAfter))
		r.Log.Warn("power schedule: sleep did not take", "host", h.Name)
		if err := r.DB.RecordPowerScheduleRun(ctx, hostID, string(Sleep), e.At, failure); err != nil {
			r.Log.Error("power schedule: record run", "host", h.Name, "err", err)
		}
	}
}

// shortly is a short wait in words.
func shortly(d time.Duration) string {
	if m := int(d.Minutes()); m > 1 {
		return fmt.Sprintf("%d minutes", m)
	}
	return "a minute"
}

// act runs one event against one host and records how it went.
func (r *Runner) act(ctx context.Context, hostID int64, e Event) {
	ctx, cancel := context.WithTimeout(ctx, actTimeout)
	defer cancel()
	h, err := r.DB.GetHost(ctx, hostID)
	if err != nil {
		r.Log.Error("power schedule: read host", "host", hostID, "err", err)
		return
	}

	var failure string
	switch {
	case e.Action == Wake && h.Status == store.StatusOnline:
		// Awake already: there is nothing to do and nothing to report.
		return
	case e.Action == Wake:
		if err := r.Actor.Wake(ctx, h); err != nil {
			failure = err.Error()
		}
	case h.IsSelf:
		failure = fmt.Sprintf("HostMan runs on %s, and would not be there to wake it", h.Name)
	case h.Status != store.StatusOnline:
		failure = fmt.Sprintf("%s was not answering, so it could not be asked to sleep", h.Name)
	default:
		if err := r.Actor.Sleep(ctx, h); err != nil {
			failure = err.Error()
		} else {
			r.mu.Lock()
			if r.asked == nil {
				r.asked = map[int64]Event{}
			}
			r.asked[hostID] = e
			r.mu.Unlock()
		}
	}

	if failure == "" {
		r.Log.Info("power schedule: ran", "host", h.Name, "action", string(e.Action))
	} else {
		r.Log.Warn("power schedule: did not run", "host", h.Name, "action", string(e.Action), "why", failure)
	}
	// Detached: the record matters most when ctx is what ran out.
	recCtx, cancelRec := context.WithTimeout(context.WithoutCancel(ctx), 5*time.Second)
	defer cancelRec()
	if err := r.DB.RecordPowerScheduleRun(recCtx, hostID, string(e.Action), e.At, failure); err != nil {
		r.Log.Error("power schedule: record run", "host", h.Name, "err", err)
	}
}
