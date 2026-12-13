// Package peersync keeps two HostMan instances holding the same hosts, apps
// and installations.
//
// Each instance is whole by itself: it has its own database and goes on
// working when the other is switched off. One of the two is given the other's
// address (Pair); from then on it calls every Interval and the pair exchange
// what they hold. What to do with what arrives — which copy is newer, what was
// deleted, what both sides changed and so has to be asked about — is package
// store's (see store/sync.go); this package is the carrying.
//
// An exchange is one request. The caller sends its state; the other side folds
// it in and answers with its own, which by then includes what it just took;
// the caller folds that in. Either may be repeated or lost without harm, so
// an instance that was down simply catches up at the next exchange that
// succeeds.
//
// Knowing about a host is no use without being let into it, and each instance
// has its own SSH key. So an exchange also carries each side's public key, and
// each side adds the other's to the hosts it can already reach.
package peersync

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"github.com/chinmay28/hostman/server/internal/store"
)

// Format is the version of what an exchange carries. Two instances that
// disagree about it do not sync until they run the same HostMan.
const Format = 1

// ExchangePath is where an instance takes another's state and answers with
// its own.
const ExchangePath = "/api/sync/exchange"

// DefaultInterval is how often a paired instance calls the other.
const DefaultInterval = 30 * time.Second

// DefaultPort is assumed for a peer address that names none.
const DefaultPort = "8899"

// settingPeer holds the paired instance's address and PIN.
const settingPeer = "sync_peer"

const (
	exchangeTimeout  = 30 * time.Second
	authorizeTimeout = 30 * time.Second
	maxEnvelope      = 16 << 20
)

// Envelope is what crosses in each direction of an exchange.
type Envelope struct {
	Format int `json:"format"`
	// Name is what the sender calls itself, for the other's Settings to show.
	Name string `json:"name"`
	// PublicKey is the sender's SSH key as an authorized_keys line.
	PublicKey string           `json:"publicKey"`
	State     *store.SyncState `json:"state"`
}

// Peer is the instance this one calls.
type Peer struct {
	URL string `json:"url"`
	PIN string `json:"pin,omitempty"`
}

// Status is what Settings shows about syncing.
type Status struct {
	// Peer is the address this instance calls, or empty where it calls
	// nobody — which is also how the called side of a pair looks.
	Peer string `json:"peer"`
	// PeerName is what the instance last exchanged with calls itself.
	PeerName string `json:"peerName"`
	// LastSyncAt is the last exchange that worked, in either direction.
	LastSyncAt *time.Time `json:"lastSyncAt"`
	// LastError is why the last call this instance made failed; empty once
	// one has worked.
	LastError string `json:"lastError"`
	// Conflicts are records both sides changed, waiting to be settled.
	Conflicts []*store.SyncConflict `json:"conflicts"`
}

// ErrNoPeer is returned by Sync where no instance has been paired.
var ErrNoPeer = errors.New("this HostMan is not set to sync with another")

// ErrFormat means the two instances run versions that cannot sync.
var ErrFormat = errors.New("the two HostMans are different versions and cannot sync; update both")

// ErrSelf means an instance was pointed at itself.
var ErrSelf = errors.New("that address is this HostMan itself, or a copy of its database")

// KeyAuthorizer lets another SSH key into a host. *hosts.Service is one.
type KeyAuthorizer interface {
	AuthorizeKey(ctx context.Context, h *store.Host, key string) error
}

// Service syncs this instance with one other. Fill in the exported fields
// before the first call; none may change afterwards.
type Service struct {
	DB *store.DB
	// Name is what this instance calls itself to the other.
	Name string
	// PublicKey returns this instance's SSH key as an authorized_keys line.
	PublicKey func() string
	// Hosts lets the other instance's key into hosts; nil leaves that undone.
	Hosts KeyAuthorizer
	// OnApplied is called after an exchange or a settled conflict changed
	// something here; nil for nobody.
	OnApplied func(*store.SyncResult)
	// Client makes the calls; nil is a plain one.
	Client *http.Client
	// Interval is how often Run calls the peer; zero is DefaultInterval.
	Interval time.Duration
	Log      *slog.Logger

	mu          sync.Mutex
	peerName    string
	lastSyncAt  *time.Time
	lastError   string
	cookies     []*http.Cookie
	authorized  map[string]bool // host uid-independent: id + " " + key
	authorizing bool
	kick        chan struct{}
	kickOnce    sync.Once
}

// Receive is the called side of an exchange: it folds in what the caller
// sent and returns this instance's state for the caller to fold in.
func (s *Service) Receive(ctx context.Context, in *Envelope) (*Envelope, error) {
	if in == nil || in.State == nil || in.Format != Format {
		return nil, ErrFormat
	}
	if own, err := s.DB.SyncInstance(ctx); err != nil {
		return nil, err
	} else if own == in.State.Instance {
		return nil, ErrSelf
	}
	if err := s.apply(ctx, in); err != nil {
		return nil, err
	}
	return s.envelope(ctx)
}

// Sync calls the paired instance once. ErrNoPeer where there is none.
func (s *Service) Sync(ctx context.Context) error {
	peer, err := s.peer(ctx)
	if err != nil {
		return err
	}
	if peer == nil {
		return ErrNoPeer
	}
	err = s.exchange(ctx, *peer)
	s.mu.Lock()
	if err != nil {
		s.lastError = err.Error()
	} else {
		s.lastError = ""
	}
	s.mu.Unlock()
	return err
}

// Pair sets the instance to sync with, by address ("nakedpi.local",
// "192.168.1.5:8899", a full URL) and its PIN if it has one. The pairing is
// kept only if a first exchange works, so a wrong address or PIN is heard
// about now rather than found in a log.
func (s *Service) Pair(ctx context.Context, address, pin string) error {
	u, err := NormalizeURL(address)
	if err != nil {
		return err
	}
	peer := Peer{URL: u, PIN: pin}
	s.mu.Lock()
	s.cookies = nil
	s.mu.Unlock()
	if err := s.exchange(ctx, peer); err != nil {
		return err
	}
	encoded, err := json.Marshal(peer)
	if err != nil {
		return err
	}
	if err := s.DB.SetSetting(ctx, settingPeer, string(encoded)); err != nil {
		return err
	}
	s.mu.Lock()
	s.lastError = ""
	s.mu.Unlock()
	return nil
}

// Unpair stops this instance calling the other. Nothing either holds is
// removed, and the other may still call this one.
func (s *Service) Unpair(ctx context.Context) error {
	s.mu.Lock()
	s.cookies, s.lastError = nil, ""
	s.mu.Unlock()
	return s.DB.SetSetting(ctx, settingPeer, "")
}

// Resolve settles a conflict by keeping this instance's copy or the other's,
// and calls the peer soon after so that it hears.
func (s *Service) Resolve(ctx context.Context, kind, key string, keepTheirs bool) error {
	res, err := s.DB.ResolveSyncConflict(ctx, kind, key, keepTheirs)
	if err != nil {
		return err
	}
	s.applied(res)
	s.Kick()
	return nil
}

// Status reports where syncing stands.
func (s *Service) Status(ctx context.Context) (*Status, error) {
	peer, err := s.peer(ctx)
	if err != nil {
		return nil, err
	}
	conflicts, err := s.DB.ListSyncConflicts(ctx)
	if err != nil {
		return nil, err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	st := &Status{PeerName: s.peerName, LastSyncAt: s.lastSyncAt, LastError: s.lastError, Conflicts: conflicts}
	if peer != nil {
		st.Peer = peer.URL
	}
	return st, nil
}

// Kick asks Run to call the peer now rather than at the next interval.
func (s *Service) Kick() {
	select {
	case s.kicks() <- struct{}{}:
	default:
	}
}

// Run calls the paired instance every Interval until ctx ends. An instance
// with no peer costs a settings read each time and nothing else.
func (s *Service) Run(ctx context.Context) {
	interval := s.Interval
	if interval <= 0 {
		interval = DefaultInterval
	}
	ticker := time.NewTicker(interval)
	defer ticker.Stop()
	var said string
	for {
		err := s.Sync(ctx)
		// The other instance being off is the ordinary case this exists for:
		// say so once, not every half minute.
		switch {
		case err == nil || errors.Is(err, ErrNoPeer):
			if said != "" {
				s.log().Info("sync: back in touch with the other HostMan")
			}
			said = ""
		case err.Error() != said:
			said = err.Error()
			s.log().Warn("sync: could not sync with the other HostMan", "err", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		case <-s.kicks():
		}
	}
}

// --- the insides ---

func (s *Service) kicks() chan struct{} {
	s.kickOnce.Do(func() { s.kick = make(chan struct{}, 1) })
	return s.kick
}

func (s *Service) log() *slog.Logger {
	if s.Log != nil {
		return s.Log
	}
	return slog.Default()
}

func (s *Service) peer(ctx context.Context) (*Peer, error) {
	raw, ok, err := s.DB.GetSetting(ctx, settingPeer)
	if err != nil || !ok || raw == "" {
		return nil, err
	}
	var p Peer
	if err := json.Unmarshal([]byte(raw), &p); err != nil || p.URL == "" {
		return nil, nil
	}
	return &p, nil
}

func (s *Service) envelope(ctx context.Context) (*Envelope, error) {
	state, err := s.DB.ExportSync(ctx)
	if err != nil {
		return nil, err
	}
	env := &Envelope{Format: Format, Name: s.Name, State: state}
	if s.PublicKey != nil {
		env.PublicKey = s.PublicKey()
	}
	return env, nil
}

// apply folds the other side's envelope in and does what follows from it.
func (s *Service) apply(ctx context.Context, in *Envelope) error {
	res, err := s.DB.ApplySync(ctx, in.State)
	if err != nil {
		return err
	}
	now := time.Now().UTC()
	s.mu.Lock()
	s.peerName, s.lastSyncAt = in.Name, &now
	s.mu.Unlock()
	if res.Changed() || res.Conflicts > 0 {
		s.log().Info("sync: took changes from the other HostMan", "from", in.Name,
			"added", res.Added, "updated", res.Updated, "removed", res.Removed, "conflicts", res.Conflicts)
	}
	s.applied(res)
	s.authorize(in.PublicKey)
	return nil
}

func (s *Service) applied(res *store.SyncResult) {
	if s.OnApplied != nil && res.Changed() {
		s.OnApplied(res)
	}
}

// exchange is the calling side: send, then fold in the answer.
func (s *Service) exchange(ctx context.Context, peer Peer) error {
	ctx, cancel := context.WithTimeout(ctx, exchangeTimeout)
	defer cancel()

	out, err := s.envelope(ctx)
	if err != nil {
		return err
	}
	body, err := json.Marshal(out)
	if err != nil {
		return err
	}
	in, err := s.post(ctx, peer, body)
	if err != nil {
		return err
	}
	if in.State == nil || in.Format != Format {
		return ErrFormat
	}
	if in.State.Instance == out.State.Instance {
		return ErrSelf
	}
	return s.apply(ctx, in)
}

// post sends the envelope, signing in first where the peer wants a PIN.
func (s *Service) post(ctx context.Context, peer Peer, body []byte) (*Envelope, error) {
	for attempt := 0; ; attempt++ {
		req, err := http.NewRequestWithContext(ctx, http.MethodPost, peer.URL+ExchangePath, bytes.NewReader(body))
		if err != nil {
			return nil, err
		}
		req.Header.Set("Content-Type", "application/json")
		s.mu.Lock()
		for _, c := range s.cookies {
			req.AddCookie(c)
		}
		s.mu.Unlock()

		resp, err := s.client().Do(req)
		if err != nil {
			return nil, unreachable(peer, err)
		}
		data, err := io.ReadAll(io.LimitReader(resp.Body, maxEnvelope))
		resp.Body.Close()
		if err != nil {
			return nil, unreachable(peer, err)
		}
		switch {
		case resp.StatusCode == http.StatusUnauthorized && attempt == 0:
			if err := s.signIn(ctx, peer); err != nil {
				return nil, err
			}
			continue
		case resp.StatusCode == http.StatusNotFound, resp.StatusCode == http.StatusMethodNotAllowed:
			return nil, fmt.Errorf("the HostMan at %s is too old to sync with; update it", peer.URL)
		case resp.StatusCode != http.StatusOK:
			var apiErr struct {
				Error string `json:"error"`
			}
			if json.Unmarshal(data, &apiErr) == nil && apiErr.Error != "" {
				if apiErr.Error == ErrSelf.Error() {
					return nil, ErrSelf
				}
				return nil, fmt.Errorf("the other HostMan said: %s", apiErr.Error)
			}
			return nil, fmt.Errorf("the other HostMan answered %s", resp.Status)
		}
		var in Envelope
		if err := json.Unmarshal(data, &in); err != nil {
			return nil, fmt.Errorf("%s did not answer like a HostMan", peer.URL)
		}
		return &in, nil
	}
}

func (s *Service) signIn(ctx context.Context, peer Peer) error {
	if peer.PIN == "" {
		return errors.New("the other HostMan needs a PIN")
	}
	body, _ := json.Marshal(map[string]string{"pin": peer.PIN})
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, peer.URL+"/api/session", bytes.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := s.client().Do(req)
	if err != nil {
		return unreachable(peer, err)
	}
	defer resp.Body.Close()
	io.Copy(io.Discard, io.LimitReader(resp.Body, 1<<16))
	if resp.StatusCode != http.StatusOK {
		return errors.New("the other HostMan did not accept that PIN")
	}
	s.mu.Lock()
	s.cookies = resp.Cookies()
	s.mu.Unlock()
	return nil
}

func (s *Service) client() *http.Client {
	if s.Client != nil {
		return s.Client
	}
	return http.DefaultClient
}

func unreachable(peer Peer, err error) error {
	var urlErr *url.Error
	if errors.As(err, &urlErr) {
		err = urlErr.Err
	}
	return fmt.Errorf("could not reach the HostMan at %s: %v", peer.URL, err)
}

// authorize lets the other instance's key into every host this one is in
// touch with, in the background and once per host: the hosts it was just told
// about are no use to it until then. A host that is down now is tried again
// after a later exchange.
func (s *Service) authorize(key string) {
	if s.Hosts == nil || strings.TrimSpace(key) == "" {
		return
	}
	s.mu.Lock()
	if s.authorizing {
		s.mu.Unlock()
		return
	}
	s.authorizing = true
	if s.authorized == nil {
		s.authorized = map[string]bool{}
	}
	s.mu.Unlock()

	go func() {
		defer func() {
			s.mu.Lock()
			s.authorizing = false
			s.mu.Unlock()
		}()
		ctx := context.Background()
		hosts, err := s.DB.ListHosts(ctx)
		if err != nil {
			return
		}
		for _, h := range hosts {
			mark := fmt.Sprintf("%d %s", h.ID, key)
			s.mu.Lock()
			done := s.authorized[mark]
			s.mu.Unlock()
			if done || h.Status != store.StatusOnline {
				continue
			}
			hostCtx, cancel := context.WithTimeout(ctx, authorizeTimeout)
			err := s.Hosts.AuthorizeKey(hostCtx, h, key)
			cancel()
			if err != nil {
				s.log().Warn("sync: could not let the other HostMan's key into a host", "host", h.Name, "err", err)
				continue
			}
			s.mu.Lock()
			s.authorized[mark] = true
			s.mu.Unlock()
		}
	}()
}

// NormalizeURL turns what a person types for another HostMan — a name, an
// address, with or without a port or a scheme — into the base URL to call.
func NormalizeURL(address string) (string, error) {
	address = strings.TrimSpace(address)
	if address == "" {
		return "", errors.New("the other HostMan's address is needed")
	}
	if !strings.Contains(address, "://") {
		address = "http://" + address
	}
	u, err := url.Parse(address)
	if err != nil || u.Hostname() == "" || (u.Scheme != "http" && u.Scheme != "https") {
		return "", errors.New("that is not an address HostMan can call: try nakedpi.local or 192.168.1.5:8899")
	}
	host := u.Host
	if u.Port() == "" && u.Scheme == "http" {
		host = net.JoinHostPort(u.Hostname(), DefaultPort)
	}
	return u.Scheme + "://" + host, nil
}
