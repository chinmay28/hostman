package peersync

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/chinmay28/hostman/server/internal/store"
)

func TestNormalizeURL(t *testing.T) {
	cases := map[string]string{
		"nakedpi.local":            "http://nakedpi.local:8899",
		" 192.168.1.5 ":            "http://192.168.1.5:8899",
		"192.168.1.5:9000":         "http://192.168.1.5:9000",
		"http://pi:8899/":          "http://pi:8899",
		"http://pi/some/page":      "http://pi:8899",
		"https://hostman.example":  "https://hostman.example",
		"[fd00::1]":                "http://[fd00::1]:8899",
		"https://hostman.lan:8443": "https://hostman.lan:8443",
	}
	for in, want := range cases {
		got, err := NormalizeURL(in)
		if err != nil || got != want {
			t.Errorf("NormalizeURL(%q) = %q, %v; want %q", in, got, err, want)
		}
	}
	for _, bad := range []string{"", "   ", "ftp://pi", "http://"} {
		if got, err := NormalizeURL(bad); err == nil {
			t.Errorf("NormalizeURL(%q) = %q, want an error", bad, got)
		}
	}
}

// keys records which keys were let into which hosts.
type keys struct {
	mu   sync.Mutex
	seen map[string][]string
}

func (k *keys) AuthorizeKey(_ context.Context, h *store.Host, key string) error {
	k.mu.Lock()
	defer k.mu.Unlock()
	if k.seen == nil {
		k.seen = map[string][]string{}
	}
	k.seen[h.Name] = append(k.seen[h.Name], key)
	return nil
}

func (k *keys) of(host string) []string {
	k.mu.Lock()
	defer k.mu.Unlock()
	return append([]string(nil), k.seen[host]...)
}

// instance is a HostMan as far as syncing goes: a database, a Service, and
// the one endpoint the other side calls, behind a PIN where it has one.
type instance struct {
	db   *store.DB
	svc  *Service
	keys *keys
	web  *httptest.Server
}

func newInstance(t *testing.T, name, pin string) *instance {
	t.Helper()
	db, err := store.Open(filepath.Join(t.TempDir(), "hostman.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { db.Close() })
	in := &instance{db: db, keys: &keys{}}
	in.svc = &Service{DB: db, Name: name, Hosts: in.keys, PublicKey: func() string { return "key-of-" + name }}

	mux := http.NewServeMux()
	mux.HandleFunc("POST /api/session", func(w http.ResponseWriter, r *http.Request) {
		var body struct{ PIN string }
		json.NewDecoder(r.Body).Decode(&body)
		if body.PIN != pin {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		http.SetCookie(w, &http.Cookie{Name: "session", Value: "ok-" + pin})
	})
	mux.HandleFunc("POST "+ExchangePath, func(w http.ResponseWriter, r *http.Request) {
		if c, err := r.Cookie("session"); pin != "" && (err != nil || c.Value != "ok-"+pin) {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		var env Envelope
		if err := json.NewDecoder(r.Body).Decode(&env); err != nil {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		out, err := in.svc.Receive(r.Context(), &env)
		if err != nil {
			w.WriteHeader(http.StatusConflict)
			json.NewEncoder(w).Encode(map[string]string{"error": err.Error()})
			return
		}
		json.NewEncoder(w).Encode(out)
	})
	in.web = httptest.NewServer(mux)
	t.Cleanup(in.web.Close)
	return in
}

func (in *instance) addHost(t *testing.T, name string) *store.Host {
	t.Helper()
	h, err := in.db.CreateHost(context.Background(), &store.Host{Name: name, Address: name + ".lan", Port: 22, Username: "pi"})
	if err != nil {
		t.Fatal(err)
	}
	return h
}

func (in *instance) hostNames(t *testing.T) string {
	t.Helper()
	hosts, err := in.db.ListHosts(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	var names []string
	for _, h := range hosts {
		names = append(names, h.Name)
	}
	return strings.Join(names, ",")
}

func TestPairSyncsBothWaysAndLetsEachKeyIn(t *testing.T) {
	ctx := context.Background()
	a, b := newInstance(t, "a", ""), newInstance(t, "b", "4321")
	onA := a.addHost(t, "tower")
	onB := b.addHost(t, "nas")
	for in, h := range map[*instance]*store.Host{a: onA, b: onB} {
		if err := in.db.MarkHostOnline(ctx, h.ID, store.HostFacts{}); err != nil {
			t.Fatal(err)
		}
	}

	if err := a.svc.Pair(ctx, b.web.URL, "wrong"); err == nil || !strings.Contains(err.Error(), "PIN") {
		t.Fatalf("a wrong PIN: %v", err)
	}
	if st, _ := a.svc.Status(ctx); st.Peer != "" {
		t.Fatal("a pairing that failed was kept")
	}
	if err := a.svc.Pair(ctx, b.web.URL, "4321"); err != nil {
		t.Fatal(err)
	}
	if a.hostNames(t) != "nas,tower" || b.hostNames(t) != "nas,tower" {
		t.Fatalf("a has %q, b has %q", a.hostNames(t), b.hostNames(t))
	}
	st, err := a.svc.Status(ctx)
	if err != nil || st.Peer != b.web.URL || st.PeerName != "b" || st.LastSyncAt == nil || st.LastError != "" {
		t.Fatalf("status at a: %+v %v", st, err)
	}
	if st, _ := b.svc.Status(ctx); st.Peer != "" || st.PeerName != "a" || st.LastSyncAt == nil {
		t.Fatalf("status at b: %+v", st)
	}

	// Each lets the other's key into the host it could already reach.
	deadline := time.Now().Add(5 * time.Second)
	for len(a.keys.of("tower")) == 0 || len(b.keys.of("nas")) == 0 {
		if time.Now().After(deadline) {
			t.Fatalf("keys let in: a %v, b %v", a.keys.seen, b.keys.seen)
		}
		time.Sleep(10 * time.Millisecond)
	}
	if got := a.keys.of("tower")[0]; got != "key-of-b" {
		t.Fatalf("a let %q into tower", got)
	}
	// And not into one it has only just heard of and has never reached.
	if len(a.keys.of("nas")) != 0 {
		t.Fatal("a tried a host it is not in touch with")
	}
}

// The point of the whole thing: with the other one off, this one carries on,
// and they agree again once it is back.
func TestOneSideDownThenBack(t *testing.T) {
	ctx := context.Background()
	a, b := newInstance(t, "a", ""), newInstance(t, "b", "")
	if err := a.svc.Pair(ctx, b.web.URL, ""); err != nil {
		t.Fatal(err)
	}

	// b goes away. a is still usable, and says why it cannot sync.
	url := b.web.URL
	b.web.Close()
	a.addHost(t, "made-while-apart")
	if err := a.svc.Sync(ctx); err == nil {
		t.Fatal("a synced with a HostMan that is off")
	}
	if st, _ := a.svc.Status(ctx); !strings.Contains(st.LastError, "could not reach") {
		t.Fatalf("status while b is down: %+v", st)
	}
	b.addHost(t, "also-made-apart")

	// b is back at the same address.
	back := httptest.NewUnstartedServer(b.web.Config.Handler)
	back.Listener.Close()
	l, err := netListen(strings.TrimPrefix(url, "http://"))
	if err != nil {
		t.Skipf("could not take b's port again: %v", err)
	}
	back.Listener = l
	back.Start()
	defer back.Close()

	if err := a.svc.Sync(ctx); err != nil {
		t.Fatal(err)
	}
	want := "also-made-apart,made-while-apart"
	if a.hostNames(t) != want || b.hostNames(t) != want {
		t.Fatalf("a has %q, b has %q", a.hostNames(t), b.hostNames(t))
	}
	if st, _ := a.svc.Status(ctx); st.LastError != "" {
		t.Fatalf("the error outlived the outage: %+v", st)
	}
}

func TestRunSyncsOnItsOwnAndOnAKick(t *testing.T) {
	a, b := newInstance(t, "a", ""), newInstance(t, "b", "")
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	if err := a.svc.Pair(ctx, b.web.URL, ""); err != nil {
		t.Fatal(err)
	}
	a.svc.Interval = time.Hour
	done := make(chan struct{})
	go func() { a.svc.Run(ctx); close(done) }()

	b.addHost(t, "later")
	deadline := time.Now().Add(5 * time.Second)
	for a.hostNames(t) != "later" {
		if time.Now().After(deadline) {
			t.Fatal("a kick did not sync")
		}
		a.svc.Kick()
		time.Sleep(10 * time.Millisecond)
	}
	cancel()
	<-done
}

func TestSyncWithoutAPeer(t *testing.T) {
	a := newInstance(t, "a", "")
	if err := a.svc.Sync(context.Background()); !errors.Is(err, ErrNoPeer) {
		t.Fatalf("got %v", err)
	}
}

func TestPairRefusesWhatIsNotAnotherHostMan(t *testing.T) {
	ctx := context.Background()
	a := newInstance(t, "a", "")
	if err := a.svc.Pair(ctx, a.web.URL, ""); err == nil || !strings.Contains(err.Error(), "itself") {
		t.Fatalf("pairing with itself: %v", err)
	}

	old := httptest.NewServer(http.NotFoundHandler())
	defer old.Close()
	if err := a.svc.Pair(ctx, old.URL, ""); err == nil || !strings.Contains(err.Error(), "too old") {
		t.Fatalf("pairing with an old HostMan: %v", err)
	}

	other := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Write([]byte("<html>router login</html>"))
	}))
	defer other.Close()
	if err := a.svc.Pair(ctx, other.URL, ""); err == nil || !strings.Contains(err.Error(), "did not answer like a HostMan") {
		t.Fatalf("pairing with something else: %v", err)
	}
}

func TestReceiveRefusesAnotherFormat(t *testing.T) {
	a := newInstance(t, "a", "")
	_, err := a.svc.Receive(context.Background(), &Envelope{Format: Format + 1, State: &store.SyncState{Instance: "x"}})
	if !errors.Is(err, ErrFormat) {
		t.Fatalf("got %v", err)
	}
}

func TestResolveTellsThePeerSoon(t *testing.T) {
	ctx := context.Background()
	a, b := newInstance(t, "a", ""), newInstance(t, "b", "")
	ha := a.addHost(t, "tower")
	if err := a.svc.Pair(ctx, b.web.URL, ""); err != nil {
		t.Fatal(err)
	}
	hosts, _ := b.db.ListHosts(ctx)
	hb := hosts[0]
	ha.Username, hb.Username = "alice", "bob"
	if err := a.db.UpdateHost(ctx, ha); err != nil {
		t.Fatal(err)
	}
	if err := b.db.UpdateHost(ctx, hb); err != nil {
		t.Fatal(err)
	}
	if err := a.svc.Sync(ctx); err != nil {
		t.Fatal(err)
	}
	st, _ := a.svc.Status(ctx)
	if len(st.Conflicts) != 1 {
		t.Fatalf("conflicts at a: %+v", st.Conflicts)
	}
	var applied int
	a.svc.OnApplied = func(*store.SyncResult) { applied++ }
	c := st.Conflicts[0]
	if err := a.svc.Resolve(ctx, c.Kind, c.Key, true); err != nil {
		t.Fatal(err)
	}
	if applied != 1 {
		t.Fatalf("OnApplied ran %d times", applied)
	}
	select {
	case <-a.svc.kicks():
	default:
		t.Fatal("settling a conflict did not ask for a sync")
	}
	if err := a.svc.Sync(ctx); err != nil {
		t.Fatal(err)
	}
	for _, in := range []*instance{a, b} {
		hosts, _ := in.db.ListHosts(ctx)
		st, _ := in.svc.Status(ctx)
		if hosts[0].Username != "bob" || len(st.Conflicts) != 0 {
			t.Fatalf("%s: user %q, conflicts %+v", in.svc.Name, hosts[0].Username, st.Conflicts)
		}
	}
}
