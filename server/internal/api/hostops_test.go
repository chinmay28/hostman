package api

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"github.com/chinmay28/hostman/server/internal/hostops"
	"github.com/chinmay28/hostman/server/internal/store"
	"github.com/chinmay28/hostman/server/internal/wol"
	"io"
	"mime"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// These cover the answers the API gives on its own — the ones that come back
// before anything connects to a host. What happens on the host is the hostops
// package's business, and is tested there against a real filesystem.

// newHost creates a host row to hang requests off.
func newHost(t *testing.T, h http.Handler) int64 {
	t.Helper()
	w := do(t, h, "POST", "/api/hosts", `{"name":"pi","address":"nakedpi.local","username":"chinmay"}`)
	if w.Code != http.StatusCreated {
		t.Fatalf("create host: %d %s", w.Code, w.Body)
	}
	return decode[hostView](t, w).ID
}

func TestFileRequestsValidateThePath(t *testing.T) {
	_, h := testServer(t, "")
	id := newHost(t, h)

	cases := []struct{ name, method, path, body string }{
		{"read without a path", "GET", "/api/hosts/%d/files/content", ""},
		{"read a relative path", "GET", "/api/hosts/%d/files/content?path=etc/hosts", ""},
		{"read a home-relative path", "GET", "/api/hosts/%d/files/content?path=~/.bashrc", ""},
		{"download without a path", "GET", "/api/hosts/%d/files/download", ""},
		{"download a relative path", "GET", "/api/hosts/%d/files/download?path=etc/hosts", ""},
		{"delete without a path", "DELETE", "/api/hosts/%d/files", ""},
		{"usage without a path", "GET", "/api/hosts/%d/files/usage", ""},
		{"usage of a relative path", "GET", "/api/hosts/%d/files/usage?path=pi-apps", ""},
		{"write without a path", "PUT", "/api/hosts/%d/files/content", `{"path":"","content":"x"}`},
		{"write a relative path", "PUT", "/api/hosts/%d/files/content", `{"path":"etc/hosts","content":"x"}`},
		{"mkdir with a relative path", "POST", "/api/hosts/%d/files/mkdir", `{"path":"tmp/x"}`},
		{"rename to a relative path", "POST", "/api/hosts/%d/files/rename", `{"path":"/tmp/a","to":"b"}`},
		{"rename from nothing", "POST", "/api/hosts/%d/files/rename", `{"path":"","to":"/tmp/b"}`},
		{"an unknown field", "POST", "/api/hosts/%d/files/mkdir", `{"path":"/tmp/x","mode":"755"}`},
		{"chmod with a relative path", "POST", "/api/hosts/%d/files/chmod", `{"path":"tmp/x","mode":"755"}`},
		{"chmod with no mode", "POST", "/api/hosts/%d/files/chmod", `{"path":"/tmp/x","mode":""}`},
		{"chmod with a symbolic mode", "POST", "/api/hosts/%d/files/chmod", `{"path":"/tmp/x","mode":"u+x"}`},
		{"chmod with a mode that is not octal", "POST", "/api/hosts/%d/files/chmod", `{"path":"/tmp/x","mode":"888"}`},
		{"chmod with a mode carrying a command", "POST", "/api/hosts/%d/files/chmod", `{"path":"/tmp/x","mode":"755;reboot"}`},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			w := do(t, h, tc.method, fmt.Sprintf(tc.path, id), tc.body)
			if w.Code != http.StatusBadRequest {
				t.Fatalf("status = %d, want 400 (body %s)", w.Code, w.Body)
			}
			if decode[apiError](t, w).Error == "" {
				t.Error("a 400 should say what was wrong with the request")
			}
		})
	}
}

// A download is described to the browser as a file to save and nothing else:
// under its own name however that name is spelled, with a length when one is
// known, and never as something to render on HostMan's origin.
func TestDownloadHeadersDescribeAFileToSave(t *testing.T) {
	stamp := time.Date(2026, 11, 3, 9, 30, 0, 0, time.UTC)

	h := http.Header{}
	setDownloadHeaders(h, &hostops.Download{Name: "page.html", Size: 1234, ModifiedAt: stamp})
	want := map[string]string{
		"Content-Type":           "application/octet-stream",
		"X-Content-Type-Options": "nosniff",
		"Content-Disposition":    "attachment; filename=page.html",
		"Content-Length":         "1234",
		"Last-Modified":          "Tue, 03 Nov 2026 09:30:00 GMT",
		"Cache-Control":          "no-store",
	}
	for name, value := range want {
		if got := h.Get(name); got != value {
			t.Errorf("%s = %q, want %q", name, got, value)
		}
	}

	// An archive has no length to promise and no time worth giving.
	h = http.Header{}
	setDownloadHeaders(h, &hostops.Download{Name: "trip photos.tar", Size: -1, Archive: true})
	if got := h.Get("Content-Type"); got != "application/x-tar" {
		t.Errorf("Content-Type = %q, want a tar", got)
	}
	if got := h.Get("Content-Disposition"); got != `attachment; filename="trip photos.tar"` {
		t.Errorf("Content-Disposition = %q, want the name quoted", got)
	}
	if h.Get("Content-Length") != "" || h.Get("Last-Modified") != "" {
		t.Errorf("headers = %v, want no length and no time", h)
	}

	// A name that is not ASCII, or carries a quote, still parses back to itself.
	for _, name := range []string{"résumé ☕.pdf", `a "quoted" name.txt`, "semi;colon.txt"} {
		h = http.Header{}
		setDownloadHeaders(h, &hostops.Download{Name: name, Size: 1})
		_, params, err := mime.ParseMediaType(h.Get("Content-Disposition"))
		if err != nil || params["filename"] != name {
			t.Errorf("%q came back as %q (%v) from %q", name, params["filename"], err, h.Get("Content-Disposition"))
		}
	}
}

// The whole path, once: a file on a real host, through a real connection, out
// of a real HTTP server as a browser would get it. A refusal has to arrive as
// an ordinary error and not as an attachment holding one.
func TestDownloadThroughTheAPI(t *testing.T) {
	s, h := testServer(t, "")
	id := localHost(t, s, h)
	srv := httptest.NewServer(h)
	defer srv.Close()

	dir := t.TempDir()
	if err := os.Chmod(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	body := make([]byte, 200_000)
	for i := range body {
		body[i] = byte(i * 13)
	}
	target := filepath.Join(dir, "trip photo.bin")
	if err := os.WriteFile(target, body, 0o644); err != nil {
		t.Fatal(err)
	}
	get := func(path string) *http.Response {
		t.Helper()
		res, err := http.Get(fmt.Sprintf("%s/api/hosts/%d/files/download?path=%s", srv.URL, id, url.QueryEscape(path)))
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { res.Body.Close() })
		return res
	}

	res := get(target)
	if res.StatusCode != http.StatusOK {
		t.Fatalf("status = %d", res.StatusCode)
	}
	if res.ContentLength != int64(len(body)) {
		t.Errorf("Content-Length = %d, want %d: the browser shows progress from it", res.ContentLength, len(body))
	}
	if got := res.Header.Get("Content-Disposition"); got != `attachment; filename="trip photo.bin"` {
		t.Errorf("Content-Disposition = %q", got)
	}
	got, err := io.ReadAll(res.Body)
	if err != nil {
		t.Fatalf("read: %v", err)
	}
	if !bytes.Equal(got, body) {
		t.Errorf("received %d bytes that differ from the %d on disk", len(got), len(body))
	}

	res = get(dir)
	if res.StatusCode != http.StatusOK || res.Header.Get("Content-Type") != "application/x-tar" {
		t.Fatalf("a folder: status %d, type %q; want a tar", res.StatusCode, res.Header.Get("Content-Type"))
	}
	archive, err := io.ReadAll(res.Body)
	if err != nil {
		t.Fatalf("read archive: %v", err)
	}
	if !bytes.Contains(archive, body) {
		t.Error("the archive does not hold the file")
	}

	res = get(filepath.Join(dir, "missing"))
	if res.StatusCode != http.StatusBadGateway {
		t.Errorf("a missing file = %d, want 502: the host refused", res.StatusCode)
	}
	if res.Header.Get("Content-Disposition") != "" {
		t.Error("a refusal was sent as an attachment")
	}
}

// An upload's directory and name are checked before a byte is sent anywhere:
// the name is joined to the directory on the host, so one that could climb out
// of it is refused here. And the host needs to know how long the file is, to
// throw away one that arrives short, so an upload without a length is refused
// too — as a 411, which is what that code is for.
func TestUploadRequestsValidateWhereTheFileGoes(t *testing.T) {
	_, h := testServer(t, "")
	id := newHost(t, h)

	cases := []struct{ name, query string }{
		{"no directory", "name=photo.jpg"},
		{"a relative directory", "dir=photos&name=photo.jpg"},
		{"no name", "dir=/home/pi"},
		{"an absolute name", "dir=/home/pi&name=/etc/passwd"},
		{"a name that climbs out", "dir=/home/pi&name=../.ssh/authorized_keys"},
		{"a name with a dot segment", "dir=/home/pi&name=a/./b"},
		{"a name with an empty segment", "dir=/home/pi&name=a//b"},
		{"a name ending in a slash", "dir=/home/pi&name=folder/"},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			r := httptest.NewRequest("POST", fmt.Sprintf("/api/hosts/%d/files/upload?%s", id, tc.query), strings.NewReader("bytes"))
			r.Header.Set("Content-Type", "application/octet-stream")
			w := httptest.NewRecorder()
			h.ServeHTTP(w, r)
			if w.Code != http.StatusBadRequest {
				t.Fatalf("status = %d, want 400 (body %s)", w.Code, w.Body)
			}
			if decode[apiError](t, w).Error == "" {
				t.Error("a 400 should say what was wrong with the request")
			}
		})
	}

	t.Run("no length", func(t *testing.T) {
		r := httptest.NewRequest("POST", fmt.Sprintf("/api/hosts/%d/files/upload?dir=/home/pi&name=photo.jpg", id), strings.NewReader("bytes"))
		r.ContentLength = -1
		r.Header.Set("Content-Type", "application/octet-stream")
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Code != http.StatusLengthRequired {
			t.Fatalf("status = %d, want 411 (body %s)", w.Code, w.Body)
		}
	})
}

// The service screens name a unit in the query string or the body. Services and
// timers are what HostMan manages; anything else is the request's problem
// rather than the host's, and is refused before a connection is opened.
func TestServiceRequestsValidateTheUnitName(t *testing.T) {
	_, h := testServer(t, "")
	id := newHost(t, h)

	cases := []struct{ name, method, path, body string }{
		{"no name", "GET", "/api/hosts/%d/services/unit", ""},
		{"a socket", "GET", "/api/hosts/%d/services/unit?name=photos.socket", ""},
		{"a shell fragment", "GET", "/api/hosts/%d/services/unit?name=photos.service;reboot", ""},
		{"a path", "GET", "/api/hosts/%d/services/unit?name=../../etc/passwd", ""},
		{"logs without a name", "GET", "/api/hosts/%d/services/logs", ""},
		{"logs for a mount", "GET", "/api/hosts/%d/services/logs?name=x.mount", ""},
		{"an action with no unit", "POST", "/api/hosts/%d/services/action", `{"name":"","action":"start"}`},
		{"deleting with no name", "DELETE", "/api/hosts/%d/services", ""},
		{"deleting a target", "DELETE", "/api/hosts/%d/services?name=multi-user.target", ""},
		{"creating with no name", "POST", "/api/hosts/%d/services", `{"name":"","content":"[Unit]"}`},
		{"creating a template", "POST", "/api/hosts/%d/services", `{"name":"t@.service","content":"[Unit]"}`},
		{"creating an empty unit", "POST", "/api/hosts/%d/services", `{"name":"a.service","content":"  "}`},
		{"an unknown field", "POST", "/api/hosts/%d/services/action", `{"name":"a.service","action":"start","force":true}`},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			w := do(t, h, tc.method, fmt.Sprintf(tc.path, id), tc.body)
			if w.Code != http.StatusBadRequest {
				t.Fatalf("status = %d, want 400 (body %s)", w.Code, w.Body)
			}
			if decode[apiError](t, w).Error == "" {
				t.Error("a 400 should say what was wrong with the request")
			}
		})
	}
}

// HostMan asks systemd to start, stop and restart things. Masking a unit
// or isolating a target is not on offer, power has an endpoint of its own,
// and the API is where that stops rather than the UI.
func TestServiceActionsAreLimitedToWhatTheUIOffers(t *testing.T) {
	_, h := testServer(t, "")
	id := newHost(t, h)

	for _, action := range []string{"mask", "isolate", "kill", "poweroff", "edit", ""} {
		body := fmt.Sprintf(`{"name":"photos.service","action":%q}`, action)
		w := do(t, h, "POST", fmt.Sprintf("/api/hosts/%d/services/action", id), body)
		if w.Code != http.StatusBadRequest {
			t.Errorf("%q = %d, want 400 — it should never reach the host", action, w.Code)
		}
	}
}

// Reboot, shutdown and sleep are everything a host's power can be asked to do.
// Anything else is refused here, before the host is dialled — and the routes
// that an older HostMan had, or that a guess might try, do not exist.
func TestPowerActionsAreLimitedToTheThree(t *testing.T) {
	_, h := testServer(t, "")
	id := newHost(t, h)

	for _, body := range []string{
		``, `{}`, `{"action":""}`, `{"action":"halt"}`, `{"action":"hibernate"}`,
		`{"action":"Reboot"}`, `{"action":"sleep;reboot"}`, `{"action":"reboot","force":true}`,
	} {
		w := do(t, h, "POST", fmt.Sprintf("/api/hosts/%d/power", id), body)
		if w.Code != http.StatusBadRequest {
			t.Errorf("POST power %s = %d, want 400 — it should never reach the host", body, w.Code)
		}
	}
	for _, path := range []string{"/api/hosts/%d/reboot", "/api/hosts/%d/shutdown", "/api/hosts/%d/sleep"} {
		w := do(t, h, "POST", fmt.Sprintf(path, id), "")
		if w.Code != http.StatusNotFound {
			t.Errorf("POST %s = %d, want 404 — power has one endpoint", path, w.Code)
		}
	}
}

// Every action has something to say for itself once the host has gone.
func TestEveryPowerActionHasANotice(t *testing.T) {
	for _, a := range []hostops.PowerAction{hostops.PowerReboot, hostops.PowerShutdown, hostops.PowerSleep} {
		if powerNotice[a] == "" {
			t.Errorf("no notice for %q", a)
		}
	}
}

// A host that does not exist is a 404 whatever is asked of it, and is answered
// without dialling anything.
func TestHostOperationsOnAMissingHost(t *testing.T) {
	_, h := testServer(t, "")
	cases := []struct{ method, path, body string }{
		{"POST", "/api/hosts/999/power", `{"action":"reboot"}`},
		{"POST", "/api/hosts/999/power", `{"action":"shutdown"}`},
		{"POST", "/api/hosts/999/power", `{"action":"sleep"}`},
		{"POST", "/api/hosts/999/wake", ""},
		{"GET", "/api/hosts/999/boot", ""},
		{"POST", "/api/hosts/999/boot/journal", ""},
		{"GET", "/api/hosts/999/cron", ""},
		{"PUT", "/api/hosts/999/cron", `{"user":"","content":""}`},
		{"GET", "/api/hosts/999/services", ""},
		{"POST", "/api/hosts/999/services", `{"name":"photos.service","content":"[Unit]"}`},
		{"DELETE", "/api/hosts/999/services?name=photos.service", ""},
		{"GET", "/api/hosts/999/services/unit?name=photos.service", ""},
		{"GET", "/api/hosts/999/services/logs?name=photos.service", ""},
		{"POST", "/api/hosts/999/services/action", `{"name":"photos.service","action":"restart"}`},
		{"POST", "/api/hosts/999/services/reload", ""},
		{"GET", "/api/hosts/999/files?path=/etc", ""},
		{"GET", "/api/hosts/999/files/content?path=/etc/hosts", ""},
		{"PUT", "/api/hosts/999/files/content", `{"path":"/tmp/x","content":"x"}`},
		{"POST", "/api/hosts/999/files/mkdir", `{"path":"/tmp/x"}`},
		{"POST", "/api/hosts/999/files/rename", `{"path":"/tmp/a","to":"/tmp/b"}`},
		{"DELETE", "/api/hosts/999/files?path=/tmp/x", ""},
	}
	for _, tc := range cases {
		w := do(t, h, tc.method, tc.path, tc.body)
		if w.Code != http.StatusNotFound {
			t.Errorf("%s %s = %d, want 404 (body %s)", tc.method, tc.path, w.Code, w.Body)
		}
	}
}

// Managing a host is behind the PIN like everything else.
func TestHostOperationsNeedTheSession(t *testing.T) {
	_, h := testServer(t, "1234")
	for _, path := range []string{
		"/api/hosts/1/files?path=/etc",
		"/api/hosts/1/files/content?path=/etc/hosts",
		"/api/hosts/1/cron",
		"/api/hosts/1/services",
		"/api/hosts/1/services/unit?name=photos.service",
		"/api/hosts/1/services/logs?name=photos.service",
		"/api/hosts/1/files/download?path=/etc/shadow",
		"/api/hosts/1/boot",
	} {
		if w := do(t, h, "GET", path, ""); w.Code != http.StatusUnauthorized {
			t.Errorf("GET %s without a session = %d, want 401", path, w.Code)
		}
	}
	if w := do(t, h, "POST", "/api/hosts/1/power", `{"action":"shutdown"}`); w.Code != http.StatusUnauthorized {
		t.Errorf("shutting a host down without a session = %d, want 401", w.Code)
	}
	if w := do(t, h, "POST", "/api/hosts/1/wake", ""); w.Code != http.StatusUnauthorized {
		t.Errorf("waking a host without a session = %d, want 401", w.Code)
	}
	if w := do(t, h, "POST", "/api/hosts/1/boot/journal", ""); w.Code != http.StatusUnauthorized {
		t.Errorf("turning on persistent logging without a session = %d, want 401", w.Code)
	}
	body := `{"name":"photos.service","action":"restart"}`
	if w := do(t, h, "POST", "/api/hosts/1/services/action", body); w.Code != http.StatusUnauthorized {
		t.Errorf("restarting a service without a session = %d, want 401", w.Code)
	}
	create := `{"name":"photos.service","content":"[Unit]"}`
	if w := do(t, h, "POST", "/api/hosts/1/services", create); w.Code != http.StatusUnauthorized {
		t.Errorf("creating a service without a session = %d, want 401", w.Code)
	}
	if w := do(t, h, "DELETE", "/api/hosts/1/services?name=photos.service", ""); w.Code != http.StatusUnauthorized {
		t.Errorf("deleting a service without a session = %d, want 401", w.Code)
	}
}

// recordingWaker stands in for the network: it remembers who it was asked to
// wake, and fails where told to.
type recordingWaker struct {
	woke      []string
	cancelled []string
	err       error
}

func (r *recordingWaker) Cancel(mac net.HardwareAddr) {
	r.cancelled = append(r.cancelled, mac.String())
}

func (r *recordingWaker) Wake(_ context.Context, mac net.HardwareAddr) error {
	r.woke = append(r.woke, mac.String())
	return r.err
}

// A wake packet goes to the address the probe recorded, and the host is left
// as it was: sending a packet is not the same as the machine coming back.
func TestWakeSendsToTheAddressTheProbeRecorded(t *testing.T) {
	s, h := testServer(t, "")
	waker := &recordingWaker{}
	s.Wake = waker
	id := newHost(t, h)
	ctx := context.Background()
	if err := s.DB.MarkHostOnline(ctx, id, store.HostFacts{Hostname: "tower", WakeMAC: "a8:a1:59:0c:1f:2e"}); err != nil {
		t.Fatal(err)
	}
	if err := s.DB.MarkHostSentDown(ctx, id, "put to sleep from HostMan"); err != nil {
		t.Fatal(err)
	}

	w := do(t, h, "POST", fmt.Sprintf("/api/hosts/%d/wake", id), "")
	if w.Code != http.StatusOK {
		t.Fatalf("wake = %d %s, want 200", w.Code, w.Body)
	}
	if len(waker.woke) != 1 || waker.woke[0] != "a8:a1:59:0c:1f:2e" {
		t.Errorf("woke %v, want the host's recorded address once", waker.woke)
	}
	got, _ := s.DB.GetHost(ctx, id)
	if got.Status != store.StatusOffline {
		t.Errorf("status = %q after a wake packet, want it left offline until the host answers", got.Status)
	}
}

// With no address there is nothing to send, and saying so is the caller's
// answer — not a packet to nowhere.
func TestWakeNeedsARecordedAddress(t *testing.T) {
	s, h := testServer(t, "")
	waker := &recordingWaker{}
	s.Wake = waker
	id := newHost(t, h)

	w := do(t, h, "POST", fmt.Sprintf("/api/hosts/%d/wake", id), "")
	if w.Code != http.StatusBadRequest {
		t.Fatalf("wake with no address = %d, want 400", w.Code)
	}
	if len(waker.woke) != 0 {
		t.Errorf("a packet was sent anyway: %v", waker.woke)
	}
}

// The machine HostMan runs on cannot be woken by HostMan.
func TestWakeRefusesTheMachineHostManRunsOn(t *testing.T) {
	s, h := testServer(t, "")
	waker := &recordingWaker{}
	s.Wake = waker
	id := newHost(t, h)
	facts := store.HostFacts{Hostname: "tower", WakeMAC: "a8:a1:59:0c:1f:2e", IsSelf: true}
	if err := s.DB.MarkHostOnline(context.Background(), id, facts); err != nil {
		t.Fatal(err)
	}
	if w := do(t, h, "POST", fmt.Sprintf("/api/hosts/%d/wake", id), ""); w.Code != http.StatusBadRequest {
		t.Fatalf("waking the home host = %d, want 400", w.Code)
	}
	if len(waker.woke) != 0 {
		t.Errorf("a packet was sent anyway: %v", waker.woke)
	}
}

// A packet that could not leave is this machine's network failing, and is
// reported as such.
func TestWakeReportsAPacketThatCouldNotBeSent(t *testing.T) {
	s, h := testServer(t, "")
	s.Wake = &recordingWaker{err: errors.New("network is unreachable")}
	id := newHost(t, h)
	if err := s.DB.MarkHostOnline(context.Background(), id, store.HostFacts{WakeMAC: "a8:a1:59:0c:1f:2e"}); err != nil {
		t.Fatal(err)
	}
	w := do(t, h, "POST", fmt.Sprintf("/api/hosts/%d/wake", id), "")
	if w.Code != http.StatusBadGateway || !strings.Contains(w.Body.String(), "unreachable") {
		t.Fatalf("wake = %d %s, want 502 with the reason", w.Code, w.Body)
	}
}

// A host that accepts a power action is offline from that moment, says why,
// and goes on saying why when the poller's next attempt fails — which is what
// used to replace the notice with a dial error some twenty seconds later.
func TestAHostSentDownKeepsItsNoticeThroughAFailedPoll(t *testing.T) {
	for _, action := range []hostops.PowerAction{hostops.PowerReboot, hostops.PowerShutdown, hostops.PowerSleep} {
		t.Run(string(action), func(t *testing.T) {
			s, h := testServer(t, "")
			s.Wake = &recordingWaker{}
			id := newHost(t, h)
			ctx := context.Background()
			if err := s.DB.MarkHostOnline(ctx, id, store.HostFacts{Hostname: "tower"}); err != nil {
				t.Fatal(err)
			}
			host, _ := s.DB.GetHost(ctx, id)

			notice := s.hostSentDown(ctx, host, action)
			if notice != powerNotice[action] {
				t.Fatalf("notice = %q, want %q", notice, powerNotice[action])
			}
			// What the poller records when its dial goes unanswered.
			if err := s.DB.MarkHostFailed(ctx, id, store.StatusOffline, "dial tcp 192.0.2.7:22: i/o timeout"); err != nil {
				t.Fatal(err)
			}
			got := decode[store.Host](t, do(t, h, "GET", fmt.Sprintf("/api/hosts/%d", id), ""))
			if got.Status != store.StatusOffline || got.LastError != notice {
				t.Errorf("host reads %s %q, want offline with %q", got.Status, got.LastError, notice)
			}
		})
	}
}

// Wake packets still queued from an earlier press would undo a sleep or a
// shutdown seconds after it happened, so sending a host down drops them.
func TestSendingAHostDownCancelsItsQueuedWakePackets(t *testing.T) {
	s, h := testServer(t, "")
	waker := &recordingWaker{}
	s.Wake = waker
	id := newHost(t, h)
	ctx := context.Background()
	if err := s.DB.MarkHostOnline(ctx, id, store.HostFacts{WakeMAC: "a8:a1:59:0c:1f:2e"}); err != nil {
		t.Fatal(err)
	}
	host, _ := s.DB.GetHost(ctx, id)

	s.hostSentDown(ctx, host, hostops.PowerSleep)
	if len(waker.cancelled) != 1 || waker.cancelled[0] != "a8:a1:59:0c:1f:2e" {
		t.Errorf("cancelled %v, want the host's recorded address once", waker.cancelled)
	}
}

// A host with no recorded address has nothing queued, and going down is not
// held up by that.
func TestSendingAHostDownWithoutAWakeAddress(t *testing.T) {
	s, h := testServer(t, "")
	waker := &recordingWaker{}
	s.Wake = waker
	id := newHost(t, h)
	ctx := context.Background()
	host, _ := s.DB.GetHost(ctx, id)

	s.hostSentDown(ctx, host, hostops.PowerShutdown)
	if len(waker.cancelled) != 0 {
		t.Errorf("cancelled %v for a host with no address", waker.cancelled)
	}
	if got, _ := s.DB.GetHost(ctx, id); got.Status != store.StatusOffline {
		t.Errorf("status = %q, want offline", got.Status)
	}
}

// Removing a host drops the wake packets queued for it along with everything
// else held in memory about it.
func TestDeletingAHostCancelsItsQueuedWakePackets(t *testing.T) {
	s, h := testServer(t, "")
	waker := &recordingWaker{}
	s.Wake = waker
	id := newHost(t, h)
	if err := s.DB.MarkHostOnline(context.Background(), id, store.HostFacts{WakeMAC: "a8:a1:59:0c:1f:2e"}); err != nil {
		t.Fatal(err)
	}
	if w := do(t, h, "DELETE", fmt.Sprintf("/api/hosts/%d", id), ""); w.Code != http.StatusNoContent {
		t.Fatalf("delete = %d %s, want 204", w.Code, w.Body)
	}
	if len(waker.cancelled) != 1 || waker.cancelled[0] != "a8:a1:59:0c:1f:2e" {
		t.Errorf("cancelled %v, want the host's recorded address once", waker.cancelled)
	}
}

// Left alone, the server wakes with the real thing, and it is one thing: the
// packets a Wake queued have to be there for a later Cancel to find.
func TestTheDefaultWakerIsOneRepeater(t *testing.T) {
	s, _ := testServer(t, "")
	first, ok := s.waker().(*wol.Repeater)
	if !ok {
		t.Fatalf("default waker is %T, want *wol.Repeater", s.waker())
	}
	if s.waker() != Waker(first) {
		t.Error("each call built a new waker")
	}
}

// A host that cannot even be reached was not sent anywhere, so the poller is
// not left holding off for it: the next poll is what will say what is wrong.
func TestAPowerActionThatFailsDoesNotLeaveTheHostUnpolled(t *testing.T) {
	s, h := testServer(t, "")
	id := newHost(t, h)
	host, _ := s.DB.GetHost(context.Background(), id)
	host.Address, host.Port = "127.0.0.1", 1 // nothing listens there

	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if _, _, err := s.powerHost(ctx, host, hostops.PowerSleep); err == nil {
		t.Fatal("sleeping a host that is not there succeeded")
	}
	if !pollable(s, id) {
		t.Error("the host is still held after the action failed")
	}
	// Nor does it carry a notice for a journey it never started.
	if got, _ := s.DB.GetHost(context.Background(), id); got.LastError == powerNotice[hostops.PowerSleep] {
		t.Errorf("marked %q though it never agreed to go", got.LastError)
	}
}

// Sending a wake packet ends the quiet a host was given to go down in: the
// first poll to reach it is how anyone learns it is back.
func TestWakingAHostLetsThePollerBackAtIt(t *testing.T) {
	s, h := testServer(t, "")
	s.Wake = &recordingWaker{}
	id := newHost(t, h)
	if err := s.DB.MarkHostOnline(context.Background(), id, store.HostFacts{WakeMAC: "a8:a1:59:0c:1f:2e"}); err != nil {
		t.Fatal(err)
	}
	s.Poller.Hold(id, time.Hour)
	if pollable(s, id) {
		t.Fatal("a held host was polled")
	}
	if w := do(t, h, "POST", fmt.Sprintf("/api/hosts/%d/wake", id), ""); w.Code != http.StatusOK {
		t.Fatalf("wake = %d %s", w.Code, w.Body)
	}
	if !pollable(s, id) {
		t.Error("still held after a wake packet was sent")
	}
}

func pollable(s *Server, id int64) bool { return !s.Poller.Held(id) }
