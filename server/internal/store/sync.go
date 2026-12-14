package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"maps"
	"net"
	"reflect"
	"sort"
	"strings"
	"time"
)

// Syncing two HostMan instances.
//
// Each instance keeps working by itself, and two that sync end up holding the
// same hosts, apps and installations. Nothing here talks to a network: this
// file turns the database into a SyncState to hand to the other instance
// (ExportSync), and folds the other instance's SyncState into the database
// (ApplySync). Package peersync carries the one to the other.
//
// The contract:
//
//   - A record carries a version vector (VV). Whichever copy has seen
//     everything the other has is the newer one and replaces it; that is how a
//     change made while the other instance was down arrives when it is back.
//   - A deletion is a record too (a tombstone), so "removed over there" can be
//     told from "never heard of it".
//   - Where each side made a change the other has not seen, and the results
//     differ, nothing is overwritten: both keep their own copy and the pair is
//     listed by ListSyncConflicts until ResolveSyncConflict says which to keep.
//   - Applying the same state twice, or an old one, changes nothing, so an
//     exchange that fails half way is simply repeated.
//
// What is shared is what a person entered: a host's name and how to reach it,
// an app's definition, which app is on which host and with what parameters.
// What each instance finds out for itself — status, telemetry, health,
// deployment logs — stays its own. The app that updates HostMan stays behind
// as well, since it is about one machine. The machine an instance runs on is
// shared under an address the other can use rather than 127.0.0.1, and its
// own instance has the last word on that address and on whether it exists.

// The kinds of record that sync.
const (
	SyncKindHost         = "host"
	SyncKindApp          = "app"
	SyncKindInstallation = "installation"
)

// settingSyncHomeAddress is the address the home host was last shared under.
const settingSyncHomeAddress = "sync_home_address"

// SyncHost is the part of a host both instances hold.
type SyncHost struct {
	UID      string `json:"uid"`
	Name     string `json:"name"`
	Address  string `json:"address"`
	Port     int    `json:"port"`
	Username string `json:"username"`
	// HostKey is the SSH host key the sender pinned. It is taken only by an
	// instance that has pinned none, and is not part of what is compared.
	HostKey string `json:"hostKey,omitempty"`
	VV      VV     `json:"vv"`

	id int64
	// home is the machine this instance runs on, held here at a loopback
	// address: Address is then the one it is shared under.
	home bool
}

// SyncApp is an app's definition.
type SyncApp struct {
	UID               string  `json:"uid"`
	Name              string  `json:"name"`
	Description       string  `json:"description"`
	InstallCommand    string  `json:"installCommand"`
	UninstallCommand  string  `json:"uninstallCommand"`
	Params            []Param `json:"params"`
	HealthType        string  `json:"healthType"`
	HealthTarget      string  `json:"healthTarget"`
	ForwardPort       int     `json:"forwardPort"`
	ForwardTargetPort int     `json:"forwardTargetPort"`
	VV                VV      `json:"vv"`

	id int64
}

// SyncInstallation is an app on a host, named by the uids of the two.
type SyncInstallation struct {
	AppUID      string            `json:"appUid"`
	HostUID     string            `json:"hostUid"`
	Params      map[string]string `json:"params"`
	InstalledAt time.Time         `json:"installedAt"`
	// Label is "app on host", for a person to read.
	Label string `json:"label"`
	VV    VV     `json:"vv"`

	id int64
}

// SyncTombstone records that something was deleted, and at what version.
type SyncTombstone struct {
	Kind  string `json:"kind"`
	Key   string `json:"key"`
	Label string `json:"label"`
	VV    VV     `json:"vv"`
}

// SyncState is everything one instance shares with another.
type SyncState struct {
	// Instance names the database this came from in every version vector.
	Instance      string             `json:"instance"`
	Hosts         []SyncHost         `json:"hosts"`
	Apps          []SyncApp          `json:"apps"`
	Installations []SyncInstallation `json:"installations"`
	Tombstones    []SyncTombstone    `json:"tombstones"`
}

// SyncResult is what applying a state changed here.
type SyncResult struct {
	Added     int `json:"added"`
	Updated   int `json:"updated"`
	Removed   int `json:"removed"`
	Conflicts int `json:"conflicts"`
	// RemovedHostIDs are the ids of hosts that went, for whatever holds
	// something in memory about a host to let go of it.
	RemovedHostIDs []int64 `json:"-"`
}

// Changed reports whether anything was written that a screen would show.
func (r *SyncResult) Changed() bool { return r.Added+r.Updated+r.Removed > 0 }

// SyncConflict is one record both instances changed while out of touch.
type SyncConflict struct {
	Kind  string `json:"kind"`
	Key   string `json:"key"`
	Label string `json:"label"`
	// Mine and Theirs are the two copies as fields to show side by side. A
	// nil one means that side deleted the record.
	Mine   map[string]string `json:"mine"`
	Theirs map[string]string `json:"theirs"`
}

// ErrHomeHost is returned when resolving a conflict would delete the machine
// this instance runs on.
var ErrHomeHost = errors.New("this is the machine HostMan runs on; it can only be removed from its own HostMan")

// SyncInstance returns the name this database goes by in version vectors.
func (d *DB) SyncInstance(ctx context.Context) (string, error) {
	var instance string
	err := d.sql.QueryRowContext(ctx, `SELECT instance FROM sync_local`).Scan(&instance)
	return instance, err
}

// ExportSync returns what this instance shares.
func (d *DB) ExportSync(ctx context.Context) (*SyncState, error) {
	tx, err := d.sql.BeginTx(ctx, nil)
	if err != nil {
		return nil, err
	}
	defer tx.Rollback()

	m, err := newMerger(ctx, tx)
	if err != nil {
		return nil, err
	}
	if err := m.noteHomeAddress(); err != nil {
		return nil, err
	}
	state := m.state()
	return state, tx.Commit()
}

// ApplySync folds another instance's state into this one; see the contract at
// the top of this file. The whole of it is applied or none of it.
func (d *DB) ApplySync(ctx context.Context, remote *SyncState) (*SyncResult, error) {
	tx, err := d.sql.BeginTx(ctx, nil)
	if err != nil {
		return nil, err
	}
	defer tx.Rollback()

	m, err := newMerger(ctx, tx)
	if err != nil {
		return nil, err
	}
	if remote.Instance == m.instance {
		return nil, errors.New("that state came from this database")
	}
	if err := m.begin(); err != nil {
		return nil, err
	}
	// The conflicts are whatever this state disagrees about; the last list
	// was about the last state.
	if _, err := tx.ExecContext(ctx, `DELETE FROM sync_conflicts`); err != nil {
		return nil, err
	}

	remoteTombs := map[string]SyncTombstone{}
	for _, t := range remote.Tombstones {
		remoteTombs[t.Kind+" "+t.Key] = t
	}
	tombsOf := func(kind string) []SyncTombstone {
		var out []SyncTombstone
		for _, t := range remote.Tombstones {
			if t.Kind == kind {
				out = append(out, t)
			}
		}
		return out
	}

	// Hosts and apps first: an installation needs both of its ends.
	hosts, hostAlias := reconcile(m, m.hostOps(), m.hosts, usableHosts(remote.Hosts))
	if err := m.err; err != nil {
		return nil, err
	}
	if err := merge(m, m.hostOps(), m.hosts, hosts, tombsOf(SyncKindHost)); err != nil {
		return nil, err
	}
	apps, appAlias := reconcile(m, m.appOps(), m.apps, remote.Apps)
	if err := m.err; err != nil {
		return nil, err
	}
	if err := merge(m, m.appOps(), m.apps, apps, tombsOf(SyncKindApp)); err != nil {
		return nil, err
	}

	installs := make([]SyncInstallation, 0, len(remote.Installations))
	for _, in := range remote.Installations {
		if alias, ok := appAlias[in.AppUID]; ok {
			in.AppUID = alias
		}
		if alias, ok := hostAlias[in.HostUID]; ok {
			in.HostUID = alias
		}
		installs = append(installs, in)
	}
	if err := merge(m, m.installationOps(), m.installations, installs, tombsOf(SyncKindInstallation)); err != nil {
		return nil, err
	}

	if err := m.end(); err != nil {
		return nil, err
	}
	if err := tx.Commit(); err != nil {
		return nil, err
	}
	return &m.result, nil
}

// ListSyncConflicts returns what the last sync found changed on both sides.
func (d *DB) ListSyncConflicts(ctx context.Context) ([]*SyncConflict, error) {
	tx, err := d.sql.BeginTx(ctx, nil)
	if err != nil {
		return nil, err
	}
	defer tx.Rollback()
	m, err := newMerger(ctx, tx)
	if err != nil {
		return nil, err
	}
	rows, err := tx.QueryContext(ctx, `SELECT kind, key, label, theirs FROM sync_conflicts ORDER BY kind, label, key`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []*SyncConflict{}
	for rows.Next() {
		var c SyncConflict
		var theirs string
		if err := rows.Scan(&c.Kind, &c.Key, &c.Label, &theirs); err != nil {
			return nil, err
		}
		switch c.Kind {
		case SyncKindHost:
			c.Mine, c.Theirs = sides(m.hostOps(), m.hosts, c.Key, theirs)
		case SyncKindApp:
			c.Mine, c.Theirs = sides(m.appOps(), m.apps, c.Key, theirs)
		case SyncKindInstallation:
			c.Mine, c.Theirs = sides(m.installationOps(), m.installations, c.Key, theirs)
		}
		out = append(out, &c)
	}
	return out, rows.Err()
}

// ResolveSyncConflict settles a conflict by keeping one side's copy. The
// result counts as newer than both, so the other instance takes it at the next
// sync without asking again. ErrNotFound where there is no such conflict.
func (d *DB) ResolveSyncConflict(ctx context.Context, kind, key string, keepTheirs bool) (*SyncResult, error) {
	tx, err := d.sql.BeginTx(ctx, nil)
	if err != nil {
		return nil, err
	}
	defer tx.Rollback()
	m, err := newMerger(ctx, tx)
	if err != nil {
		return nil, err
	}
	var theirs, theirVV string
	err = tx.QueryRowContext(ctx, `SELECT theirs, their_vv FROM sync_conflicts WHERE kind = ? AND key = ?`, kind, key).
		Scan(&theirs, &theirVV)
	if err == sql.ErrNoRows {
		return nil, ErrNotFound
	}
	if err != nil {
		return nil, err
	}
	if err := m.begin(); err != nil {
		return nil, err
	}
	switch kind {
	case SyncKindHost:
		err = resolve(m, m.hostOps(), m.hosts, key, theirs, decodeVV(theirVV), keepTheirs)
	case SyncKindApp:
		err = resolve(m, m.appOps(), m.apps, key, theirs, decodeVV(theirVV), keepTheirs)
	case SyncKindInstallation:
		err = resolve(m, m.installationOps(), m.installations, key, theirs, decodeVV(theirVV), keepTheirs)
	default:
		err = ErrNotFound
	}
	if err != nil {
		return nil, err
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM sync_conflicts WHERE kind = ? AND key = ?`, kind, key); err != nil {
		return nil, err
	}
	if err := m.end(); err != nil {
		return nil, err
	}
	if err := tx.Commit(); err != nil {
		return nil, err
	}
	return &m.result, nil
}

// --- deciding ---

// verdict is what to do about a record both sides know of.
type verdict int

const (
	keepMine   verdict = iota // theirs is the same or older
	takeTheirs                // theirs has seen everything mine has, and more
	joinBoth                  // changed on both sides, to the same thing
	conflict                  // changed on both sides, differently
)

// decide compares the two copies of one record. live is whether that side
// still has the record rather than a tombstone; same is whether two live copies
// say the same thing.
func decide(mine VV, mineLive bool, theirs VV, theirsLive bool, same bool) verdict {
	switch theirs.Compare(mine) {
	case Newer:
		return takeTheirs
	case Concurrent:
		if mineLive == theirsLive && (!mineLive || same) {
			return joinBoth
		}
		return conflict
	}
	return keepMine
}

// --- the machinery ---

// errSkip is a record that cannot be written here yet — an installation whose
// host has not arrived, a name something else holds. It is left for a later
// sync rather than failing this one.
var errSkip = errors.New("skip")

// ops is what the merge needs to know about one kind of record.
type ops[R any] struct {
	kind  string
	key   func(R) string
	vv    func(R) VV
	label func(R) string
	// name is what must be unique among records of the kind, or "" where
	// nothing is.
	name func(R) string
	// rekey gives a local record another uid, in the database.
	rekey func(local R, uid string) (R, error)
	// withKey is the record under another uid, in memory.
	withKey func(R, string) R
	same    func(a, b R) bool
	// fields is the record as a person would read it.
	fields func(R) map[string]string
	// put writes r's content at version vv: over local, or as a new record
	// where local is nil.
	put func(local *R, r R, vv VV) error
	// setVV changes only a local record's version.
	setVV func(local R, vv VV) error
	// remove deletes a local record on the word of a deletion at version vv.
	// It reports false where the record refused to go.
	remove func(local R, vv VV) (bool, error)
}

type merger struct {
	ctx      context.Context
	tx       *sql.Tx
	instance string
	result   SyncResult
	err      error

	hosts         map[string]SyncHost
	apps          map[string]SyncApp
	installations map[string]SyncInstallation
	tombs         map[string]SyncTombstone // by kind + " " + key
	// reserved are names held by records that are not shared: nothing arriving
	// may take them.
	reservedHosts, reservedApps map[string]bool
}

// newMerger reads everything this instance shares, as the transaction sees it.
func newMerger(ctx context.Context, tx *sql.Tx) (*merger, error) {
	m := &merger{
		ctx: ctx, tx: tx,
		hosts: map[string]SyncHost{}, apps: map[string]SyncApp{},
		installations: map[string]SyncInstallation{}, tombs: map[string]SyncTombstone{},
		reservedHosts: map[string]bool{}, reservedApps: map[string]bool{},
	}
	if err := tx.QueryRowContext(ctx, `SELECT instance FROM sync_local`).Scan(&m.instance); err != nil {
		return nil, err
	}

	rows, err := tx.QueryContext(ctx, `SELECT id, uid, vv, name, address, port, username, host_key, is_self, addresses FROM hosts`)
	if err != nil {
		return nil, err
	}
	for rows.Next() {
		var h SyncHost
		var vv, addresses string
		var isSelf bool
		if err := rows.Scan(&h.id, &h.UID, &vv, &h.Name, &h.Address, &h.Port, &h.Username, &h.HostKey, &isSelf, &addresses); err != nil {
			rows.Close()
			return nil, err
		}
		h.VV = decodeVV(vv)
		if isLoopback(h.Address) {
			// 127.0.0.1 is a different machine on every instance. The home
			// host goes out under an address the probe found; any other
			// loopback host, or a home host not yet probed, is not shared.
			known := decodeAddresses(addresses)
			if !isSelf || len(known) == 0 {
				m.reservedHosts[h.Name] = true
				continue
			}
			h.home, h.Address = true, known[0].Address
		}
		m.hosts[h.UID] = h
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}

	rows, err = tx.QueryContext(ctx, `SELECT id, uid, vv, name, description, install_command, uninstall_command,
		params, health_type, health_target, forward_port, forward_target_port, self_update FROM apps`)
	if err != nil {
		return nil, err
	}
	for rows.Next() {
		var a SyncApp
		var vv, params string
		var selfUpdate bool
		if err := rows.Scan(&a.id, &a.UID, &vv, &a.Name, &a.Description, &a.InstallCommand, &a.UninstallCommand,
			&params, &a.HealthType, &a.HealthTarget, &a.ForwardPort, &a.ForwardTargetPort, &selfUpdate); err != nil {
			rows.Close()
			return nil, err
		}
		if selfUpdate {
			m.reservedApps[a.Name] = true
			continue
		}
		a.VV = decodeVV(vv)
		a.Params = []Param{}
		_ = json.Unmarshal([]byte(params), &a.Params)
		m.apps[a.UID] = a
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}

	rows, err = tx.QueryContext(ctx, `SELECT i.id, a.uid, h.uid, i.params, i.installed_at, i.vv, a.name, h.name
		FROM installations i JOIN apps a ON a.id = i.app_id JOIN hosts h ON h.id = i.host_id`)
	if err != nil {
		return nil, err
	}
	for rows.Next() {
		var in SyncInstallation
		var params, installed, vv, appName, hostName string
		if err := rows.Scan(&in.id, &in.AppUID, &in.HostUID, &params, &installed, &vv, &appName, &hostName); err != nil {
			rows.Close()
			return nil, err
		}
		// An installation is shared only where both of its ends are.
		if _, ok := m.apps[in.AppUID]; !ok {
			continue
		}
		if _, ok := m.hosts[in.HostUID]; !ok {
			continue
		}
		in.Params = map[string]string{}
		_ = json.Unmarshal([]byte(params), &in.Params)
		if t, err := parseSQLiteTime(installed); err == nil {
			in.InstalledAt = t
		}
		in.VV = decodeVV(vv)
		in.Label = appName + " on " + hostName
		m.installations[installationKey(in)] = in
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}

	rows, err = tx.QueryContext(ctx, `SELECT kind, key, label, vv FROM sync_tombstones`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	for rows.Next() {
		var t SyncTombstone
		var vv string
		if err := rows.Scan(&t.Kind, &t.Key, &t.Label, &vv); err != nil {
			return nil, err
		}
		t.VV = decodeVV(vv)
		m.tombs[t.Kind+" "+t.Key] = t
	}
	return m, rows.Err()
}

// state is what was read, in a stable order.
func (m *merger) state() *SyncState {
	s := &SyncState{
		Instance: m.instance,
		Hosts:    []SyncHost{}, Apps: []SyncApp{},
		Installations: []SyncInstallation{}, Tombstones: []SyncTombstone{},
	}
	for _, h := range m.hosts {
		s.Hosts = append(s.Hosts, h)
	}
	for _, a := range m.apps {
		s.Apps = append(s.Apps, a)
	}
	for _, in := range m.installations {
		s.Installations = append(s.Installations, in)
	}
	for _, t := range m.tombs {
		s.Tombstones = append(s.Tombstones, t)
	}
	sort.Slice(s.Hosts, func(i, j int) bool { return s.Hosts[i].UID < s.Hosts[j].UID })
	sort.Slice(s.Apps, func(i, j int) bool { return s.Apps[i].UID < s.Apps[j].UID })
	sort.Slice(s.Installations, func(i, j int) bool {
		return installationKey(s.Installations[i]) < installationKey(s.Installations[j])
	})
	sort.Slice(s.Tombstones, func(i, j int) bool {
		a, b := s.Tombstones[i], s.Tombstones[j]
		return a.Kind+" "+a.Key < b.Kind+" "+b.Key
	})
	return s
}

// noteHomeAddress counts a change when the address the home host is shared
// under has moved (a new DHCP lease, another network). Nobody edited the host,
// so no trigger saw it, but the other instance has to hear.
func (m *merger) noteHomeAddress() error {
	for uid, h := range m.hosts {
		if !h.home {
			continue
		}
		var last string
		err := m.tx.QueryRowContext(m.ctx, `SELECT value FROM settings WHERE key = ?`, settingSyncHomeAddress).Scan(&last)
		if err != nil && err != sql.ErrNoRows {
			return err
		}
		if last == h.Address {
			continue
		}
		if last != "" {
			h.VV = h.VV.Bump(m.instance)
			if _, err := m.tx.ExecContext(m.ctx, `UPDATE hosts SET vv = ? WHERE id = ?`, h.VV.encode(), h.id); err != nil {
				return err
			}
			m.hosts[uid] = h
		}
		if _, err := m.tx.ExecContext(m.ctx, `
			INSERT INTO settings (key, value) VALUES (?, ?)
			ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = datetime('now')`,
			settingSyncHomeAddress, h.Address); err != nil {
			return err
		}
	}
	return nil
}

// begin and end bracket the writes of a sync, which are another instance's
// changes and must not be counted as this one's. The flag never leaves the
// transaction, so no other writer sees it set.
func (m *merger) begin() error {
	_, err := m.tx.ExecContext(m.ctx, `UPDATE sync_local SET applying = 1`)
	return err
}

func (m *merger) end() error {
	_, err := m.tx.ExecContext(m.ctx, `UPDATE sync_local SET applying = 0`)
	return err
}

func (m *merger) putTomb(kind, key, label string, vv VV) error {
	_, err := m.tx.ExecContext(m.ctx,
		`INSERT OR REPLACE INTO sync_tombstones (kind, key, vv, label) VALUES (?, ?, ?, ?)`,
		kind, key, vv.encode(), label)
	return err
}

func (m *merger) dropTomb(kind, key string) error {
	_, err := m.tx.ExecContext(m.ctx, `DELETE FROM sync_tombstones WHERE kind = ? AND key = ?`, kind, key)
	return err
}

// reconcile deals with a record that both instances made separately under the
// same name: two uids for what a person thinks of as one thing, of which the
// database will only hold one. The two become one record under the smaller
// uid — a rule both sides reach the same answer by — and are then compared like
// any other pair. It returns the remote records as they are to be merged, and
// which remote uids now go by a local one.
func reconcile[R any](m *merger, o ops[R], local map[string]R, remote []R) ([]R, map[string]string) {
	alias := map[string]string{}
	remoteKeys := map[string]bool{}
	for _, r := range remote {
		remoteKeys[o.key(r)] = true
	}
	byName := map[string]string{}
	for key, l := range local {
		byName[o.name(l)] = key
	}
	reserved := m.reservedHosts
	if o.kind == SyncKindApp {
		reserved = m.reservedApps
	}

	out := make([]R, 0, len(remote))
	for _, r := range remote {
		key := o.key(r)
		if reserved[o.name(r)] {
			continue
		}
		localKey, clash := byName[o.name(r)]
		_, known := local[key]
		// A pair that already shares a uid, or a name whose local holder the
		// other side knows as something else, is not this case.
		if known || !clash || remoteKeys[localKey] {
			out = append(out, r)
			continue
		}
		if key < localKey {
			renamed, err := o.rekey(local[localKey], key)
			if err != nil {
				m.err = err
				return nil, nil
			}
			delete(local, localKey)
			local[key] = renamed
			byName[o.name(r)] = key
			alias[localKey] = key
		} else {
			alias[key] = localKey
			r = o.withKey(r, localKey)
		}
		out = append(out, r)
	}
	return out, alias
}

// merge folds the remote records and tombstones of one kind into the local
// ones.
func merge[R any](m *merger, o ops[R], local map[string]R, remote []R, remoteTombs []SyncTombstone) error {
	skipped := func(err error) (bool, error) {
		if errors.Is(err, errSkip) {
			return true, nil
		}
		return false, err
	}

	for _, r := range remote {
		key := o.key(r)
		l, live := local[key]
		tomb, dead := m.tombs[o.kind+" "+key]
		switch {
		case live:
			switch decide(o.vv(l), true, o.vv(r), true, o.same(l, r)) {
			case takeTheirs:
				if skip, err := skipped(o.put(&l, r, o.vv(r))); err != nil {
					return err
				} else if !skip {
					m.result.Updated++
				}
			case joinBoth:
				if err := o.setVV(l, o.vv(l).Merge(o.vv(r))); err != nil {
					return err
				}
			case conflict:
				if err := m.noteConflict(o.kind, key, o.label(l), mustJSON(r), o.vv(r)); err != nil {
					return err
				}
			}
		case dead:
			switch decide(tomb.VV, false, o.vv(r), true, false) {
			case takeTheirs:
				if skip, err := skipped(o.put(nil, r, o.vv(r))); err != nil {
					return err
				} else if !skip {
					if err := m.dropTomb(o.kind, key); err != nil {
						return err
					}
					m.result.Added++
				}
			case conflict:
				if err := m.noteConflict(o.kind, key, o.label(r), mustJSON(r), o.vv(r)); err != nil {
					return err
				}
			}
		default:
			if skip, err := skipped(o.put(nil, r, o.vv(r))); err != nil {
				return err
			} else if !skip {
				m.result.Added++
			}
		}
	}

	for _, t := range remoteTombs {
		l, live := local[t.Key]
		tomb, dead := m.tombs[o.kind+" "+t.Key]
		switch {
		case live:
			switch decide(o.vv(l), true, t.VV, false, false) {
			case takeTheirs:
				gone, err := o.remove(l, t.VV)
				if err != nil {
					return err
				}
				if gone {
					if err := m.putTomb(o.kind, t.Key, t.Label, t.VV); err != nil {
						return err
					}
					m.result.Removed++
				}
			case conflict:
				if err := m.noteConflict(o.kind, t.Key, o.label(l), "", t.VV); err != nil {
					return err
				}
			}
		case dead:
			switch decide(tomb.VV, false, t.VV, false, true) {
			case takeTheirs:
				if err := m.putTomb(o.kind, t.Key, t.Label, t.VV); err != nil {
					return err
				}
			case joinBoth:
				if err := m.putTomb(o.kind, t.Key, t.Label, tomb.VV.Merge(t.VV)); err != nil {
					return err
				}
			}
		default:
			// Kept so that it is passed on, and so that a copy of the record
			// arriving late from somewhere is known to be stale.
			if err := m.putTomb(o.kind, t.Key, t.Label, t.VV); err != nil {
				return err
			}
		}
	}
	return nil
}

func (m *merger) noteConflict(kind, key, label, theirs string, vv VV) error {
	m.result.Conflicts++
	_, err := m.tx.ExecContext(m.ctx,
		`INSERT OR REPLACE INTO sync_conflicts (kind, key, label, theirs, their_vv) VALUES (?, ?, ?, ?, ?)`,
		kind, key, label, theirs, vv.encode())
	return err
}

// resolve keeps one side of a conflict, at a version that has seen both and
// counts the pick itself as a change made here. Without that count, picks
// that differ on the two sides would land on one identical version and each
// side would keep its own for good; with it they are two changes made apart,
// and are asked about again.
func resolve[R any](m *merger, o ops[R], local map[string]R, key, theirs string, theirVV VV, keepTheirs bool) error {
	l, live := local[key]
	tomb, dead := m.tombs[o.kind+" "+key]
	mine := VV{}
	switch {
	case live:
		mine = o.vv(l)
	case dead:
		mine = tomb.VV
	}
	vv := mine.Merge(theirVV).Bump(m.instance)

	if !keepTheirs {
		if live {
			return o.setVV(l, vv)
		}
		return m.putTomb(o.kind, key, tomb.Label, vv)
	}

	if theirs == "" {
		if !live {
			return m.putTomb(o.kind, key, tomb.Label, vv)
		}
		gone, err := o.remove(l, vv)
		if err != nil {
			return err
		}
		if !gone {
			return ErrHomeHost
		}
		m.result.Removed++
		return m.putTomb(o.kind, key, o.label(l), vv)
	}
	var r R
	if err := json.Unmarshal([]byte(theirs), &r); err != nil {
		return fmt.Errorf("the other side's copy cannot be read: %w", err)
	}
	var into *R
	if live {
		into = &l
	}
	if err := o.put(into, r, vv); err != nil {
		if errors.Is(err, errSkip) {
			return errors.New("the other side's copy cannot be kept here yet: something it depends on, or its name, is in the way")
		}
		return err
	}
	if live {
		m.result.Updated++
		return nil
	}
	m.result.Added++
	return m.dropTomb(o.kind, key)
}

// sides renders a conflict's two copies for a person.
func sides[R any](o ops[R], local map[string]R, key, theirs string) (mine, their map[string]string) {
	if l, ok := local[key]; ok {
		mine = o.fields(l)
	}
	if theirs != "" {
		var r R
		if json.Unmarshal([]byte(theirs), &r) == nil {
			their = o.fields(r)
		}
	}
	return mine, their
}

// --- the three kinds ---

func (m *merger) hostOps() ops[SyncHost] {
	return ops[SyncHost]{
		kind:  SyncKindHost,
		key:   func(h SyncHost) string { return h.UID },
		vv:    func(h SyncHost) VV { return h.VV },
		label: func(h SyncHost) string { return h.Name },
		name:  func(h SyncHost) string { return h.Name },
		rekey: func(h SyncHost, uid string) (SyncHost, error) {
			h.UID = uid
			_, err := m.tx.ExecContext(m.ctx, `UPDATE hosts SET uid = ? WHERE id = ?`, uid, h.id)
			return h, err
		},
		withKey: func(h SyncHost, uid string) SyncHost { h.UID = uid; return h },
		same: func(a, b SyncHost) bool {
			return a.Name == b.Name && a.Address == b.Address && a.Port == b.Port && a.Username == b.Username
		},
		fields: func(h SyncHost) map[string]string {
			return map[string]string{
				"Name": h.Name, "Address": h.Address, "Port": fmt.Sprint(h.Port), "User": h.Username,
			}
		},
		put: func(local *SyncHost, r SyncHost, vv VV) error {
			if local == nil {
				_, err := m.tx.ExecContext(m.ctx,
					`INSERT INTO hosts (uid, vv, name, address, port, username, host_key) VALUES (?, ?, ?, ?, ?, ?, ?)`,
					r.UID, vv.encode(), r.Name, r.Address, r.Port, r.Username, r.HostKey)
				return skipTaken(err)
			}
			if local.home {
				// This instance reaches its own machine over loopback and
				// knows best where others can: the address stays, and where
				// the other side had a different one it is told again.
				if r.Address != local.Address {
					vv = vv.Merge(local.VV).Bump(m.instance)
				}
				_, err := m.tx.ExecContext(m.ctx,
					`UPDATE hosts SET name = ?, port = ?, username = ?, vv = ? WHERE id = ?`,
					r.Name, r.Port, r.Username, vv.encode(), local.id)
				return skipTaken(err)
			}
			_, err := m.tx.ExecContext(m.ctx, `
				UPDATE hosts SET name = ?, address = ?, port = ?, username = ?, vv = ?,
					host_key = CASE WHEN host_key = '' THEN ? ELSE host_key END
				WHERE id = ?`,
				r.Name, r.Address, r.Port, r.Username, vv.encode(), r.HostKey, local.id)
			return skipTaken(err)
		},
		setVV: func(h SyncHost, vv VV) error {
			_, err := m.tx.ExecContext(m.ctx, `UPDATE hosts SET vv = ? WHERE id = ?`, vv.encode(), h.id)
			return err
		},
		remove: func(h SyncHost, vv VV) (bool, error) {
			var isSelf bool
			if err := m.tx.QueryRowContext(m.ctx, `SELECT is_self FROM hosts WHERE id = ?`, h.id).Scan(&isSelf); err != nil {
				return false, err
			}
			if isSelf {
				// The machine this runs on is not the other instance's to
				// remove: it stays, as news newer than its removal.
				_, err := m.tx.ExecContext(m.ctx, `UPDATE hosts SET vv = ? WHERE id = ?`,
					h.VV.Merge(vv).Bump(m.instance).encode(), h.id)
				return false, err
			}
			if _, err := m.tx.ExecContext(m.ctx, `DELETE FROM hosts WHERE id = ?`, h.id); err != nil {
				return false, err
			}
			m.result.RemovedHostIDs = append(m.result.RemovedHostIDs, h.id)
			return true, nil
		},
	}
}

func (m *merger) appOps() ops[SyncApp] {
	content := func(a SyncApp) SyncApp {
		a.UID, a.VV, a.id = "", nil, 0
		a.Params = orEmptyParams(a.Params)
		return a
	}
	return ops[SyncApp]{
		kind:  SyncKindApp,
		key:   func(a SyncApp) string { return a.UID },
		vv:    func(a SyncApp) VV { return a.VV },
		label: func(a SyncApp) string { return a.Name },
		name:  func(a SyncApp) string { return a.Name },
		rekey: func(a SyncApp, uid string) (SyncApp, error) {
			a.UID = uid
			_, err := m.tx.ExecContext(m.ctx, `UPDATE apps SET uid = ? WHERE id = ?`, uid, a.id)
			return a, err
		},
		withKey: func(a SyncApp, uid string) SyncApp { a.UID = uid; return a },
		same:    func(a, b SyncApp) bool { return reflect.DeepEqual(content(a), content(b)) },
		fields: func(a SyncApp) map[string]string {
			f := map[string]string{
				"Name": a.Name, "Description": a.Description,
				"Install command": a.InstallCommand, "Uninstall command": a.UninstallCommand,
				"Parameters":   mustJSON(orEmptyParams(a.Params)),
				"Health check": strings.TrimSpace(a.HealthType + " " + a.HealthTarget),
				"Forwarding":   "",
			}
			if a.ForwardPort != 0 {
				f["Forwarding"] = fmt.Sprintf("%d to %d", a.ForwardPort, a.ForwardTargetPort)
			}
			return f
		},
		put: func(local *SyncApp, r SyncApp, vv VV) error {
			params := mustJSON(orEmptyParams(r.Params))
			if local == nil {
				_, err := m.tx.ExecContext(m.ctx, `
					INSERT INTO apps (uid, vv, name, description, install_command, uninstall_command, params,
						health_type, health_target, forward_port, forward_target_port)
					VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
					r.UID, vv.encode(), r.Name, r.Description, r.InstallCommand, r.UninstallCommand, params,
					r.HealthType, r.HealthTarget, r.ForwardPort, r.ForwardTargetPort)
				return skipTaken(err)
			}
			_, err := m.tx.ExecContext(m.ctx, `
				UPDATE apps SET name = ?, description = ?, install_command = ?, uninstall_command = ?, params = ?,
					health_type = ?, health_target = ?, forward_port = ?, forward_target_port = ?, vv = ?
				WHERE id = ?`,
				r.Name, r.Description, r.InstallCommand, r.UninstallCommand, params,
				r.HealthType, r.HealthTarget, r.ForwardPort, r.ForwardTargetPort, vv.encode(), local.id)
			return skipTaken(err)
		},
		setVV: func(a SyncApp, vv VV) error {
			_, err := m.tx.ExecContext(m.ctx, `UPDATE apps SET vv = ? WHERE id = ?`, vv.encode(), a.id)
			return err
		},
		remove: func(a SyncApp, _ VV) (bool, error) {
			_, err := m.tx.ExecContext(m.ctx, `DELETE FROM apps WHERE id = ?`, a.id)
			return err == nil, err
		},
	}
}

func installationKey(in SyncInstallation) string { return in.AppUID + "/" + in.HostUID }

func (m *merger) installationOps() ops[SyncInstallation] {
	return ops[SyncInstallation]{
		kind:  SyncKindInstallation,
		key:   installationKey,
		vv:    func(in SyncInstallation) VV { return in.VV },
		label: func(in SyncInstallation) string { return in.Label },
		same: func(a, b SyncInstallation) bool {
			return maps.Equal(orEmptyMap(a.Params), orEmptyMap(b.Params))
		},
		fields: func(in SyncInstallation) map[string]string {
			return map[string]string{"Parameters": mustJSON(orEmptyMap(in.Params))}
		},
		put: func(local *SyncInstallation, r SyncInstallation, vv VV) error {
			params := mustJSON(orEmptyMap(r.Params))
			if local != nil {
				_, err := m.tx.ExecContext(m.ctx,
					`UPDATE installations SET params = ?, vv = ?, updated_at = datetime('now') WHERE id = ?`,
					params, vv.encode(), local.id)
				return err
			}
			// The two ends are looked up now, not taken from what was read at
			// the start: they may have arrived in this very sync.
			var appID, hostID int64
			err := m.tx.QueryRowContext(m.ctx, `SELECT a.id, h.id FROM apps a, hosts h WHERE a.uid = ? AND h.uid = ?`,
				r.AppUID, r.HostUID).Scan(&appID, &hostID)
			if err == sql.ErrNoRows {
				return errSkip
			}
			if err != nil {
				return err
			}
			installed := r.InstalledAt
			if installed.IsZero() {
				installed = time.Now()
			}
			_, err = m.tx.ExecContext(m.ctx,
				`INSERT INTO installations (app_id, host_id, params, installed_at, vv) VALUES (?, ?, ?, ?, ?)`,
				appID, hostID, params, installed.UTC().Format("2006-01-02 15:04:05"), vv.encode())
			return skipTaken(err)
		},
		setVV: func(in SyncInstallation, vv VV) error {
			_, err := m.tx.ExecContext(m.ctx, `UPDATE installations SET vv = ? WHERE id = ?`, vv.encode(), in.id)
			return err
		},
		remove: func(in SyncInstallation, _ VV) (bool, error) {
			_, err := m.tx.ExecContext(m.ctx, `DELETE FROM installations WHERE id = ?`, in.id)
			return err == nil, err
		},
	}
}

// --- small things ---

// usableHosts drops what could not be a host here: a loopback address means
// the sender's own machine, which is not where this instance would land.
func usableHosts(in []SyncHost) []SyncHost {
	out := make([]SyncHost, 0, len(in))
	for _, h := range in {
		if h.UID == "" || isLoopback(h.Address) {
			continue
		}
		out = append(out, h)
	}
	return out
}

func isLoopback(address string) bool {
	if strings.EqualFold(address, "localhost") {
		return true
	}
	ip := net.ParseIP(address)
	return ip != nil && ip.IsLoopback()
}

// skipTaken turns "that name is taken" into a record to leave for later.
func skipTaken(err error) error {
	if err != nil && strings.Contains(err.Error(), "UNIQUE constraint failed") {
		return errSkip
	}
	return err
}

func mustJSON(v any) string {
	b, err := json.Marshal(v)
	if err != nil {
		return "{}"
	}
	return string(b)
}
