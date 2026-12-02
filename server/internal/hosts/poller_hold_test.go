package hosts

import (
	"testing"
	"testing/synctest"
	"time"
)

// A host that has just been told to sleep is not polled while it goes: the
// probe's df is what stopped one suspending. Polling picks up by itself when
// the hold runs out.
func TestAHeldHostIsNotPolledUntilTheHoldRunsOut(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		p := NewPoller(nil, nil, nil)
		if !p.claim(1) {
			t.Fatal("a host that is due was not polled")
		}
		p.release(1)

		p.Hold(1, 90*time.Second)
		for waited := time.Duration(0); waited < 90*time.Second; waited += 10 * time.Second {
			if p.claim(1) {
				t.Fatalf("polled %v into a 90s hold", waited)
			}
			// Watching the host's page raises the poll rate, and must
			// not raise it past the hold.
			p.Watch(1)
			time.Sleep(10 * time.Second)
		}
		if !p.claim(1) {
			t.Error("not polled once the hold had run out")
		}
	})
}

func TestAHoldIsOneHostsOnly(t *testing.T) {
	p := NewPoller(nil, nil, nil)
	p.Hold(1, time.Minute)
	if !p.claim(2) {
		t.Error("holding one host stopped another being polled")
	}
}

// Sending a wake packet ends the hold: the host is wanted back, and the first
// poll that reaches it is how anyone finds out it is.
func TestReleaseEndsAHoldEarly(t *testing.T) {
	p := NewPoller(nil, nil, nil)
	p.Hold(1, time.Minute)
	p.Release(1)
	if !p.claim(1) {
		t.Error("still held after Release")
	}
	p.release(1)
	p.Release(1) // nothing held, and no harm in saying so
}

// The newest instruction counts, shorter or longer.
func TestALaterHoldReplacesAnEarlierOne(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		p := NewPoller(nil, nil, nil)
		p.Hold(1, time.Hour)
		p.Hold(1, time.Minute)
		time.Sleep(time.Minute)
		if !p.claim(1) {
			t.Error("the earlier, longer hold was still in force")
		}
	})
}
