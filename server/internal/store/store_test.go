package store

import (
	"context"
	"errors"
	"fmt"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"
)

func testDB(t *testing.T) *DB {
	t.Helper()
	db, err := Open(filepath.Join(t.TempDir(), "nested", "hostman.db"))
	if err != nil {
		t.Fatalf("Open: %v", err)
	}
	t.Cleanup(func() { db.Close() })
	return db
}

func TestMigrationsAreIdempotent(t *testing.T) {
	path := filepath.Join(t.TempDir(), "hostman.db")
	db, err := Open(path)
	if err != nil {
		t.Fatalf("first Open: %v", err)
	}
	if err := db.SetSetting(context.Background(), "k", "v"); err != nil {
		t.Fatalf("SetSetting: %v", err)
	}
	db.Close()

	db2, err := Open(path)
	if err != nil {
		t.Fatalf("reopen: %v", err)
	}
	defer db2.Close()
	v, ok, err := db2.GetSetting(context.Background(), "k")
	if err != nil || !ok || v != "v" {
		t.Fatalf("GetSetting after reopen = %q, %v, %v", v, ok, err)
	}
}

func TestSettingsUpsert(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()

	if _, ok, err := db.GetSetting(ctx, "missing"); err != nil || ok {
		t.Fatalf("GetSetting(missing) = ok %v, err %v; want false, nil", ok, err)
	}
	if err := db.SetSetting(ctx, "pin", "1234"); err != nil {
		t.Fatal(err)
	}
	if err := db.SetSetting(ctx, "pin", "5678"); err != nil {
		t.Fatal(err)
	}
	v, ok, err := db.GetSetting(ctx, "pin")
	if err != nil || !ok || v != "5678" {
		t.Fatalf("GetSetting = %q, %v, %v; want 5678", v, ok, err)
	}
}

func TestHostCRUD(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()

	h, err := db.CreateHost(ctx, &Host{Name: "pi", Address: "nakedpi.local", Port: 22, Username: "chinmay"})
	if err != nil {
		t.Fatalf("CreateHost: %v", err)
	}
	if h.ID == 0 || h.Status != StatusUnknown {
		t.Fatalf("created host = %+v", h)
	}
	if h.CreatedAt.IsZero() {
		t.Error("createdAt not parsed")
	}

	if _, err := db.CreateHost(ctx, &Host{Name: "pi", Address: "other", Port: 22, Username: "x"}); err == nil {
		t.Error("expected a unique-name violation")
	}

	h.Address = "192.168.2.123"
	if err := db.UpdateHost(ctx, h); err != nil {
		t.Fatalf("UpdateHost: %v", err)
	}
	got, err := db.GetHost(ctx, h.ID)
	if err != nil || got.Address != "192.168.2.123" {
		t.Fatalf("GetHost = %+v, %v", got, err)
	}

	if _, err := db.GetHost(ctx, 9999); !errors.Is(err, ErrNotFound) {
		t.Errorf("GetHost(missing) = %v, want ErrNotFound", err)
	}
	if err := db.DeleteHost(ctx, 9999); !errors.Is(err, ErrNotFound) {
		t.Errorf("DeleteHost(missing) = %v, want ErrNotFound", err)
	}
	if err := db.DeleteHost(ctx, h.ID); err != nil {
		t.Fatalf("DeleteHost: %v", err)
	}
	if list, err := db.ListHosts(ctx); err != nil || len(list) != 0 {
		t.Fatalf("ListHosts after delete = %v, %v", list, err)
	}
}

func TestHostStatusTransitions(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	h, err := db.CreateHost(ctx, &Host{Name: "pi", Address: "a", Port: 22, Username: "u"})
	if err != nil {
		t.Fatal(err)
	}

	facts := HostFacts{Hostname: "nakedpi", OS: "Debian 12", Kernel: "6.6", Arch: "aarch64", SudoOK: true, VirtualBox: true, Ollama: true, CanSleep: true, WakeMAC: "a8:a1:59:0c:1f:2e"}
	facts.Addresses = []HostAddress{{Interface: "eth0", Address: "192.168.1.5"}, {Interface: "wlan0", Address: "192.168.1.9"}}
	if h.Addresses == nil || len(h.Addresses) != 0 {
		t.Errorf("addresses = %#v on a host never probed, want an empty list", h.Addresses)
	}
	if err := db.MarkHostOnline(ctx, h.ID, facts); err != nil {
		t.Fatal(err)
	}
	got, _ := db.GetHost(ctx, h.ID)
	if !reflect.DeepEqual(got.Addresses, facts.Addresses) {
		t.Errorf("addresses = %v, want %v in the probe's order", got.Addresses, facts.Addresses)
	}
	if got.Status != StatusOnline || !got.SudoOK || got.Hostname != "nakedpi" {
		t.Fatalf("after MarkHostOnline: %+v", got)
	}
	if !got.VirtualBox {
		t.Errorf("virtualbox = false after a probe that found it: %+v", got)
	}
	if !got.Ollama {
		t.Errorf("ollama = false after a probe that found it: %+v", got)
	}
	if !got.CanSleep {
		t.Errorf("canSleep = false after a probe that found a suspend state: %+v", got)
	}
	if got.LastSeenAt == nil {
		t.Fatal("lastSeenAt not set")
	}

	if err := db.MarkHostFailed(ctx, h.ID, StatusOffline, "connection refused"); err != nil {
		t.Fatal(err)
	}
	got, _ = db.GetHost(ctx, h.ID)
	if got.Status != StatusOffline || got.LastError != "connection refused" {
		t.Fatalf("after MarkHostFailed: %+v", got)
	}
	// Facts from the last successful connect stay visible while offline.
	// The wake address most of all: offline is when it is needed.
	if got.WakeMAC != "a8:a1:59:0c:1f:2e" {
		t.Errorf("wakeMac = %q once offline, want it kept", got.WakeMAC)
	}
	if got.Hostname != "nakedpi" || !got.VirtualBox {
		t.Errorf("facts cleared on failure: %+v", got)
	}

	// A probe that no longer finds VirtualBox takes the screen away again:
	// the fact follows the host, not the first time it was seen.
	facts.VirtualBox = false
	facts.Ollama = false
	facts.CanSleep = false
	facts.Addresses = nil
	if err := db.MarkHostOnline(ctx, h.ID, facts); err != nil {
		t.Fatal(err)
	}
	got, _ = db.GetHost(ctx, h.ID)
	if got.Addresses == nil || len(got.Addresses) != 0 {
		t.Errorf("addresses = %#v after a probe that found none, want an empty list", got.Addresses)
	}
	if got.VirtualBox {
		t.Errorf("virtualbox still true after a probe without it: %+v", got)
	}
	if got.Ollama {
		t.Errorf("ollama still true after a probe without it: %+v", got)
	}
	if got.CanSleep {
		t.Errorf("canSleep still true after a probe without it: %+v", got)
	}
}

func TestSummarySince(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	h, err := db.CreateHost(ctx, &Host{Name: "pi", Address: "a", Port: 22, Username: "u"})
	if err != nil {
		t.Fatal(err)
	}

	now := time.Now().UTC()
	// Two samples inside the day and one older than it, which must not count.
	samples := []*Sample{
		{HostID: h.ID, TakenAt: now.Add(-2 * time.Hour), CPUPct: 10, MemUsed: 2000, MemTotal: 8000},
		{HostID: h.ID, TakenAt: now, CPUPct: 30, MemUsed: 6000, MemTotal: 8000},
		{HostID: h.ID, TakenAt: now.Add(-48 * time.Hour), CPUPct: 99, MemUsed: 7999, MemTotal: 8000},
	}
	for _, s := range samples {
		if err := db.InsertSample(ctx, s); err != nil {
			t.Fatal(err)
		}
	}

	got, err := db.SummarySince(ctx, h.ID, now.Add(-24*time.Hour))
	if err != nil {
		t.Fatal(err)
	}
	if got.Samples != 2 {
		t.Fatalf("samples = %d, want 2 — the 48h-old one is outside the window", got.Samples)
	}
	if got.CPUPct != (Stat{Min: 10, Max: 30, Avg: 20}) {
		t.Errorf("cpu = %+v, want 10/30/20", got.CPUPct)
	}
	if got.MemPct != (Stat{Min: 25, Max: 75, Avg: 50}) {
		t.Errorf("mem pct = %+v, want 25/75/50", got.MemPct)
	}
	if got.MemUsed != (Stat{Min: 2000, Max: 6000, Avg: 4000}) {
		t.Errorf("mem used = %+v, want 2000/6000/4000", got.MemUsed)
	}
	if got.MemTotal != 8000 {
		t.Errorf("mem total = %d, want 8000", got.MemTotal)
	}

	// A host with no history in the window summarizes to zeroes, not an error:
	// every aggregate but the count comes back NULL.
	empty, err := db.SummarySince(ctx, h.ID, now.Add(time.Hour))
	if err != nil {
		t.Fatalf("SummarySince over an empty window: %v", err)
	}
	if empty.Samples != 0 || empty.CPUPct != (Stat{}) || empty.MemUsed != (Stat{}) {
		t.Errorf("empty window = %+v, want zeroes", empty)
	}
}

func TestSamplesRoundTripAndPrune(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	h, err := db.CreateHost(ctx, &Host{Name: "pi", Address: "a", Port: 22, Username: "u"})
	if err != nil {
		t.Fatal(err)
	}

	temp := 48.5
	now := time.Now().UTC()
	old := &Sample{HostID: h.ID, TakenAt: now.Add(-48 * time.Hour), CPUPct: 10, MemTotal: 100, MemUsed: 50}
	recent := &Sample{
		HostID: h.ID, TakenAt: now, CPUPct: 25.5, MemUsed: 2048, MemTotal: 8192,
		Load1: 0.5, UptimeS: 3600, TempC: &temp,
		Disks: []Disk{{Mount: "/", Device: "/dev/sda1", TotalBytes: 100, UsedBytes: 40}},
	}
	for _, s := range []*Sample{old, recent} {
		if err := db.InsertSample(ctx, s); err != nil {
			t.Fatalf("InsertSample: %v", err)
		}
	}

	latest, err := db.LatestSamples(ctx)
	if err != nil {
		t.Fatal(err)
	}
	got := latest[h.ID]
	if got == nil || got.CPUPct != 25.5 {
		t.Fatalf("LatestSamples = %+v, want the recent one", got)
	}
	if got.TempC == nil || *got.TempC != 48.5 {
		t.Errorf("tempC round trip = %v", got.TempC)
	}
	if len(got.Disks) != 1 || got.Disks[0].Mount != "/" {
		t.Errorf("disks round trip = %+v", got.Disks)
	}

	within, err := db.SamplesSince(ctx, h.ID, now.Add(-time.Hour))
	if err != nil {
		t.Fatal(err)
	}
	if len(within) != 1 {
		t.Fatalf("SamplesSince(1h) returned %d samples, want 1", len(within))
	}

	n, err := db.PruneSamples(ctx, now.Add(-24*time.Hour))
	if err != nil {
		t.Fatal(err)
	}
	if n != 1 {
		t.Errorf("PruneSamples removed %d, want 1", n)
	}

	// Deleting a host must take its telemetry with it.
	if err := db.DeleteHost(ctx, h.ID); err != nil {
		t.Fatal(err)
	}
	left, err := db.SamplesSince(ctx, h.ID, now.Add(-72*time.Hour))
	if err != nil {
		t.Fatal(err)
	}
	if len(left) != 0 {
		t.Errorf("samples survived host deletion: %d rows", len(left))
	}
}

// An app's uninstall command survives the round trip, and the deployment kind
// defaults to an install — which is what every row written before the column
// existed is.
func TestAppUninstallCommandAndDeploymentKind(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()

	app, err := db.CreateApp(ctx, &App{
		Name:             "photos",
		InstallCommand:   "install --port {{port}}",
		UninstallCommand: "uninstall --port {{port}}",
	})
	if err != nil {
		t.Fatalf("CreateApp: %v", err)
	}
	if app.UninstallCommand != "uninstall --port {{port}}" {
		t.Errorf("uninstall command = %q", app.UninstallCommand)
	}

	app.UninstallCommand = "purge"
	if err := db.UpdateApp(ctx, app); err != nil {
		t.Fatalf("UpdateApp: %v", err)
	}
	reread, err := db.GetApp(ctx, app.ID)
	if err != nil {
		t.Fatalf("GetApp: %v", err)
	}
	if reread.UninstallCommand != "purge" {
		t.Errorf("uninstall command after update = %q, want %q", reread.UninstallCommand, "purge")
	}

	host, err := db.CreateHost(ctx, &Host{Name: "pi", Address: "pi.local", Port: 22, Username: "pi"})
	if err != nil {
		t.Fatalf("CreateHost: %v", err)
	}
	install, err := db.CreateDeployment(ctx, &Deployment{AppID: app.ID, HostID: host.ID, Command: "install"})
	if err != nil {
		t.Fatalf("CreateDeployment: %v", err)
	}
	if install.Kind != KindInstall {
		t.Errorf("kind = %q, want %q for a deployment that did not say", install.Kind, KindInstall)
	}
	removal, err := db.CreateDeployment(ctx, &Deployment{
		AppID: app.ID, HostID: host.ID, Command: "purge", Kind: KindUninstall,
	})
	if err != nil {
		t.Fatalf("CreateDeployment: %v", err)
	}
	if removal.Kind != KindUninstall {
		t.Errorf("kind = %q, want %q", removal.Kind, KindUninstall)
	}
	// Listings carry it too: history has to say which of the two a row was.
	list, err := db.ListDeployments(ctx, DeploymentFilter{AppID: app.ID})
	if err != nil {
		t.Fatalf("ListDeployments: %v", err)
	}
	if len(list) != 2 || list[0].Kind != KindUninstall {
		t.Fatalf("listed deployments = %+v", list)
	}
}

// ForgetInstallation works from the app/host pair a finished uninstall has, and
// says nothing when there is no longer a record to remove.
func TestForgetInstallationByPair(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()

	app, err := db.CreateApp(ctx, &App{Name: "photos", InstallCommand: "install"})
	if err != nil {
		t.Fatal(err)
	}
	host, err := db.CreateHost(ctx, &Host{Name: "pi", Address: "pi.local", Port: 22, Username: "pi"})
	if err != nil {
		t.Fatal(err)
	}
	dep, err := db.CreateDeployment(ctx, &Deployment{AppID: app.ID, HostID: host.ID, Command: "install"})
	if err != nil {
		t.Fatal(err)
	}
	if err := db.UpsertInstallation(ctx, app.ID, host.ID, nil, dep.ID); err != nil {
		t.Fatal(err)
	}
	if err := db.ForgetInstallation(ctx, app.ID, host.ID); err != nil {
		t.Fatalf("ForgetInstallation: %v", err)
	}
	if _, err := db.FindInstallation(ctx, app.ID, host.ID); !errors.Is(err, ErrNotFound) {
		t.Errorf("installation still there: %v", err)
	}
	// Somebody forgetting it by hand while the uninstall ran wanted the same
	// end state, so a second call is not an error.
	if err := db.ForgetInstallation(ctx, app.ID, host.ID); err != nil {
		t.Errorf("second ForgetInstallation: %v", err)
	}
	// The deployment record is the log of what ran; it stays.
	if _, err := db.GetDeployment(ctx, dep.ID); err != nil {
		t.Errorf("deployment gone after forgetting the installation: %v", err)
	}
}

func TestAppForwardPortsRoundTrip(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()

	app, err := db.CreateApp(ctx, &App{
		Name: "photoframe", InstallCommand: "install",
		ForwardPort: 18080, ForwardTargetPort: 80,
	})
	if err != nil {
		t.Fatalf("CreateApp: %v", err)
	}
	if app.ForwardPort != 18080 || app.ForwardTargetPort != 80 {
		t.Fatalf("created forward = %d -> %d, want 18080 -> 80", app.ForwardPort, app.ForwardTargetPort)
	}

	app.ForwardPort, app.ForwardTargetPort = 0, 0
	if err := db.UpdateApp(ctx, app); err != nil {
		t.Fatalf("UpdateApp: %v", err)
	}
	reread, err := db.GetApp(ctx, app.ID)
	if err != nil {
		t.Fatalf("GetApp: %v", err)
	}
	if reread.ForwardPort != 0 || reread.ForwardTargetPort != 0 {
		t.Errorf("forward after clearing = %d -> %d, want off", reread.ForwardPort, reread.ForwardTargetPort)
	}
}

// Migrations are counted, not named, so the order they have ever shipped in is
// part of the contract. Twice a migration was added above the port-forwarding
// pair instead of after it, and an install that had already run that pair was
// handed forward_port again and would not start.
//
// Each case is an order that was really released. A database built by it has
// to open under the present list, and end up with every column there is.
func TestUpgradesFromEveryShippedOrder(t *testing.T) {
	join := func(parts ...[]string) []string {
		var all []string
		for _, part := range parts {
			all = append(all, part...)
		}
		return all
	}
	index := func(fragment string) int {
		t.Helper()
		for i, m := range migrations {
			if strings.Contains(m, fragment) {
				return i
			}
		}
		t.Fatalf("no migration mentions %q", fragment)
		return -1
	}
	ollama := index("ADD COLUMN ollama")
	base := migrations[:ollama+1]
	forward := []string{migrations[index("ADD COLUMN forward_port")], migrations[index("ADD COLUMN forward_target_port")]}
	canSleep := migrations[index("ADD COLUMN can_sleep")]
	wakeMAC := migrations[index("ADD COLUMN wake_mac")]
	addresses := index("ADD COLUMN addresses")
	// Addresses was the last migration there was when these orders shipped;
	// what has been added since came after all of them.
	withoutAddresses := join(migrations[:addresses])

	shipped := map[string][]string{
		"port forwarding, before sleep":         join(base, forward),
		"sleep slipped in above the forwarding": join(base, []string{canSleep}, forward),
		"wake slipped in above it too":          join(base, []string{canSleep, wakeMAC}, forward),
		"the power schedule, before addresses":  withoutAddresses,
		"addresses slipped in above the down notice": join(
			withoutAddresses[:index("ADD COLUMN down_notice")],
			[]string{migrations[addresses]},
			withoutAddresses[index("ADD COLUMN down_notice"):],
		),
	}

	current := migrations
	t.Cleanup(func() { migrations = current })

	for name, old := range shipped {
		t.Run(name, func(t *testing.T) {
			path := filepath.Join(t.TempDir(), "hostman.db")

			migrations = old
			db, err := Open(path)
			if err != nil {
				t.Fatalf("the old order would not build a database: %v", err)
			}
			db.Close()

			migrations = current
			db, err = Open(path)
			if err != nil {
				t.Fatalf("an install from then cannot be upgraded: %v", err)
			}
			defer db.Close()

			for table, columns := range map[string][]string{
				"hosts":           {"ollama", "can_sleep", "wake_mac", "down_notice", "down_noted_at", "addresses"},
				"apps":            {"forward_port", "forward_target_port"},
				"power_schedules": {"host_id"},
			} {
				for _, column := range columns {
					var n int
					query := `SELECT COUNT(*) FROM pragma_table_info('` + table + `') WHERE name = ?`
					if err := db.sql.QueryRow(query, column).Scan(&n); err != nil {
						t.Fatal(err)
					}
					if n != 1 {
						t.Errorf("%s.%s is missing after the upgrade", table, column)
					}
				}
			}
		})
	}
}

// sentDownHost is a host that was online and has just accepted a power action.
func sentDownHost(t *testing.T, db *DB, notice string) int64 {
	t.Helper()
	ctx := context.Background()
	h, err := db.CreateHost(ctx, &Host{Name: "tower", Address: "a", Port: 22, Username: "u"})
	if err != nil {
		t.Fatal(err)
	}
	if err := db.MarkHostOnline(ctx, h.ID, HostFacts{Hostname: "tower"}); err != nil {
		t.Fatal(err)
	}
	if err := db.MarkHostSentDown(ctx, h.ID, notice); err != nil {
		t.Fatal(err)
	}
	return h.ID
}

func hostState(t *testing.T, db *DB, id int64) (status, lastError string) {
	t.Helper()
	h, err := db.GetHost(context.Background(), id)
	if err != nil {
		t.Fatal(err)
	}
	return h.Status, h.LastError
}

// The reason this exists: a host put to sleep from HostMan goes on saying so
// through every failed poll, instead of a dial error taking its place within
// one round.
func TestASentDownNoticeSurvivesThePollsThatFail(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	id := sentDownHost(t, db, "put to sleep from HostMan")

	if status, lastError := hostState(t, db, id); status != StatusOffline || lastError != "put to sleep from HostMan" {
		t.Fatalf("after MarkHostSentDown: %s %q, want offline with the notice", status, lastError)
	}
	for i := 0; i < 3; i++ {
		if err := db.MarkHostFailed(ctx, id, StatusOffline, "dial tcp: i/o timeout"); err != nil {
			t.Fatal(err)
		}
	}
	if status, lastError := hostState(t, db, id); status != StatusOffline || lastError != "put to sleep from HostMan" {
		t.Errorf("after failed polls: %s %q, want the notice kept", status, lastError)
	}
}

// Once the host has been seen down and then answers, the episode is over: the
// next time it fails, the failure speaks for itself.
func TestASentDownNoticeEndsWhenTheHostComesBack(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	id := sentDownHost(t, db, "rebooting")

	if err := db.MarkHostFailed(ctx, id, StatusOffline, "dial tcp: connection refused"); err != nil {
		t.Fatal(err)
	}
	// Back well inside the grace period, as a quick reboot is.
	if err := db.MarkHostOnline(ctx, id, HostFacts{Hostname: "tower"}); err != nil {
		t.Fatal(err)
	}
	if status, lastError := hostState(t, db, id); status != StatusOnline || lastError != "" {
		t.Fatalf("back online: %s %q, want online with no error", status, lastError)
	}
	if err := db.MarkHostFailed(ctx, id, StatusOffline, "dial tcp: no route to host"); err != nil {
		t.Fatal(err)
	}
	if _, lastError := hostState(t, db, id); lastError != "dial tcp: no route to host" {
		t.Errorf("a later failure reads %q, want its own reason and not the old notice", lastError)
	}
}

// A host goes a few seconds after it accepts, so a poll can still reach it in
// between. That success must not cost the explanation for what follows.
func TestASentDownNoticeSurvivesAPollThatCatchesTheHostStillUp(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	id := sentDownHost(t, db, "shut down from HostMan")

	if err := db.MarkHostOnline(ctx, id, HostFacts{Hostname: "tower"}); err != nil {
		t.Fatal(err)
	}
	if status, lastError := hostState(t, db, id); status != StatusOnline || lastError != "" {
		t.Fatalf("caught still up: %s %q, want online with no error", status, lastError)
	}
	if err := db.MarkHostFailed(ctx, id, StatusOffline, "dial tcp: i/o timeout"); err != nil {
		t.Fatal(err)
	}
	if status, lastError := hostState(t, db, id); status != StatusOffline || lastError != "shut down from HostMan" {
		t.Errorf("once it went: %s %q, want the notice back", status, lastError)
	}
}

// A host that accepted and then never went — a suspend that failed, say — does
// not carry the notice forever, to be shown for an unrelated outage next week.
func TestASentDownNoticeGoesStaleOnAHostThatNeverWent(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	id := sentDownHost(t, db, "put to sleep from HostMan")

	// Age the notice past the grace period.
	past := fmt.Sprintf("-%d seconds", int(DownNoticeGrace.Seconds())+1)
	if _, err := db.sql.Exec(`UPDATE hosts SET down_noted_at = datetime('now', ?) WHERE id = ?`, past, id); err != nil {
		t.Fatal(err)
	}
	if err := db.MarkHostOnline(ctx, id, HostFacts{Hostname: "tower"}); err != nil {
		t.Fatal(err)
	}
	if err := db.MarkHostFailed(ctx, id, StatusOffline, "dial tcp: i/o timeout"); err != nil {
		t.Fatal(err)
	}
	if _, lastError := hostState(t, db, id); lastError != "dial tcp: i/o timeout" {
		t.Errorf("a failure long after reads %q, want its own reason", lastError)
	}
}

// A host that answers with a different key is not asleep. That is reported as
// what it is, whatever HostMan last did to the machine.
func TestASentDownNoticeDoesNotHideAChangedHostKey(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	id := sentDownHost(t, db, "rebooting")

	if err := db.MarkHostFailed(ctx, id, StatusError, "host key changed"); err != nil {
		t.Fatal(err)
	}
	if status, lastError := hostState(t, db, id); status != StatusError || lastError != "host key changed" {
		t.Errorf("after a key change: %s %q, want the error and its reason", status, lastError)
	}
}

// Without a notice nothing changes: a failure records its reason.
func TestMarkHostFailedWithoutANoticeRecordsTheReason(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	h, err := db.CreateHost(ctx, &Host{Name: "pi", Address: "a", Port: 22, Username: "u"})
	if err != nil {
		t.Fatal(err)
	}
	for _, reason := range []string{"connection refused", "i/o timeout"} {
		if err := db.MarkHostFailed(ctx, h.ID, StatusOffline, reason); err != nil {
			t.Fatal(err)
		}
		if _, lastError := hostState(t, db, h.ID); lastError != reason {
			t.Errorf("lastError = %q, want %q", lastError, reason)
		}
	}
}

func TestPowerScheduleSetChangeAndUnset(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	h, err := db.CreateHost(ctx, &Host{Name: "tower", Address: "a", Port: 22, Username: "u"})
	if err != nil {
		t.Fatal(err)
	}

	if _, err := db.GetPowerSchedule(ctx, h.ID); !errors.Is(err, ErrNotFound) {
		t.Fatalf("a host with no schedule: err = %v, want ErrNotFound", err)
	}
	if err := db.DeletePowerSchedule(ctx, h.ID); !errors.Is(err, ErrNotFound) {
		t.Fatalf("unsetting nothing: err = %v, want ErrNotFound", err)
	}

	if err := db.SetPowerSchedule(ctx, &PowerSchedule{HostID: h.ID, SleepAt: 23 * 60, WakeAt: 7 * 60, Days: 0b0111110}); err != nil {
		t.Fatal(err)
	}
	got, err := db.GetPowerSchedule(ctx, h.ID)
	if err != nil {
		t.Fatal(err)
	}
	if got.SleepAt != 23*60 || got.WakeAt != 7*60 || got.Days != 0b0111110 || got.LastAction != "" || got.LastAt != nil {
		t.Fatalf("after set: %+v", got)
	}

	ran := time.Date(2026, 11, 23, 23, 0, 0, 0, time.UTC)
	if err := db.RecordPowerScheduleRun(ctx, h.ID, "sleep", ran, "needs sudo"); err != nil {
		t.Fatal(err)
	}
	got, _ = db.GetPowerSchedule(ctx, h.ID)
	if got.LastAction != "sleep" || got.LastError != "needs sudo" || got.LastAt == nil || !got.LastAt.Equal(ran) {
		t.Fatalf("after a run: %+v", got)
	}

	// Changing it replaces the one row, and what the old one did goes with it.
	if err := db.SetPowerSchedule(ctx, &PowerSchedule{HostID: h.ID, SleepAt: 60, WakeAt: 6 * 60, Days: 1}); err != nil {
		t.Fatal(err)
	}
	got, _ = db.GetPowerSchedule(ctx, h.ID)
	if got.SleepAt != 60 || got.WakeAt != 6*60 || got.Days != 1 || got.LastAction != "" || got.LastAt != nil || got.LastError != "" {
		t.Fatalf("after change: %+v", got)
	}
	if list, err := db.ListPowerSchedules(ctx); err != nil || len(list) != 1 {
		t.Fatalf("ListPowerSchedules = %v, %v, want the one schedule", list, err)
	}

	if err := db.DeletePowerSchedule(ctx, h.ID); err != nil {
		t.Fatal(err)
	}
	if _, err := db.GetPowerSchedule(ctx, h.ID); !errors.Is(err, ErrNotFound) {
		t.Fatalf("after unset: err = %v, want ErrNotFound", err)
	}
	// A run that finishes after the schedule was removed is not an error.
	if err := db.RecordPowerScheduleRun(ctx, h.ID, "wake", ran, ""); err != nil {
		t.Errorf("recording a run for a removed schedule: %v", err)
	}
}

// A schedule goes with its host, and a host that does not exist cannot have one.
func TestPowerScheduleBelongsToItsHost(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	h, err := db.CreateHost(ctx, &Host{Name: "tower", Address: "a", Port: 22, Username: "u"})
	if err != nil {
		t.Fatal(err)
	}
	if err := db.SetPowerSchedule(ctx, &PowerSchedule{HostID: h.ID + 100, SleepAt: 1, WakeAt: 2, Days: 1}); err == nil {
		t.Error("a schedule was stored for a host that does not exist")
	}
	if err := db.SetPowerSchedule(ctx, &PowerSchedule{HostID: h.ID, SleepAt: 1, WakeAt: 2, Days: 1}); err != nil {
		t.Fatal(err)
	}
	if err := db.DeleteHost(ctx, h.ID); err != nil {
		t.Fatal(err)
	}
	if list, _ := db.ListPowerSchedules(ctx); len(list) != 0 {
		t.Errorf("the schedule outlived its host: %+v", list)
	}
}

// The order below is the order installs have run: a database remembers only
// how many migrations it has applied. Twice a new one was put where it read
// best instead of last, and installs that upgraded were handed an old
// migration a second time and would not start.
//
// So a new migration needs a new line here, and the only place this test
// accepts it is the end. Never reorder, insert or remove a line.
func TestMigrationsAreOnlyAppended(t *testing.T) {
	shipped := []string{
		"CREATE TABLE settings",
		"CREATE TABLE hosts",
		"CREATE TABLE metric_samples",
		"CREATE INDEX idx_metric_samples_host_time",
		"CREATE TABLE apps",
		"CREATE TABLE deployments",
		"CREATE INDEX idx_deployments_app_host",
		"CREATE TABLE installations",
		"ALTER TABLE hosts ADD COLUMN is_self",
		"ALTER TABLE hosts ADD COLUMN machine_id",
		"ALTER TABLE apps ADD COLUMN self_update",
		"ALTER TABLE deployments ADD COLUMN detached_log",
		"ALTER TABLE apps ADD COLUMN uninstall_command",
		"ALTER TABLE deployments ADD COLUMN kind",
		"ALTER TABLE hosts ADD COLUMN virtualbox",
		"ALTER TABLE hosts ADD COLUMN ollama",
		"ALTER TABLE apps ADD COLUMN forward_port",
		"ALTER TABLE apps ADD COLUMN forward_target_port",
		"ALTER TABLE hosts ADD COLUMN can_sleep",
		"ALTER TABLE hosts ADD COLUMN wake_mac",
		"ALTER TABLE hosts ADD COLUMN down_notice",
		"ALTER TABLE hosts ADD COLUMN down_noted_at",
		"CREATE TABLE power_schedules",
		"ALTER TABLE hosts ADD COLUMN addresses",
		"ALTER TABLE hosts ADD COLUMN uid",
		"ALTER TABLE hosts ADD COLUMN vv",
		"ALTER TABLE apps ADD COLUMN uid",
		"ALTER TABLE apps ADD COLUMN vv",
		"ALTER TABLE installations ADD COLUMN vv",
		"CREATE TABLE sync_local",
		"INSERT INTO sync_local",
		"CREATE TABLE sync_tombstones",
		"CREATE TABLE sync_conflicts",
		"UPDATE hosts SET",
		"UPDATE apps SET",
		"UPDATE installations SET",
		"CREATE TRIGGER hosts_sync_insert",
		"CREATE TRIGGER hosts_sync_update",
		"CREATE TRIGGER hosts_sync_delete",
		"CREATE TRIGGER apps_sync_insert",
		"CREATE TRIGGER apps_sync_update",
		"CREATE TRIGGER apps_sync_delete",
		"CREATE TRIGGER installations_sync_insert",
		"CREATE TRIGGER installations_sync_update",
		"CREATE TRIGGER installations_sync_delete",
	}
	for i, want := range shipped {
		if i >= len(migrations) {
			t.Fatalf("migration %d (%s) has shipped and is gone", i+1, want)
		}
		if !strings.HasPrefix(migrations[i], want+" ") {
			t.Fatalf("migration %d is %q, but installs ran %q there: add new migrations at the end",
				i+1, firstLine(migrations[i]), want)
		}
	}
	if len(migrations) > len(shipped) {
		t.Fatalf("migration %d (%q) is new: add it to the end of this list",
			len(shipped)+1, firstLine(migrations[len(shipped)]))
	}
}

func firstLine(s string) string {
	line, _, _ := strings.Cut(s, "\n")
	return line
}
