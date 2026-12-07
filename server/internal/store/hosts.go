package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"time"
)

// ErrNotFound is returned when a row does not exist.
var ErrNotFound = errors.New("not found")

// Host status values.
const (
	StatusUnknown = "unknown"
	StatusOnline  = "online"
	StatusOffline = "offline"
	StatusError   = "error"
)

// Host is a machine HostMan can reach over SSH.
type Host struct {
	ID         int64      `json:"id"`
	Name       string     `json:"name"`
	Address    string     `json:"address"`
	Port       int        `json:"port"`
	Username   string     `json:"username"`
	HostKey    string     `json:"-"` // trusted public key, pinned on first connect
	Status     string     `json:"status"`
	LastError  string     `json:"lastError"`
	LastSeenAt *time.Time `json:"lastSeenAt"`
	Hostname   string     `json:"hostname"`
	OS         string     `json:"os"`
	Kernel     string     `json:"kernel"`
	Arch       string     `json:"arch"`
	SudoOK     bool       `json:"sudoOk"`
	CreatedAt  time.Time  `json:"createdAt"`
	// IsSelf marks the machine HostMan itself is running on.
	IsSelf    bool   `json:"isSelf"`
	MachineID string `json:"-"`
	// VirtualBox is whether VBoxManage was on the host at the last probe. The
	// UI offers a screen for its virtual machines only where it was.
	VirtualBox bool `json:"virtualbox"`
	// Ollama is whether the ollama command was on the host at the last probe.
	// The UI offers a screen for its models only where it was.
	Ollama bool `json:"ollama"`
	// CanSleep is whether the host's kernel offered a suspend state at the
	// last probe. The UI disables Sleep where it did not.
	CanSleep bool `json:"canSleep"`
	// WakeMAC is the hardware address of the wired card that carried the
	// host's default route at the last probe, or empty where there was none.
	// It outlives the host going offline, which is when it is used.
	WakeMAC string `json:"wakeMac"`
	// Addresses is where the host could be reached at the last probe: its
	// IPv4 addresses, the default route's first. Never nil; empty until the
	// host has been probed, or where it would not say.
	Addresses []HostAddress `json:"addresses"`
}

// HostAddress is one address a host holds and the interface holding it.
type HostAddress struct {
	Interface string `json:"interface"`
	Address   string `json:"address"`
}

// encodeAddresses and decodeAddresses keep a host's addresses in one column.
// They are only ever read back whole, so a table of their own would be joins
// for nothing. Decoding never fails a read of the host over this one fact:
// anything that is not a list comes back as the empty one.
func encodeAddresses(a []HostAddress) string {
	if len(a) == 0 {
		return "[]"
	}
	b, err := json.Marshal(a)
	if err != nil {
		return "[]"
	}
	return string(b)
}

func decodeAddresses(s string) []HostAddress {
	a := []HostAddress{}
	if s == "" || json.Unmarshal([]byte(s), &a) != nil || a == nil {
		return []HostAddress{}
	}
	return a
}

const hostColumns = `id, name, address, port, username, host_key, status, last_error,
	last_seen_at, hostname, os, kernel, arch, sudo_ok, created_at, is_self, machine_id, virtualbox, ollama, can_sleep, wake_mac, addresses`

func scanHost(row interface{ Scan(...any) error }) (*Host, error) {
	var h Host
	var lastSeen sql.NullString
	var created, addresses string
	err := row.Scan(&h.ID, &h.Name, &h.Address, &h.Port, &h.Username, &h.HostKey,
		&h.Status, &h.LastError, &lastSeen, &h.Hostname, &h.OS, &h.Kernel, &h.Arch,
		&h.SudoOK, &created, &h.IsSelf, &h.MachineID, &h.VirtualBox, &h.Ollama, &h.CanSleep, &h.WakeMAC, &addresses)
	if err == sql.ErrNoRows {
		return nil, ErrNotFound
	}
	if err != nil {
		return nil, err
	}
	h.Addresses = decodeAddresses(addresses)
	if lastSeen.Valid {
		if t, err := parseSQLiteTime(lastSeen.String); err == nil {
			h.LastSeenAt = &t
		}
	}
	if t, err := parseSQLiteTime(created); err == nil {
		h.CreatedAt = t
	}
	return &h, nil
}

func parseSQLiteTime(s string) (time.Time, error) {
	for _, layout := range []string{time.RFC3339Nano, time.RFC3339, "2006-01-02 15:04:05"} {
		if t, err := time.Parse(layout, s); err == nil {
			return t.UTC(), nil
		}
	}
	return time.Time{}, errors.New("unrecognized time format: " + s)
}

// ListHosts returns all hosts, newest last.
func (d *DB) ListHosts(ctx context.Context) ([]*Host, error) {
	rows, err := d.sql.QueryContext(ctx, `SELECT `+hostColumns+` FROM hosts ORDER BY name`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	hosts := []*Host{}
	for rows.Next() {
		h, err := scanHost(rows)
		if err != nil {
			return nil, err
		}
		hosts = append(hosts, h)
	}
	return hosts, rows.Err()
}

// GetHost returns one host by id.
func (d *DB) GetHost(ctx context.Context, id int64) (*Host, error) {
	return scanHost(d.sql.QueryRowContext(ctx, `SELECT `+hostColumns+` FROM hosts WHERE id = ?`, id))
}

// CreateHost inserts a host and returns it with its assigned id.
func (d *DB) CreateHost(ctx context.Context, h *Host) (*Host, error) {
	res, err := d.sql.ExecContext(ctx,
		`INSERT INTO hosts (name, address, port, username) VALUES (?, ?, ?, ?)`,
		h.Name, h.Address, h.Port, h.Username)
	if err != nil {
		return nil, err
	}
	id, err := res.LastInsertId()
	if err != nil {
		return nil, err
	}
	return d.GetHost(ctx, id)
}

// UpdateHost writes the user-editable fields of a host.
func (d *DB) UpdateHost(ctx context.Context, h *Host) error {
	res, err := d.sql.ExecContext(ctx,
		`UPDATE hosts SET name = ?, address = ?, port = ?, username = ? WHERE id = ?`,
		h.Name, h.Address, h.Port, h.Username, h.ID)
	if err != nil {
		return err
	}
	return requireRow(res)
}

// DeleteHost removes a host and its metric history.
func (d *DB) DeleteHost(ctx context.Context, id int64) error {
	res, err := d.sql.ExecContext(ctx, `DELETE FROM hosts WHERE id = ?`, id)
	if err != nil {
		return err
	}
	return requireRow(res)
}

// SetHostKey pins the host's SSH public key after a first successful connect.
func (d *DB) SetHostKey(ctx context.Context, id int64, key string) error {
	_, err := d.sql.ExecContext(ctx, `UPDATE hosts SET host_key = ? WHERE id = ?`, key, id)
	return err
}

// HostFacts are the slow-changing details read from a host on connect.
type HostFacts struct {
	Hostname string
	OS       string
	Kernel   string
	Arch     string
	SudoOK   bool
	// MachineID is /etc/machine-id, which is how HostMan recognises the
	// machine it is running on regardless of the address used to reach it.
	MachineID string
	IsSelf    bool
	// VirtualBox is whether VBoxManage is installed, which decides whether the
	// host gets a virtual machines screen at all.
	VirtualBox bool
	// Ollama is whether the ollama command is installed, which decides
	// whether the host gets a models screen at all.
	Ollama bool
	// CanSleep is whether the kernel lists a suspend state, which decides
	// whether the host can be put to sleep.
	CanSleep bool
	// WakeMAC is the wired card's hardware address, for wake-on-LAN; empty
	// where the host is on Wi-Fi or would not say.
	WakeMAC string
	// Addresses is the host's IPv4 addresses, the default route's first.
	Addresses []HostAddress
}

// DownNoticeGrace is how long a host that accepted a power action may go on
// answering before its notice is taken to be stale. A host goes a few seconds
// after it accepts, and one shutting down keeps its SSH server up while its
// services stop, so a probe can succeed in between; that success must not wipe
// the explanation for the failures about to follow.
const DownNoticeGrace = 2 * time.Minute

// MarkHostOnline records a successful connection along with the host's facts.
//
// It also ends a notice left by MarkHostSentDown — the host is back — unless
// the host has not yet been seen down and DownNoticeGrace has not passed, which
// is a host still on its way.
func (d *DB) MarkHostOnline(ctx context.Context, id int64, f HostFacts) error {
	grace := fmt.Sprintf("-%d seconds", int(DownNoticeGrace.Seconds()))
	_, err := d.sql.ExecContext(ctx, `
		UPDATE hosts SET status = ?, last_error = '', last_seen_at = datetime('now'),
			hostname = ?, os = ?, kernel = ?, arch = ?, sudo_ok = ?, machine_id = ?, is_self = ?,
			virtualbox = ?, ollama = ?, can_sleep = ?, wake_mac = ?, addresses = ?,
			down_notice = CASE WHEN down_noted_at > datetime('now', ?) THEN down_notice ELSE '' END,
			down_noted_at = CASE WHEN down_noted_at > datetime('now', ?) THEN down_noted_at END
		WHERE id = ?`,
		StatusOnline, f.Hostname, f.OS, f.Kernel, f.Arch, f.SudoOK, f.MachineID, f.IsSelf,
		f.VirtualBox, f.Ollama, f.CanSleep, f.WakeMAC, encodeAddresses(f.Addresses), grace, grace, id)
	return err
}

// MarkHostFailed records a failed connection attempt.
//
// A host that is offline because HostMan sent it there keeps the notice from
// MarkHostSentDown as its error: that it was put to sleep explains the silence,
// and the dial error that silence produces does not. Any other status records
// the reason given — a changed host key is news whatever came before it.
//
// The failure also counts as having seen the host down, so the next successful
// connection ends the notice however soon it comes.
func (d *DB) MarkHostFailed(ctx context.Context, id int64, status, reason string) error {
	_, err := d.sql.ExecContext(ctx, `
		UPDATE hosts SET status = ?,
			last_error = CASE WHEN ? = ? AND down_notice != '' THEN down_notice ELSE ? END,
			down_noted_at = NULL
		WHERE id = ?`, status, status, StatusOffline, reason, id)
	return err
}

// MarkHostSentDown records that a host accepted a reboot, a shutdown or a
// sleep: it is offline from now, and notice says why. The notice stays the
// host's error through the failed connections that follow, until the host
// answers again (see MarkHostOnline and MarkHostFailed for exactly when).
func (d *DB) MarkHostSentDown(ctx context.Context, id int64, notice string) error {
	_, err := d.sql.ExecContext(ctx, `
		UPDATE hosts SET status = ?, last_error = ?, down_notice = ?, down_noted_at = datetime('now')
		WHERE id = ?`, StatusOffline, notice, notice, id)
	return err
}

func requireRow(res interface{ RowsAffected() (int64, error) }) error {
	n, err := res.RowsAffected()
	if err != nil {
		return err
	}
	if n == 0 {
		return ErrNotFound
	}
	return nil
}

// SelfHost returns the host HostMan is running on, if one has been identified.
func (d *DB) SelfHost(ctx context.Context) (*Host, error) {
	return scanHost(d.sql.QueryRowContext(ctx,
		`SELECT `+hostColumns+` FROM hosts WHERE is_self = 1 ORDER BY id LIMIT 1`))
}

// SetHostSelf marks (or unmarks) a host as the machine HostMan runs on.
func (d *DB) SetHostSelf(ctx context.Context, id int64, isSelf bool, machineID string) error {
	_, err := d.sql.ExecContext(ctx,
		`UPDATE hosts SET is_self = ?, machine_id = ? WHERE id = ?`, isSelf, machineID, id)
	return err
}
