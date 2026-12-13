// Package api exposes HostMan's REST API over HTTP.
package api

import (
	"encoding/json"
	"errors"
	"log/slog"
	"net/http"
	"strconv"
	"strings"
	"sync"

	"github.com/chinmay28/hostman/server/internal/claude"
	"github.com/chinmay28/hostman/server/internal/deploy"
	"github.com/chinmay28/hostman/server/internal/forward"
	"github.com/chinmay28/hostman/server/internal/hostops"
	"github.com/chinmay28/hostman/server/internal/hosts"
	"github.com/chinmay28/hostman/server/internal/peersync"
	"github.com/chinmay28/hostman/server/internal/shell"
	"github.com/chinmay28/hostman/server/internal/store"
)

// SelfManager is the slice of selfhost the API needs.
type SelfManager interface {
	MachineID() string
}

// Server holds the dependencies the handlers need.
type Server struct {
	DB     *store.DB
	Hosts  *hosts.Service
	Poller *hosts.Poller
	Runner *deploy.Runner
	Health *deploy.Checker
	// Ops runs administrative work on a host: files, crontabs, power.
	Ops *hostops.Service
	// Wake sends wake-on-LAN packets; nil means a wol.Repeater, the real thing.
	Wake        Waker
	wakeOnce    sync.Once
	wakeDefault Waker
	// Transfers holds the copies, moves and sends under way. They outlive
	// the requests that started them, which is why they live on the server.
	Transfers *hostops.Transfers
	// Shells holds the login shells open on hosts. They outlive the requests
	// that made them, which is why they live on the server and not in a handler.
	Shells *shell.Manager
	// Claude holds the Claude Code sessions open on hosts, which outlive
	// their screens the way shells do.
	Claude *claude.Manager
	Log    *slog.Logger
	// Self identifies the machine HostMan runs on; nil disables self-update.
	Self SelfManager
	// ManagedBy names what installs and updates HostMan here instead of
	// HostMan itself (the Android app, on a phone); empty for an ordinary
	// install. When set, Settings says so and self-update is refused.
	ManagedBy string
	// Version is the build this binary was made from.
	Version string
	// SelfRef is the git ref a self-update builds from by default.
	SelfRef string
	// Auth is nil when HostMan runs without a PIN.
	Auth *PinAuth
	// Forwards runs apps' port forwards; nil disables them.
	Forwards *forward.Manager
	// Port is the port HostMan's own web server listens on, which no app may
	// claim for a forward. Zero skips the check.
	Port int
	// Sync keeps this HostMan and another holding the same hosts and apps;
	// nil turns the sync endpoints off.
	Sync *peersync.Service
}

// Routes returns the API mux, to be mounted under /api/.
func (s *Server) Routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /api/health", s.handleHealth)

	mux.HandleFunc("GET /api/session", s.handleSessionStatus)
	mux.HandleFunc("POST /api/session", s.handleLogin)

	mux.HandleFunc("GET /api/settings/ssh", s.handleGetSSHKey)
	mux.HandleFunc("POST /api/settings/ssh/rotate", s.handleRotateSSHKey)

	mux.HandleFunc("GET /api/hosts", s.handleListHosts)
	mux.HandleFunc("POST /api/hosts", s.handleCreateHost)
	mux.HandleFunc("GET /api/hosts/{id}", s.handleGetHost)
	mux.HandleFunc("PATCH /api/hosts/{id}", s.handleUpdateHost)
	mux.HandleFunc("DELETE /api/hosts/{id}", s.handleDeleteHost)
	mux.HandleFunc("POST /api/hosts/{id}/test", s.handleTestHost)
	mux.HandleFunc("POST /api/hosts/{id}/provision", s.handleProvisionHost)
	mux.HandleFunc("GET /api/hosts/{id}/metrics", s.handleHostMetrics)
	mux.HandleFunc("POST /api/hosts/{id}/power", s.handleHostPower)
	mux.HandleFunc("POST /api/hosts/{id}/wake", s.handleHostWake)
	mux.HandleFunc("GET /api/hosts/{id}/power/schedule", s.handleGetPowerSchedule)
	mux.HandleFunc("PUT /api/hosts/{id}/power/schedule", s.handleSetPowerSchedule)
	mux.HandleFunc("DELETE /api/hosts/{id}/power/schedule", s.handleDeletePowerSchedule)
	mux.HandleFunc("GET /api/hosts/{id}/boot", s.handleHostBoot)
	mux.HandleFunc("POST /api/hosts/{id}/boot/journal", s.handleKeepJournal)

	mux.HandleFunc("GET /api/hosts/{id}/cron", s.handleGetCrontab)
	mux.HandleFunc("PUT /api/hosts/{id}/cron", s.handlePutCrontab)

	mux.HandleFunc("GET /api/hosts/{id}/services", s.handleListServices)
	mux.HandleFunc("POST /api/hosts/{id}/services", s.handleCreateService)
	mux.HandleFunc("DELETE /api/hosts/{id}/services", s.handleDeleteService)
	mux.HandleFunc("GET /api/hosts/{id}/services/unit", s.handleGetService)
	mux.HandleFunc("GET /api/hosts/{id}/services/logs", s.handleServiceLogs)
	mux.HandleFunc("POST /api/hosts/{id}/services/action", s.handleServiceAction)
	mux.HandleFunc("POST /api/hosts/{id}/services/reload", s.handleReloadServices)

	// A shell is opened and listed under its host; watching, typing at and
	// closing one is addressed by the session's own id, because the session is
	// the thing that persists and the screen may be a different phone.
	mux.HandleFunc("GET /api/hosts/{id}/shell", s.handleListShells)
	mux.HandleFunc("POST /api/hosts/{id}/shell", s.handleOpenShell)
	mux.HandleFunc("GET /api/shell/{sid}", s.handleGetShell)
	mux.HandleFunc("DELETE /api/shell/{sid}", s.handleCloseShell)
	mux.HandleFunc("GET /api/shell/{sid}/stream", s.handleShellStream)
	mux.HandleFunc("POST /api/shell/{sid}/input", s.handleShellInput)
	mux.HandleFunc("POST /api/shell/{sid}/resize", s.handleShellResize)

	// Claude Code on a host: getting it there is host administration under
	// the host, and a conversation is a session addressed by its own id, for
	// the same reason a shell is.
	mux.HandleFunc("GET /api/hosts/{id}/claude", s.handleClaudeStatus)
	mux.HandleFunc("POST /api/hosts/{id}/claude/install", s.handleClaudeInstall)
	mux.HandleFunc("POST /api/hosts/{id}/claude/login", s.handleClaudeLogin)
	mux.HandleFunc("POST /api/hosts/{id}/claude/login/code", s.handleClaudeLoginCode)
	mux.HandleFunc("DELETE /api/hosts/{id}/claude/login", s.handleClaudeCancelLogin)
	mux.HandleFunc("POST /api/hosts/{id}/claude/key", s.handleClaudeKey)
	mux.HandleFunc("GET /api/hosts/{id}/claude/sessions", s.handleListClaudeSessions)
	mux.HandleFunc("GET /api/hosts/{id}/claude/history", s.handleClaudeHistory)
	mux.HandleFunc("POST /api/hosts/{id}/claude/sessions", s.handleOpenClaudeSession)
	mux.HandleFunc("GET /api/claude/{sid}", s.handleGetClaudeSession)
	mux.HandleFunc("DELETE /api/claude/{sid}", s.handleCloseClaudeSession)
	mux.HandleFunc("GET /api/claude/{sid}/stream", s.handleClaudeStream)
	mux.HandleFunc("POST /api/claude/{sid}/message", s.handleClaudeMessage)
	mux.HandleFunc("POST /api/claude/{sid}/answer", s.handleClaudeAnswer)
	mux.HandleFunc("POST /api/claude/{sid}/model", s.handleClaudeModel)
	mux.HandleFunc("POST /api/claude/{sid}/mode", s.handleClaudeMode)
	mux.HandleFunc("POST /api/claude/{sid}/interrupt", s.handleClaudeInterrupt)

	mux.HandleFunc("GET /api/hosts/{id}/remote", s.handleRemoteSession)
	mux.HandleFunc("POST /api/hosts/{id}/remote", s.handleRemoteSetup)
	mux.HandleFunc("DELETE /api/hosts/{id}/remote", s.handleRemoteRemove)
	mux.HandleFunc("POST /api/hosts/{id}/remote/action", s.handleRemoteAction)

	// The downloader is deluge on the host. Adding a torrent is a POST to the
	// collection because that is what it is — one more torrent — and the daemon
	// itself is set up and taken away under /setup, so the two cannot be
	// confused for one another.
	mux.HandleFunc("GET /api/hosts/{id}/torrents", s.handleTorrents)
	mux.HandleFunc("POST /api/hosts/{id}/torrents", s.handleTorrentAdd)
	mux.HandleFunc("POST /api/hosts/{id}/torrents/action", s.handleTorrentAction)
	mux.HandleFunc("POST /api/hosts/{id}/torrents/setup", s.handleTorrentSetup)
	mux.HandleFunc("DELETE /api/hosts/{id}/torrents/setup", s.handleTorrentRemove)

	// VirtualBox machines on a host that has it: what is there, and one verb
	// at a time on one of them. Nothing here makes or deletes a machine.
	mux.HandleFunc("GET /api/hosts/{id}/vms", s.handleVMs)
	mux.HandleFunc("POST /api/hosts/{id}/vms/action", s.handleVMAction)

	// Ollama on a host that has it: what is on the disk and in memory,
	// pulling another model (detached; followed through GET), and one verb
	// at a time on a model or on the server. Talking to a model is the
	// terminal with `ollama run` typed into it, so it needs nothing here.
	mux.HandleFunc("GET /api/hosts/{id}/ollama", s.handleOllama)
	mux.HandleFunc("POST /api/hosts/{id}/ollama/pull", s.handleOllamaPull)
	mux.HandleFunc("POST /api/hosts/{id}/ollama/action", s.handleOllamaAction)

	mux.HandleFunc("GET /api/hosts/{id}/files", s.handleListFiles)
	mux.HandleFunc("DELETE /api/hosts/{id}/files", s.handleRemoveFile)
	mux.HandleFunc("GET /api/hosts/{id}/files/usage", s.handleFileUsage)
	mux.HandleFunc("GET /api/hosts/{id}/files/content", s.handleReadFile)
	mux.HandleFunc("PUT /api/hosts/{id}/files/content", s.handleWriteFile)
	mux.HandleFunc("POST /api/hosts/{id}/files/mkdir", s.handleMkdir)
	mux.HandleFunc("POST /api/hosts/{id}/files/rename", s.handleRenameFile)
	mux.HandleFunc("POST /api/hosts/{id}/files/chmod", s.handleChmodFile)
	// An upload is the file's own bytes, streamed through to the host.
	mux.HandleFunc("POST /api/hosts/{id}/files/upload", s.handleUploadFile)
	// And a download is the same the other way: a file as it is, a folder as
	// a tar of it.
	mux.HandleFunc("GET /api/hosts/{id}/files/download", s.handleDownloadFile)

	// Copying, moving and sending are jobs: started under the host they run
	// on, listed under every host they touch, and followed, cancelled and
	// dismissed by their own id.
	mux.HandleFunc("POST /api/hosts/{id}/files/copy", s.handleCopyFile)
	mux.HandleFunc("POST /api/hosts/{id}/files/move", s.handleMoveFile)
	mux.HandleFunc("POST /api/hosts/{id}/files/send", s.handleSendFile)
	mux.HandleFunc("GET /api/hosts/{id}/files/jobs", s.handleListFileJobs)
	mux.HandleFunc("GET /api/files/jobs/{jid}", s.handleGetFileJob)
	mux.HandleFunc("POST /api/files/jobs/{jid}/cancel", s.handleCancelFileJob)
	mux.HandleFunc("DELETE /api/files/jobs/{jid}", s.handleForgetFileJob)

	mux.HandleFunc("GET /api/apps", s.handleListApps)
	mux.HandleFunc("POST /api/apps", s.handleCreateApp)
	mux.HandleFunc("GET /api/apps/{id}", s.handleGetApp)
	mux.HandleFunc("PATCH /api/apps/{id}", s.handleUpdateApp)
	mux.HandleFunc("DELETE /api/apps/{id}", s.handleDeleteApp)
	mux.HandleFunc("POST /api/apps/{id}/deploy", s.handleDeployApp)
	mux.HandleFunc("GET /api/forwards", s.handleListForwards)

	mux.HandleFunc("GET /api/installations", s.handleListInstallations)
	mux.HandleFunc("GET /api/installations/{id}", s.handleGetInstallation)
	mux.HandleFunc("DELETE /api/installations/{id}", s.handleForgetInstallation)
	mux.HandleFunc("POST /api/installations/{id}/uninstall", s.handleUninstall)
	mux.HandleFunc("POST /api/installations/{id}/check", s.handleCheckInstallation)
	mux.HandleFunc("POST /api/installations/{id}/redeploy", s.handleRedeploy)

	mux.HandleFunc("GET /api/deployments", s.handleListDeployments)
	mux.HandleFunc("GET /api/deployments/{id}", s.handleGetDeployment)
	mux.HandleFunc("GET /api/deployments/{id}/stream", s.handleDeploymentStream)
	mux.HandleFunc("POST /api/deployments/{id}/cancel", s.handleCancelDeployment)

	mux.HandleFunc("GET /api/self", s.handleGetSelf)
	mux.HandleFunc("POST /api/self/update", s.handleSelfUpdate)

	mux.HandleFunc("GET /api/overview", s.handleOverview)

	// Syncing with another HostMan: the first five are for Settings, the last
	// is what the other instance calls.
	mux.HandleFunc("GET /api/sync", s.handleSyncStatus)
	mux.HandleFunc("PUT /api/sync/peer", s.handleSyncPair)
	mux.HandleFunc("DELETE /api/sync/peer", s.handleSyncUnpair)
	mux.HandleFunc("POST /api/sync/run", s.handleSyncRun)
	mux.HandleFunc("POST /api/sync/resolve", s.handleSyncResolve)
	mux.HandleFunc("POST "+peersync.ExchangePath, s.handleSyncExchange)

	return mux
}

// handleHealth is what the self-update health check polls, so it stays cheap and
// dependency-free. The version tells an upgrade whether the binary that came
// back up is the new one.
func (s *Server) handleHealth(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]string{"status": "ok", "version": s.Version})
}

// --- helpers ---

func writeJSON(w http.ResponseWriter, code int, body any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(code)
	if body == nil {
		return
	}
	if err := json.NewEncoder(w).Encode(body); err != nil {
		// The status line is already sent; nothing useful left to do.
		return
	}
}

// mustJSON encodes a value that is known to be encodable, for embedding in a
// server-sent event.
func mustJSON(v any) string {
	b, err := json.Marshal(v)
	if err != nil {
		return `{}`
	}
	return string(b)
}

type apiError struct {
	Error string `json:"error"`
}

func writeError(w http.ResponseWriter, code int, msg string) {
	writeJSON(w, code, apiError{Error: msg})
}

// writeStoreError maps a store error onto a status code.
func (s *Server) writeStoreError(w http.ResponseWriter, err error, action string) {
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "not found")
		return
	}
	if isUniqueViolation(err) {
		writeError(w, http.StatusConflict, "that name is already taken")
		return
	}
	s.Log.Error("api: "+action, "err", err)
	writeError(w, http.StatusInternalServerError, action+" failed")
}

func isUniqueViolation(err error) bool {
	return err != nil && strings.Contains(err.Error(), "UNIQUE constraint failed")
}

func decodeJSON(r *http.Request, dst any) error {
	return decodeJSONLimit(r, dst, 1<<20)
}

// decodeJSONLimit is decodeJSON with room for a request that legitimately
// carries bulk — the contents of a file being saved on a host.
func decodeJSONLimit(r *http.Request, dst any, limit int64) error {
	dec := json.NewDecoder(http.MaxBytesReader(nil, r.Body, limit))
	dec.DisallowUnknownFields()
	if err := dec.Decode(dst); err != nil {
		return errors.New("invalid request body: " + err.Error())
	}
	return nil
}

func pathID(r *http.Request) (int64, error) {
	return strconv.ParseInt(r.PathValue("id"), 10, 64)
}
