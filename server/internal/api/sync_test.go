package api

import (
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"

	"github.com/chinmay28/hostman/server/internal/peersync"
)

// syncServer is a whole HostMan, listening, with syncing on.
func syncServer(t *testing.T, name, pin string) (*Server, http.Handler, *httptest.Server) {
	t.Helper()
	s, h := testServer(t, pin)
	s.Sync = &peersync.Service{
		DB: s.DB, Name: name, Log: s.Log,
		PublicKey: func() string { return s.Hosts.Identity().AuthorizedKey() },
		OnApplied: s.SyncApplied,
	}
	web := httptest.NewServer(h)
	t.Cleanup(web.Close)
	return s, h, web
}

func TestSyncIsOffWithoutAService(t *testing.T) {
	_, h := testServer(t, "")
	if w := do(t, h, "GET", "/api/sync", ""); w.Code != http.StatusServiceUnavailable {
		t.Fatalf("status = %d", w.Code)
	}
}

func TestTheExchangeIsBehindThePIN(t *testing.T) {
	_, h, _ := syncServer(t, "b", "4321")
	w := do(t, h, "POST", peersync.ExchangePath, `{"format":1,"state":{"instance":"x"}}`)
	if w.Code != http.StatusUnauthorized {
		t.Fatalf("status = %d, body %s", w.Code, w.Body)
	}
}

// Two real servers, one behind a PIN: pair from Settings on one, and what each
// holds reaches the other; change the same host on both, and each is asked.
func TestPairSyncAndSettleAConflictThroughTheAPI(t *testing.T) {
	_, a, _ := syncServer(t, "a", "")
	_, b, bWeb := syncServer(t, "b", "4321")

	// b's own browser session, to drive b with.
	login := do(t, b, "POST", "/api/session", `{"pin":"4321"}`)
	cookie := login.Result().Cookies()[0]
	onB := func(method, path, body string) *httptest.ResponseRecorder {
		t.Helper()
		var r *http.Request
		if body == "" {
			r = httptest.NewRequest(method, path, nil)
		} else {
			r = httptest.NewRequest(method, path, strings.NewReader(body))
			r.Header.Set("Content-Type", "application/json")
		}
		r.AddCookie(cookie)
		w := httptest.NewRecorder()
		b.ServeHTTP(w, r)
		return w
	}

	if w := do(t, a, "POST", "/api/hosts", `{"name":"tower","address":"192.168.1.10","username":"pi"}`); w.Code != http.StatusCreated {
		t.Fatalf("create host: %d %s", w.Code, w.Body)
	}
	if w := do(t, a, "POST", "/api/sync/run", ""); w.Code != http.StatusConflict {
		t.Fatalf("sync with no peer: %d %s", w.Code, w.Body)
	}
	if w := do(t, a, "PUT", "/api/sync/peer", `{"address":"`+bWeb.URL+`","pin":"0000"}`); w.Code != http.StatusBadGateway ||
		!strings.Contains(w.Body.String(), "PIN") {
		t.Fatalf("pair with the wrong PIN: %d %s", w.Code, w.Body)
	}
	w := do(t, a, "PUT", "/api/sync/peer", `{"address":"`+bWeb.URL+`","pin":"4321"}`)
	if w.Code != http.StatusOK {
		t.Fatalf("pair: %d %s", w.Code, w.Body)
	}
	status := decode[peersync.Status](t, w)
	if status.Peer != bWeb.URL || status.PeerName != "b" || status.LastSyncAt == nil {
		t.Fatalf("status after pairing: %+v", status)
	}
	// The PIN is kept to sign in with and never handed back.
	if strings.Contains(w.Body.String(), "4321") {
		t.Fatalf("the status carries the PIN: %s", w.Body)
	}

	type host struct {
		ID      int64  `json:"id"`
		Name    string `json:"name"`
		Address string `json:"address"`
	}
	there := decode[[]host](t, onB("GET", "/api/hosts", ""))
	if len(there) != 1 || there[0].Name != "tower" {
		t.Fatalf("hosts at b: %+v", there)
	}

	// The same host is changed on both before they next talk.
	here := decode[[]host](t, do(t, a, "GET", "/api/hosts", ""))
	if w := do(t, a, "PATCH", "/api/hosts/"+itoa(here[0].ID), `{"address":"10.0.0.1"}`); w.Code != http.StatusOK {
		t.Fatalf("edit at a: %d %s", w.Code, w.Body)
	}
	if w := onB("PATCH", "/api/hosts/"+itoa(there[0].ID), `{"address":"10.0.0.2"}`); w.Code != http.StatusOK {
		t.Fatalf("edit at b: %d %s", w.Code, w.Body)
	}
	status = decode[peersync.Status](t, do(t, a, "POST", "/api/sync/run", ""))
	if len(status.Conflicts) != 1 || status.Conflicts[0].Mine["Address"] != "10.0.0.1" ||
		status.Conflicts[0].Theirs["Address"] != "10.0.0.2" {
		t.Fatalf("conflicts at a: %+v", status.Conflicts)
	}
	atB := decode[peersync.Status](t, onB("GET", "/api/sync", ""))
	if len(atB.Conflicts) != 1 || atB.PeerName != "a" || atB.Peer != "" {
		t.Fatalf("status at b: %+v", atB)
	}

	// b's person answers: keep a's.
	c := atB.Conflicts[0]
	if w := onB("POST", "/api/sync/resolve", `{"kind":"`+c.Kind+`","key":"`+c.Key+`","keep":"either"}`); w.Code != http.StatusBadRequest {
		t.Fatalf("a keep that is neither: %d", w.Code)
	}
	body := `{"kind":"` + c.Kind + `","key":"` + c.Key + `","keep":"theirs"}`
	if w := onB("POST", "/api/sync/resolve", body); w.Code != http.StatusOK {
		t.Fatalf("resolve: %d %s", w.Code, w.Body)
	}
	if w := onB("POST", "/api/sync/resolve", body); w.Code != http.StatusNotFound {
		t.Fatalf("resolve twice: %d", w.Code)
	}
	status = decode[peersync.Status](t, do(t, a, "POST", "/api/sync/run", ""))
	if len(status.Conflicts) != 0 {
		t.Fatalf("conflicts at a after b answered: %+v", status.Conflicts)
	}
	for name, hosts := range map[string][]host{
		"a": decode[[]host](t, do(t, a, "GET", "/api/hosts", "")),
		"b": decode[[]host](t, onB("GET", "/api/hosts", "")),
	} {
		if len(hosts) != 1 || hosts[0].Address != "10.0.0.1" {
			t.Fatalf("hosts at %s: %+v", name, hosts)
		}
	}

	// Stopping is this side no longer calling; nothing is taken away.
	status = decode[peersync.Status](t, do(t, a, "DELETE", "/api/sync/peer", ""))
	if status.Peer != "" {
		t.Fatalf("status after stopping: %+v", status)
	}
	if got := decode[[]host](t, do(t, a, "GET", "/api/hosts", "")); len(got) != 1 {
		t.Fatalf("hosts at a after stopping: %+v", got)
	}
}

func itoa(n int64) string { return strconv.FormatInt(n, 10) }
