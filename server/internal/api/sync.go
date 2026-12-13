package api

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"time"

	"github.com/chinmay28/hostman/server/internal/peersync"
	"github.com/chinmay28/hostman/server/internal/store"
)

// Syncing with another HostMan. Pairing, the state of it and settling
// conflicts are for the Settings screen; the exchange is what the other
// instance calls. All of it sits behind the PIN like everything else, so an
// instance is let in exactly as a person is: by knowing it.

// pairTimeout bounds the first exchange a pairing waits for.
const pairTimeout = 40 * time.Second

func (s *Server) syncService(w http.ResponseWriter) *peersync.Service {
	if s.Sync == nil {
		writeError(w, http.StatusServiceUnavailable, "syncing is not available on this HostMan")
	}
	return s.Sync
}

func (s *Server) writeSyncStatus(w http.ResponseWriter, r *http.Request) {
	status, err := s.Sync.Status(r.Context())
	if err != nil {
		s.Log.Error("api: sync status", "err", err)
		writeError(w, http.StatusInternalServerError, "could not read the sync status")
		return
	}
	writeJSON(w, http.StatusOK, status)
}

func (s *Server) handleSyncStatus(w http.ResponseWriter, r *http.Request) {
	if s.syncService(w) == nil {
		return
	}
	s.writeSyncStatus(w, r)
}

// handleSyncPair points this HostMan at another. It answers only once a first
// exchange has worked, and with why not when it has not.
func (s *Server) handleSyncPair(w http.ResponseWriter, r *http.Request) {
	if s.syncService(w) == nil {
		return
	}
	var in struct {
		Address string `json:"address"`
		PIN     string `json:"pin"`
	}
	if err := decodeJSON(r, &in); err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), pairTimeout)
	defer cancel()
	if err := s.Sync.Pair(ctx, in.Address, in.PIN); err != nil {
		writeError(w, http.StatusBadGateway, err.Error())
		return
	}
	s.Log.Info("api: syncing with another HostMan", "address", in.Address)
	s.writeSyncStatus(w, r)
}

func (s *Server) handleSyncUnpair(w http.ResponseWriter, r *http.Request) {
	if s.syncService(w) == nil {
		return
	}
	if err := s.Sync.Unpair(r.Context()); err != nil {
		s.Log.Error("api: stop syncing", "err", err)
		writeError(w, http.StatusInternalServerError, "could not stop syncing")
		return
	}
	s.writeSyncStatus(w, r)
}

// handleSyncRun syncs now instead of at the next interval.
func (s *Server) handleSyncRun(w http.ResponseWriter, r *http.Request) {
	if s.syncService(w) == nil {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), pairTimeout)
	defer cancel()
	if err := s.Sync.Sync(ctx); err != nil {
		code := http.StatusBadGateway
		if errors.Is(err, peersync.ErrNoPeer) {
			code = http.StatusConflict
		}
		writeError(w, code, err.Error())
		return
	}
	s.writeSyncStatus(w, r)
}

// handleSyncResolve settles one conflict: keep "mine" or "theirs".
func (s *Server) handleSyncResolve(w http.ResponseWriter, r *http.Request) {
	if s.syncService(w) == nil {
		return
	}
	var in struct {
		Kind string `json:"kind"`
		Key  string `json:"key"`
		Keep string `json:"keep"`
	}
	if err := decodeJSON(r, &in); err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	if in.Keep != "mine" && in.Keep != "theirs" {
		writeError(w, http.StatusBadRequest, `keep is "mine" or "theirs"`)
		return
	}
	err := s.Sync.Resolve(r.Context(), in.Kind, in.Key, in.Keep == "theirs")
	switch {
	case errors.Is(err, store.ErrHomeHost):
		writeError(w, http.StatusConflict, err.Error())
		return
	case errors.Is(err, store.ErrNotFound):
		writeError(w, http.StatusNotFound, "that conflict is already settled")
		return
	case err != nil:
		s.Log.Error("api: settle sync conflict", "err", err)
		writeError(w, http.StatusInternalServerError, err.Error())
		return
	}
	s.writeSyncStatus(w, r)
}

// handleSyncExchange is the other HostMan calling: it takes that one's state
// and answers with this one's.
func (s *Server) handleSyncExchange(w http.ResponseWriter, r *http.Request) {
	if s.syncService(w) == nil {
		return
	}
	// Not decodeJSON: a newer HostMan may send fields this one has not heard
	// of, and the format number is what says whether that matters.
	var in peersync.Envelope
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 16<<20)).Decode(&in); err != nil {
		writeError(w, http.StatusBadRequest, "invalid request body: "+err.Error())
		return
	}
	out, err := s.Sync.Receive(r.Context(), &in)
	if errors.Is(err, peersync.ErrFormat) || errors.Is(err, peersync.ErrSelf) {
		writeError(w, http.StatusConflict, err.Error())
		return
	}
	if err != nil {
		s.Log.Error("api: sync exchange", "err", err)
		writeError(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, out)
}

// SyncApplied is what follows a sync changing things here: the same letting go
// that deleting a host from this screen does, and forwards brought into line
// with the apps there now are.
func (s *Server) SyncApplied(res *store.SyncResult) {
	for _, id := range res.RemovedHostIDs {
		s.Hosts.Forget(id)
		s.Shells.CloseHost(id)
		s.Claude.CloseHost(id)
	}
	s.kickForwards()
}
