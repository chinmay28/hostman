// Package store owns the SQLite database: schema migrations and all queries.
package store

import (
	"context"
	"database/sql"
	"fmt"
	"os"
	"path/filepath"

	_ "modernc.org/sqlite"
)

// migrations are append-only. Never edit a migration that has shipped; add a
// new one instead — and add it at the end. A database records how many it has
// run, not which, so one slipped in above the last shifts every later
// migration down a place: an install that had already run them is handed one
// of them a second time and refuses to start. TestMigrationsAreOnlyAppended
// holds the order and fails when it is disturbed;
// TestUpgradesFromEveryShippedOrder holds the other orders that have been out.
var migrations = []string{
	`CREATE TABLE settings (
		key        TEXT PRIMARY KEY,
		value      TEXT NOT NULL,
		updated_at TEXT NOT NULL DEFAULT (datetime('now'))
	)`,
	`CREATE TABLE hosts (
		id           INTEGER PRIMARY KEY AUTOINCREMENT,
		name         TEXT NOT NULL UNIQUE,
		address      TEXT NOT NULL,
		port         INTEGER NOT NULL DEFAULT 22,
		username     TEXT NOT NULL,
		host_key     TEXT NOT NULL DEFAULT '',
		status       TEXT NOT NULL DEFAULT 'unknown',
		last_error   TEXT NOT NULL DEFAULT '',
		last_seen_at TEXT,
		hostname     TEXT NOT NULL DEFAULT '',
		os           TEXT NOT NULL DEFAULT '',
		kernel       TEXT NOT NULL DEFAULT '',
		arch         TEXT NOT NULL DEFAULT '',
		sudo_ok      INTEGER NOT NULL DEFAULT 0,
		created_at   TEXT NOT NULL DEFAULT (datetime('now'))
	)`,
	`CREATE TABLE metric_samples (
		id         INTEGER PRIMARY KEY AUTOINCREMENT,
		host_id    INTEGER NOT NULL REFERENCES hosts(id) ON DELETE CASCADE,
		taken_at   TEXT NOT NULL,
		cpu_pct    REAL NOT NULL,
		mem_used   INTEGER NOT NULL,
		mem_total  INTEGER NOT NULL,
		swap_used  INTEGER NOT NULL DEFAULT 0,
		swap_total INTEGER NOT NULL DEFAULT 0,
		load1      REAL NOT NULL,
		uptime_s   INTEGER NOT NULL DEFAULT 0,
		temp_c     REAL,
		disks      TEXT NOT NULL DEFAULT '[]'
	)`,
	`CREATE INDEX idx_metric_samples_host_time ON metric_samples(host_id, taken_at)`,
	`CREATE TABLE apps (
		id              INTEGER PRIMARY KEY AUTOINCREMENT,
		name            TEXT NOT NULL UNIQUE,
		description     TEXT NOT NULL DEFAULT '',
		install_command TEXT NOT NULL,
		params          TEXT NOT NULL DEFAULT '[]',
		health_type     TEXT NOT NULL DEFAULT 'none',
		health_target   TEXT NOT NULL DEFAULT '',
		created_at      TEXT NOT NULL DEFAULT (datetime('now'))
	)`,
	`CREATE TABLE deployments (
		id          INTEGER PRIMARY KEY AUTOINCREMENT,
		app_id      INTEGER NOT NULL REFERENCES apps(id) ON DELETE CASCADE,
		host_id     INTEGER NOT NULL REFERENCES hosts(id) ON DELETE CASCADE,
		command     TEXT NOT NULL,
		params      TEXT NOT NULL DEFAULT '{}',
		status      TEXT NOT NULL,
		exit_code   INTEGER,
		error       TEXT NOT NULL DEFAULT '',
		log         TEXT NOT NULL DEFAULT '',
		started_at  TEXT NOT NULL,
		finished_at TEXT
	)`,
	`CREATE INDEX idx_deployments_app_host ON deployments(app_id, host_id, started_at)`,
	`CREATE TABLE installations (
		id                 INTEGER PRIMARY KEY AUTOINCREMENT,
		app_id             INTEGER NOT NULL REFERENCES apps(id) ON DELETE CASCADE,
		host_id            INTEGER NOT NULL REFERENCES hosts(id) ON DELETE CASCADE,
		params             TEXT NOT NULL DEFAULT '{}',
		last_deployment_id INTEGER REFERENCES deployments(id) ON DELETE SET NULL,
		health_status      TEXT NOT NULL DEFAULT 'unknown',
		health_detail      TEXT NOT NULL DEFAULT '',
		health_checked_at  TEXT,
		installed_at       TEXT NOT NULL DEFAULT (datetime('now')),
		updated_at         TEXT NOT NULL DEFAULT (datetime('now')),
		UNIQUE(app_id, host_id)
	)`,
	// The machine HostMan itself runs on, once identified, is marked so the UI
	// can label it and so self-updates can be handled differently.
	`ALTER TABLE hosts ADD COLUMN is_self INTEGER NOT NULL DEFAULT 0`,
	`ALTER TABLE hosts ADD COLUMN machine_id TEXT NOT NULL DEFAULT ''`,
	// An app that installs HostMan itself: deploying it to the home host
	// restarts the very process running the deployment.
	`ALTER TABLE apps ADD COLUMN self_update INTEGER NOT NULL DEFAULT 0`,
	// Where a detached deployment writes its output on the host. Non-empty
	// means the command outlives HostMan and can be picked back up.
	`ALTER TABLE deployments ADD COLUMN detached_log TEXT NOT NULL DEFAULT ''`,
	// How an app takes itself back off a host. Optional: an app that does not
	// say cannot be uninstalled, only forgotten.
	`ALTER TABLE apps ADD COLUMN uninstall_command TEXT NOT NULL DEFAULT ''`,
	// Which of an app's two commands a deployment ran. Everything recorded
	// before this column existed was an install.
	`ALTER TABLE deployments ADD COLUMN kind TEXT NOT NULL DEFAULT 'install'`,
	// Whether VirtualBox is on the host, read by the probe along with the
	// other facts. The host's page shows a screen for its machines only where
	// it is, so this has to be known before that screen is asked for.
	`ALTER TABLE hosts ADD COLUMN virtualbox INTEGER NOT NULL DEFAULT 0`,
	// Whether ollama is on the host, for the same reason: the host's page
	// offers a screen for its models only where there is something to show.
	`ALTER TABLE hosts ADD COLUMN ollama INTEGER NOT NULL DEFAULT 0`,
	// Port forwarding: HostMan listens on forward_port on its own machine and
	// relays to forward_target_port on the host the app is installed on. Zero
	// means the app is not forwarded.
	`ALTER TABLE apps ADD COLUMN forward_port INTEGER NOT NULL DEFAULT 0`,
	`ALTER TABLE apps ADD COLUMN forward_target_port INTEGER NOT NULL DEFAULT 0`,
	// Whether the host's kernel can suspend, which decides whether the Sleep
	// button on its page is one that can be pressed.
	`ALTER TABLE hosts ADD COLUMN can_sleep INTEGER NOT NULL DEFAULT 0`,
	// The hardware address of the host's wired network card, which is what a
	// wake-on-LAN packet names. It has to be learned while the host is up,
	// because the moment it is wanted is the moment the host cannot be asked.
	`ALTER TABLE hosts ADD COLUMN wake_mac TEXT NOT NULL DEFAULT ''`,
	// Why a host that HostMan itself sent down is not answering, and when it
	// was sent. The poller's failures would otherwise replace "put to sleep
	// from HostMan" with a dial error within one round; see MarkHostSentDown.
	`ALTER TABLE hosts ADD COLUMN down_notice TEXT NOT NULL DEFAULT ''`,
	`ALTER TABLE hosts ADD COLUMN down_noted_at TEXT`,
	// When a host sleeps and wakes by itself: times of day as minutes after
	// midnight on HostMan's own clock, and the weekdays as a bit set. One row
	// a host at most; no row means no schedule. The last_ columns are what
	// became of the most recent run, for the host's page to show.
	`CREATE TABLE power_schedules (
		host_id     INTEGER PRIMARY KEY REFERENCES hosts(id) ON DELETE CASCADE,
		sleep_at    INTEGER NOT NULL,
		wake_at     INTEGER NOT NULL,
		days        INTEGER NOT NULL,
		last_action TEXT NOT NULL DEFAULT '',
		last_at     TEXT,
		last_error  TEXT NOT NULL DEFAULT '',
		updated_at  TEXT NOT NULL DEFAULT (datetime('now'))
	)`,
	// The host's IP addresses and the interface holding each, as a JSON list:
	// a host added by name, or with several cards, has addresses its page
	// could not otherwise show.
	`ALTER TABLE hosts ADD COLUMN addresses TEXT NOT NULL DEFAULT '[]'`,

	// Syncing with another HostMan (see sync.go). A host or an app is the same
	// record on both instances when it has the same uid — ids are each
	// database's own — and vv is its version vector: how many changes each
	// instance has made to it. An installation is known by its app's and its
	// host's uids together, so it needs only the version.
	`ALTER TABLE hosts ADD COLUMN uid TEXT NOT NULL DEFAULT ''`,
	`ALTER TABLE hosts ADD COLUMN vv TEXT NOT NULL DEFAULT '{}'`,
	`ALTER TABLE apps ADD COLUMN uid TEXT NOT NULL DEFAULT ''`,
	`ALTER TABLE apps ADD COLUMN vv TEXT NOT NULL DEFAULT '{}'`,
	`ALTER TABLE installations ADD COLUMN vv TEXT NOT NULL DEFAULT '{}'`,
	// This database's own name in every version vector, and whether a sync is
	// being applied right now: the triggers below count changes made here, and
	// what a sync writes is somebody else's change, already counted.
	`CREATE TABLE sync_local (
		id       INTEGER PRIMARY KEY CHECK (id = 1),
		instance TEXT NOT NULL,
		applying INTEGER NOT NULL DEFAULT 0
	)`,
	`INSERT INTO sync_local (id, instance) VALUES (1, lower(hex(randomblob(8))))`,
	// What has been deleted, and the version it was deleted at, so the other
	// instance can tell a record that was removed from one it has not heard of.
	`CREATE TABLE sync_tombstones (
		kind       TEXT NOT NULL,
		key        TEXT NOT NULL,
		vv         TEXT NOT NULL,
		label      TEXT NOT NULL DEFAULT '',
		deleted_at TEXT NOT NULL DEFAULT (datetime('now')),
		PRIMARY KEY (kind, key)
	)`,
	// Records both instances changed while out of touch, as of the last sync:
	// the other side's copy (empty where it deleted the record) is kept here
	// until somebody says which to keep.
	`CREATE TABLE sync_conflicts (
		kind     TEXT NOT NULL,
		key      TEXT NOT NULL,
		label    TEXT NOT NULL DEFAULT '',
		theirs   TEXT NOT NULL DEFAULT '',
		their_vv TEXT NOT NULL,
		PRIMARY KEY (kind, key)
	)`,
	`UPDATE hosts SET uid = lower(hex(randomblob(16))), vv = json_object((SELECT instance FROM sync_local), 1)`,
	`UPDATE apps SET uid = lower(hex(randomblob(16))), vv = json_object((SELECT instance FROM sync_local), 1)`,
	`UPDATE installations SET vv = json_object((SELECT instance FROM sync_local), 1)`,
	// The triggers are what keeps the versions honest: every path that writes
	// a host, an app or an installation is counted without having to remember
	// to, including the ones not written yet.
	`CREATE TRIGGER hosts_sync_insert AFTER INSERT ON hosts WHEN NEW.uid = '' BEGIN
		UPDATE hosts SET uid = lower(hex(randomblob(16))), vv = json_object((SELECT instance FROM sync_local), 1) WHERE id = NEW.id;
	END`,
	`CREATE TRIGGER hosts_sync_update AFTER UPDATE OF name, address, port, username ON hosts
	WHEN (SELECT applying FROM sync_local) = 0 AND (OLD.name IS NOT NEW.name OR OLD.address IS NOT NEW.address OR OLD.port IS NOT NEW.port OR OLD.username IS NOT NEW.username) BEGIN
		UPDATE hosts SET vv = json_set(vv, '$."' || (SELECT instance FROM sync_local) || '"', COALESCE(json_extract(vv, '$."' || (SELECT instance FROM sync_local) || '"'), 0) + 1) WHERE id = NEW.id;
	END`,
	`CREATE TRIGGER hosts_sync_delete AFTER DELETE ON hosts WHEN (SELECT applying FROM sync_local) = 0 AND OLD.uid != '' BEGIN
		INSERT OR REPLACE INTO sync_tombstones (kind, key, vv, label)
		VALUES ('host', OLD.uid, json_set(OLD.vv, '$."' || (SELECT instance FROM sync_local) || '"', COALESCE(json_extract(OLD.vv, '$."' || (SELECT instance FROM sync_local) || '"'), 0) + 1), OLD.name);
	END`,
	`CREATE TRIGGER apps_sync_insert AFTER INSERT ON apps WHEN NEW.uid = '' BEGIN
		UPDATE apps SET uid = lower(hex(randomblob(16))), vv = json_object((SELECT instance FROM sync_local), 1) WHERE id = NEW.id;
	END`,
	`CREATE TRIGGER apps_sync_update AFTER UPDATE OF name, description, install_command, uninstall_command, params, health_type, health_target, forward_port, forward_target_port ON apps
	WHEN (SELECT applying FROM sync_local) = 0 AND (OLD.name IS NOT NEW.name OR OLD.description IS NOT NEW.description OR OLD.install_command IS NOT NEW.install_command OR OLD.uninstall_command IS NOT NEW.uninstall_command OR OLD.params IS NOT NEW.params OR OLD.health_type IS NOT NEW.health_type OR OLD.health_target IS NOT NEW.health_target OR OLD.forward_port IS NOT NEW.forward_port OR OLD.forward_target_port IS NOT NEW.forward_target_port) BEGIN
		UPDATE apps SET vv = json_set(vv, '$."' || (SELECT instance FROM sync_local) || '"', COALESCE(json_extract(vv, '$."' || (SELECT instance FROM sync_local) || '"'), 0) + 1) WHERE id = NEW.id;
	END`,
	`CREATE TRIGGER apps_sync_delete AFTER DELETE ON apps WHEN (SELECT applying FROM sync_local) = 0 AND OLD.uid != '' BEGIN
		INSERT OR REPLACE INTO sync_tombstones (kind, key, vv, label)
		VALUES ('app', OLD.uid, json_set(OLD.vv, '$."' || (SELECT instance FROM sync_local) || '"', COALESCE(json_extract(OLD.vv, '$."' || (SELECT instance FROM sync_local) || '"'), 0) + 1), OLD.name);
	END`,
	// An installation made again after it was removed carries on from the
	// version it was removed at, or the removal would look like the newer news.
	`CREATE TRIGGER installations_sync_insert AFTER INSERT ON installations WHEN NEW.vv = '{}' BEGIN
		UPDATE installations SET vv = json_set(COALESCE((SELECT vv FROM sync_tombstones WHERE kind = 'installation' AND key = (SELECT a.uid || '/' || h.uid FROM apps a, hosts h WHERE a.id = NEW.app_id AND h.id = NEW.host_id)), '{}'), '$."' || (SELECT instance FROM sync_local) || '"', COALESCE(json_extract(COALESCE((SELECT vv FROM sync_tombstones WHERE kind = 'installation' AND key = (SELECT a.uid || '/' || h.uid FROM apps a, hosts h WHERE a.id = NEW.app_id AND h.id = NEW.host_id)), '{}'), '$."' || (SELECT instance FROM sync_local) || '"'), 0) + 1) WHERE id = NEW.id;
		DELETE FROM sync_tombstones WHERE kind = 'installation' AND key = (SELECT a.uid || '/' || h.uid FROM apps a, hosts h WHERE a.id = NEW.app_id AND h.id = NEW.host_id);
	END`,
	`CREATE TRIGGER installations_sync_update AFTER UPDATE OF params ON installations
	WHEN (SELECT applying FROM sync_local) = 0 AND OLD.params IS NOT NEW.params BEGIN
		UPDATE installations SET vv = json_set(vv, '$."' || (SELECT instance FROM sync_local) || '"', COALESCE(json_extract(vv, '$."' || (SELECT instance FROM sync_local) || '"'), 0) + 1) WHERE id = NEW.id;
	END`,
	// One that goes because its host or its app went leaves nothing of its
	// own: the host's or the app's removal says it, and by the time this runs
	// there is no longer a uid to file it under.
	`CREATE TRIGGER installations_sync_delete AFTER DELETE ON installations WHEN (SELECT applying FROM sync_local) = 0 BEGIN
		INSERT OR REPLACE INTO sync_tombstones (kind, key, vv, label)
		SELECT 'installation', a.uid || '/' || h.uid, json_set(OLD.vv, '$."' || (SELECT instance FROM sync_local) || '"', COALESCE(json_extract(OLD.vv, '$."' || (SELECT instance FROM sync_local) || '"'), 0) + 1), a.name || ' on ' || h.name
		FROM apps a, hosts h WHERE a.id = OLD.app_id AND h.id = OLD.host_id;
	END`,
}

// DB wraps the SQLite handle.
type DB struct {
	sql *sql.DB
}

// Open opens (creating if needed) the database at path and applies migrations.
func Open(path string) (*DB, error) {
	if dir := filepath.Dir(path); dir != "" && dir != "." {
		if err := os.MkdirAll(dir, 0o700); err != nil {
			return nil, fmt.Errorf("create data dir: %w", err)
		}
	}
	dsn := path + "?_pragma=busy_timeout(5000)&_pragma=journal_mode(WAL)&_pragma=foreign_keys(1)"
	sqlDB, err := sql.Open("sqlite", dsn)
	if err != nil {
		return nil, fmt.Errorf("open sqlite: %w", err)
	}
	// SQLite writes serialize anyway; a small pool keeps lock contention simple.
	sqlDB.SetMaxOpenConns(4)

	db := &DB{sql: sqlDB}
	if err := db.migrate(context.Background()); err != nil {
		sqlDB.Close()
		return nil, err
	}
	return db, nil
}

func (d *DB) Close() error { return d.sql.Close() }

// SQL exposes the underlying handle for packages that need it directly.
func (d *DB) SQL() *sql.DB { return d.sql }

func (d *DB) migrate(ctx context.Context) error {
	if _, err := d.sql.ExecContext(ctx, `CREATE TABLE IF NOT EXISTS schema_migrations (version INTEGER PRIMARY KEY)`); err != nil {
		return fmt.Errorf("create schema_migrations: %w", err)
	}
	var applied int
	if err := d.sql.QueryRowContext(ctx, `SELECT COALESCE(MAX(version), 0) FROM schema_migrations`).Scan(&applied); err != nil {
		return fmt.Errorf("read schema version: %w", err)
	}
	for i := applied; i < len(migrations); i++ {
		tx, err := d.sql.BeginTx(ctx, nil)
		if err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, migrations[i]); err != nil {
			tx.Rollback()
			return fmt.Errorf("migration %d: %w", i+1, err)
		}
		if _, err := tx.ExecContext(ctx, `INSERT INTO schema_migrations (version) VALUES (?)`, i+1); err != nil {
			tx.Rollback()
			return fmt.Errorf("record migration %d: %w", i+1, err)
		}
		if err := tx.Commit(); err != nil {
			return fmt.Errorf("commit migration %d: %w", i+1, err)
		}
	}
	return nil
}

// GetSetting returns the value for key, or ok=false if unset.
func (d *DB) GetSetting(ctx context.Context, key string) (string, bool, error) {
	var v string
	err := d.sql.QueryRowContext(ctx, `SELECT value FROM settings WHERE key = ?`, key).Scan(&v)
	if err == sql.ErrNoRows {
		return "", false, nil
	}
	if err != nil {
		return "", false, err
	}
	return v, true, nil
}

// SetSetting upserts key to value.
func (d *DB) SetSetting(ctx context.Context, key, value string) error {
	_, err := d.sql.ExecContext(ctx, `
		INSERT INTO settings (key, value, updated_at) VALUES (?, ?, datetime('now'))
		ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at`,
		key, value)
	return err
}
