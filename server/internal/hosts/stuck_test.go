package hosts

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"testing"

	"github.com/chinmay28/hostman/server/internal/store"
)

// A host that lets HostMan in and then says nothing is on and hung, and its
// page should say that rather than quote a timeout.
func TestAProbeThatRanOutOfTimeIsAStuckHost(t *testing.T) {
	h := &store.Host{Name: "tower"}
	err := stuck(h, fmt.Errorf("run probe: %w", context.DeadlineExceeded))
	if !errors.Is(err, ErrStuck) {
		t.Fatalf("err = %v, want ErrStuck", err)
	}
	for _, want := range []string{"tower", "switched on", "hung"} {
		if !strings.Contains(err.Error(), want) {
			t.Errorf("%q does not mention %q", err, want)
		}
	}
	if strings.Contains(err.Error(), "137") || strings.Contains(err.Error(), "deadline") {
		t.Errorf("%q still reads like a timeout", err)
	}
}

// Anything else the probe says is passed on as it is.
func TestOtherProbeFailuresAreLeftAlone(t *testing.T) {
	cause := errors.New("probe returned no recognizable output")
	if got := stuck(&store.Host{Name: "tower"}, cause); got != cause {
		t.Errorf("stuck = %v, want the error untouched", got)
	}
	if got := stuck(&store.Host{Name: "tower"}, context.Canceled); !errors.Is(got, context.Canceled) || errors.Is(got, ErrStuck) {
		t.Errorf("a cancelled probe became %v", got)
	}
}
