package hosts

import (
	"context"
	"log/slog"
	"sync"
	"time"

	"github.com/chinmay28/hostman/server/internal/store"
)

// Poll cadence. Hosts are polled slowly in the background and quickly while
// someone is watching them in the UI.
const (
	tickInterval    = 5 * time.Second
	idleInterval    = 30 * time.Second
	watchedInterval = 5 * time.Second
	watchWindow     = 45 * time.Second
	probeTimeout    = 25 * time.Second
	pruneInterval   = time.Hour
	retention       = 24 * time.Hour
)

// Poller samples every host on a schedule and prunes old telemetry.
type Poller struct {
	svc *Service
	db  *store.DB
	log *slog.Logger

	mu       sync.Mutex
	lastPoll map[int64]time.Time
	watched  map[int64]time.Time
	inFlight map[int64]bool
	// held is until when each host is to be left alone; see Hold.
	held map[int64]time.Time
}

// NewPoller creates a poller; call Run to start it.
func NewPoller(svc *Service, db *store.DB, log *slog.Logger) *Poller {
	return &Poller{
		svc:      svc,
		db:       db,
		log:      log,
		lastPoll: map[int64]time.Time{},
		watched:  map[int64]time.Time{},
		inFlight: map[int64]bool{},
		held:     map[int64]time.Time{},
	}
}

// Watch marks a host as actively viewed, raising its poll rate for a while.
func (p *Poller) Watch(hostID int64) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.watched[hostID] = time.Now()
}

// Hold leaves a host alone for a while: no poll of it starts until d has
// passed or Release is called. It is for a host that has just been told to
// sleep, shut down or reboot.
//
// The probe is not a bystander to a suspend. It runs df, df asks every mounted
// filesystem how full it is, and where one of them is a FUSE mount — an NTFS
// disk, most often — whose own process the kernel has already frozen, that df
// waits for an answer that cannot come and cannot itself be frozen. The kernel
// then gives the suspend up. So the machine HostMan asked to sleep was being
// kept awake by HostMan asking how it was.
//
// A later Hold replaces an earlier one. A poll already under way is not
// stopped; it started before the host was asked to go.
func (p *Poller) Hold(hostID int64, d time.Duration) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.held[hostID] = time.Now().Add(d)
}

// Release ends a Hold early, for when the host is wanted back: there is no
// point waiting out the quiet after sending it a wake packet.
func (p *Poller) Release(hostID int64) {
	p.mu.Lock()
	defer p.mu.Unlock()
	delete(p.held, hostID)
}

// Held reports whether a host is being left alone right now.
func (p *Poller) Held(hostID int64) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	until, ok := p.held[hostID]
	return ok && time.Now().Before(until)
}

// Run polls until ctx is cancelled.
func (p *Poller) Run(ctx context.Context) {
	ticker := time.NewTicker(tickInterval)
	defer ticker.Stop()
	pruneTicker := time.NewTicker(pruneInterval)
	defer pruneTicker.Stop()

	p.sweep(ctx)
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			p.sweep(ctx)
		case <-pruneTicker.C:
			p.prune(ctx)
		}
	}
}

func (p *Poller) sweep(ctx context.Context) {
	hosts, err := p.db.ListHosts(ctx)
	if err != nil {
		p.log.Error("poller: list hosts", "err", err)
		return
	}
	for _, h := range hosts {
		if !p.claim(h.ID) {
			continue
		}
		go func(h *store.Host) {
			defer p.release(h.ID)
			probeCtx, cancel := context.WithTimeout(ctx, probeTimeout)
			defer cancel()
			if _, err := p.svc.Probe(probeCtx, h); err != nil && ctx.Err() == nil {
				p.log.Debug("poller: probe failed", "host", h.Name, "err", err)
			}
		}(h)
	}
}

// claim reports whether the host is due for a poll and reserves it if so.
func (p *Poller) claim(hostID int64) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.inFlight[hostID] {
		return false
	}
	if until, ok := p.held[hostID]; ok {
		if time.Now().Before(until) {
			return false
		}
		delete(p.held, hostID)
	}
	interval := idleInterval
	if seen, ok := p.watched[hostID]; ok {
		if time.Since(seen) <= watchWindow {
			interval = watchedInterval
		} else {
			delete(p.watched, hostID)
		}
	}
	if last, ok := p.lastPoll[hostID]; ok && time.Since(last) < interval {
		return false
	}
	p.lastPoll[hostID] = time.Now()
	p.inFlight[hostID] = true
	return true
}

func (p *Poller) release(hostID int64) {
	p.mu.Lock()
	defer p.mu.Unlock()
	delete(p.inFlight, hostID)
}

func (p *Poller) prune(ctx context.Context) {
	n, err := p.db.PruneSamples(ctx, time.Now().Add(-retention))
	if err != nil {
		p.log.Error("poller: prune samples", "err", err)
		return
	}
	if n > 0 {
		p.log.Debug("poller: pruned samples", "rows", n)
	}
}
