package store

import (
	"context"
	"errors"
	"testing"
)

// exchange is one sync between two instances, the way package peersync runs
// it: a hands b its state, b folds it in and hands back its own, a folds that
// in.
func exchange(t *testing.T, a, b *DB) (atA, atB *SyncResult) {
	t.Helper()
	ctx := context.Background()
	fromA, err := a.ExportSync(ctx)
	if err != nil {
		t.Fatal(err)
	}
	atB, err = b.ApplySync(ctx, fromA)
	if err != nil {
		t.Fatalf("apply at b: %v", err)
	}
	fromB, err := b.ExportSync(ctx)
	if err != nil {
		t.Fatal(err)
	}
	atA, err = a.ApplySync(ctx, fromB)
	if err != nil {
		t.Fatalf("apply at a: %v", err)
	}
	return atA, atB
}

func addHost(t *testing.T, db *DB, name, address string) *Host {
	t.Helper()
	h, err := db.CreateHost(context.Background(), &Host{Name: name, Address: address, Port: 22, Username: "pi"})
	if err != nil {
		t.Fatal(err)
	}
	return h
}

func addApp(t *testing.T, db *DB, name, command string) *App {
	t.Helper()
	a, err := db.CreateApp(context.Background(), &App{Name: name, InstallCommand: command, HealthType: HealthNone})
	if err != nil {
		t.Fatal(err)
	}
	return a
}

func hostNamed(t *testing.T, db *DB, name string) *Host {
	t.Helper()
	hosts, err := db.ListHosts(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	for _, h := range hosts {
		if h.Name == name {
			return h
		}
	}
	return nil
}

func appNamed(t *testing.T, db *DB, name string) *App {
	t.Helper()
	apps, err := db.ListApps(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	for _, a := range apps {
		if a.Name == name {
			return a
		}
	}
	return nil
}

func conflicts(t *testing.T, db *DB) []*SyncConflict {
	t.Helper()
	c, err := db.ListSyncConflicts(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	return c
}

// sameShared fails unless both instances would hand over the same records.
func sameShared(t *testing.T, a, b *DB) {
	t.Helper()
	ctx := context.Background()
	sa, err := a.ExportSync(ctx)
	if err != nil {
		t.Fatal(err)
	}
	sb, err := b.ExportSync(ctx)
	if err != nil {
		t.Fatal(err)
	}
	sa.Instance, sb.Instance = "", ""
	for i := range sa.Hosts {
		sa.Hosts[i].id, sa.Hosts[i].home, sa.Hosts[i].HostKey = 0, false, ""
	}
	for i := range sb.Hosts {
		sb.Hosts[i].id, sb.Hosts[i].home, sb.Hosts[i].HostKey = 0, false, ""
	}
	for i := range sa.Apps {
		sa.Apps[i].id = 0
	}
	for i := range sb.Apps {
		sb.Apps[i].id = 0
	}
	for i := range sa.Installations {
		sa.Installations[i].id = 0
	}
	for i := range sb.Installations {
		sb.Installations[i].id = 0
	}
	if x, y := mustJSON(sa), mustJSON(sb); x != y {
		t.Fatalf("the two instances differ:\n a: %s\n b: %s", x, y)
	}
}

func TestVVCompare(t *testing.T) {
	cases := []struct {
		a, b VV
		want Order
	}{
		{VV{}, VV{}, Equal},
		{VV{"a": 1}, VV{"a": 1}, Equal},
		{VV{"a": 2}, VV{"a": 1}, Newer},
		{VV{"a": 1, "b": 1}, VV{"a": 1}, Newer},
		{VV{"a": 1}, VV{"a": 1, "b": 3}, Older},
		{VV{"a": 2}, VV{"a": 1, "b": 1}, Concurrent},
		{VV{"a": 1}, VV{"b": 1}, Concurrent},
	}
	for _, c := range cases {
		if got := c.a.Compare(c.b); got != c.want {
			t.Errorf("%v.Compare(%v) = %v, want %v", c.a, c.b, got, c.want)
		}
	}
	a := VV{"a": 1}
	if m := a.Merge(VV{"a": 0, "b": 2}).Bump("a"); m["a"] != 2 || m["b"] != 2 || a["a"] != 1 {
		t.Errorf("merge and bump gave %v and left %v", m, a)
	}
}

func TestDecide(t *testing.T) {
	old, mine, theirs, both := VV{"a": 1}, VV{"a": 2}, VV{"a": 1, "b": 1}, VV{"a": 2, "b": 1}
	cases := []struct {
		name               string
		mine, theirs       VV
		mineLive, themLive bool
		same               bool
		want               verdict
	}{
		{"nothing new", mine, mine, true, true, true, keepMine},
		{"theirs is stale", mine, old, true, true, false, keepMine},
		{"theirs is newer", mine, both, true, true, false, takeTheirs},
		{"theirs deleted it since", mine, both, true, false, false, takeTheirs},
		{"both changed it differently", mine, theirs, true, true, false, conflict},
		{"both changed it alike", mine, theirs, true, true, true, joinBoth},
		{"both deleted it", mine, theirs, false, false, false, joinBoth},
		{"deleted here, changed there", mine, theirs, false, true, false, conflict},
		{"changed here, deleted there", mine, theirs, true, false, false, conflict},
	}
	for _, c := range cases {
		if got := decide(c.mine, c.mineLive, c.theirs, c.themLive, c.same); got != c.want {
			t.Errorf("%s: got %v, want %v", c.name, got, c.want)
		}
	}
}

func TestSyncCarriesHostsAppsAndInstallationsBothWays(t *testing.T) {
	ctx := context.Background()
	a, b := testDB(t), testDB(t)

	h := addHost(t, a, "tower", "192.168.1.10")
	app := addApp(t, a, "pihole", "curl x | sudo bash")
	if err := a.UpsertInstallation(ctx, app.ID, h.ID, map[string]string{"port": "80"}, 0); err == nil {
		t.Fatal("an installation needs a deployment that exists")
	}
	dep, err := a.CreateDeployment(ctx, &Deployment{AppID: app.ID, HostID: h.ID, Command: "x"})
	if err != nil {
		t.Fatal(err)
	}
	if err := a.UpsertInstallation(ctx, app.ID, h.ID, map[string]string{"port": "80"}, dep.ID); err != nil {
		t.Fatal(err)
	}
	addHost(t, b, "nas", "192.168.1.20")

	atA, atB := exchange(t, a, b)
	if atB.Added != 3 || atA.Added != 1 {
		t.Fatalf("added %d at b and %d at a, want 3 and 1", atB.Added, atA.Added)
	}
	if hostNamed(t, a, "nas") == nil || hostNamed(t, b, "tower") == nil || appNamed(t, b, "pihole") == nil {
		t.Fatal("a record did not cross")
	}
	ins, err := b.ListInstallations(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(ins) != 1 || ins[0].AppName != "pihole" || ins[0].HostName != "tower" || ins[0].Params["port"] != "80" {
		t.Fatalf("installations at b: %+v", ins)
	}
	sameShared(t, a, b)

	// Nothing has changed since, so nothing is written.
	atA, atB = exchange(t, a, b)
	if atA.Changed() || atB.Changed() || atA.Conflicts+atB.Conflicts != 0 {
		t.Fatalf("a second sync changed something: %+v %+v", atA, atB)
	}
}

// One instance was down while the other was used; when it is back it takes
// what happened, in whichever direction the sync runs.
func TestSyncCatchesUpAfterOneSideWasAway(t *testing.T) {
	ctx := context.Background()
	a, b := testDB(t), testDB(t)
	h := addHost(t, a, "tower", "192.168.1.10")
	gone := addHost(t, a, "old", "192.168.1.11")
	exchange(t, a, b)

	h.Address = "192.168.1.99"
	if err := a.UpdateHost(ctx, h); err != nil {
		t.Fatal(err)
	}
	if err := a.DeleteHost(ctx, gone.ID); err != nil {
		t.Fatal(err)
	}
	addApp(t, a, "pihole", "x")

	// b starts this one, as it would on coming back up.
	atB, _ := exchange(t, b, a)
	if atB.Added != 1 || atB.Updated != 1 || atB.Removed != 1 || atB.Conflicts != 0 {
		t.Fatalf("b took %+v", atB)
	}
	if len(atB.RemovedHostIDs) != 1 {
		t.Fatalf("removed host ids: %v", atB.RemovedHostIDs)
	}
	if got := hostNamed(t, b, "tower").Address; got != "192.168.1.99" {
		t.Fatalf("tower at b is at %s", got)
	}
	if hostNamed(t, b, "old") != nil {
		t.Fatal("the deleted host is still at b")
	}
	sameShared(t, a, b)
}

func TestSyncAsksWhenBothSidesChangedARecord(t *testing.T) {
	ctx := context.Background()
	a, b := testDB(t), testDB(t)
	ha := addHost(t, a, "tower", "192.168.1.10")
	exchange(t, a, b)
	hb := hostNamed(t, b, "tower")

	ha.Address = "10.0.0.1"
	if err := a.UpdateHost(ctx, ha); err != nil {
		t.Fatal(err)
	}
	hb.Address = "10.0.0.2"
	if err := b.UpdateHost(ctx, hb); err != nil {
		t.Fatal(err)
	}

	atA, atB := exchange(t, a, b)
	if atA.Conflicts != 1 || atB.Conflicts != 1 || atA.Changed() || atB.Changed() {
		t.Fatalf("results %+v %+v", atA, atB)
	}
	// Neither copy was touched.
	if hostNamed(t, a, "tower").Address != "10.0.0.1" || hostNamed(t, b, "tower").Address != "10.0.0.2" {
		t.Fatal("a conflict overwrote somebody's copy")
	}
	ca := conflicts(t, a)
	if len(ca) != 1 || ca[0].Kind != SyncKindHost || ca[0].Label != "tower" ||
		ca[0].Mine["Address"] != "10.0.0.1" || ca[0].Theirs["Address"] != "10.0.0.2" {
		t.Fatalf("conflict at a: %+v", ca)
	}
	// It is still a conflict however often they sync.
	exchange(t, b, a)
	if len(conflicts(t, a)) != 1 || len(conflicts(t, b)) != 1 {
		t.Fatal("the conflict went away by itself")
	}

	// b says: keep the other one's.
	cb := conflicts(t, b)[0]
	if _, err := b.ResolveSyncConflict(ctx, cb.Kind, cb.Key, true); err != nil {
		t.Fatal(err)
	}
	if hostNamed(t, b, "tower").Address != "10.0.0.1" {
		t.Fatal("b did not take a's copy")
	}
	exchange(t, a, b)
	if len(conflicts(t, a)) != 0 || len(conflicts(t, b)) != 0 {
		t.Fatal("the conflict outlived its answer")
	}
	sameShared(t, a, b)
}

func TestSyncConflictKeptMineReachesTheOtherSide(t *testing.T) {
	ctx := context.Background()
	a, b := testDB(t), testDB(t)
	app := addApp(t, a, "pihole", "v1")
	exchange(t, a, b)
	other := appNamed(t, b, "pihole")

	app.InstallCommand = "from a"
	if err := a.UpdateApp(ctx, app); err != nil {
		t.Fatal(err)
	}
	other.InstallCommand = "from b"
	if err := b.UpdateApp(ctx, other); err != nil {
		t.Fatal(err)
	}
	exchange(t, a, b)

	c := conflicts(t, a)[0]
	if _, err := a.ResolveSyncConflict(ctx, c.Kind, c.Key, false); err != nil {
		t.Fatal(err)
	}
	if _, err := a.ResolveSyncConflict(ctx, c.Kind, c.Key, false); !errors.Is(err, ErrNotFound) {
		t.Fatalf("resolving twice: %v", err)
	}
	_, atB := exchange(t, a, b)
	if atB.Updated != 1 || atB.Conflicts != 0 {
		t.Fatalf("b took %+v", atB)
	}
	if appNamed(t, b, "pihole").InstallCommand != "from a" {
		t.Fatal("b did not take the copy a kept")
	}
	sameShared(t, a, b)
}

func TestSyncAsksWhenOneSideDeletedWhatTheOtherChanged(t *testing.T) {
	for _, keepTheirs := range []bool{false, true} {
		ctx := context.Background()
		a, b := testDB(t), testDB(t)
		ha := addHost(t, a, "tower", "192.168.1.10")
		exchange(t, a, b)

		if err := a.DeleteHost(ctx, ha.ID); err != nil {
			t.Fatal(err)
		}
		hb := hostNamed(t, b, "tower")
		hb.Username = "root"
		if err := b.UpdateHost(ctx, hb); err != nil {
			t.Fatal(err)
		}
		exchange(t, a, b)
		if hostNamed(t, b, "tower") == nil {
			t.Fatal("a conflicting deletion was applied")
		}
		c := conflicts(t, a)
		if len(c) != 1 || c[0].Mine != nil || c[0].Theirs["User"] != "root" {
			t.Fatalf("conflict at a: %+v", c)
		}
		if cb := conflicts(t, b); len(cb) != 1 || cb[0].Theirs != nil {
			t.Fatalf("conflict at b: %+v", cb)
		}

		if _, err := a.ResolveSyncConflict(ctx, c[0].Kind, c[0].Key, keepTheirs); err != nil {
			t.Fatal(err)
		}
		exchange(t, a, b)
		there := hostNamed(t, a, "tower") != nil
		if there != keepTheirs || (hostNamed(t, b, "tower") != nil) != keepTheirs {
			t.Fatalf("keepTheirs=%v but the host's presence is a=%v b=%v", keepTheirs, there, hostNamed(t, b, "tower") != nil)
		}
		if len(conflicts(t, a))+len(conflicts(t, b)) != 0 {
			t.Fatal("conflicts left over")
		}
		sameShared(t, a, b)
	}
}

// Two instances set up separately will each have added the same machine.
func TestSyncJoinsRecordsMadeSeparatelyUnderOneName(t *testing.T) {
	ctx := context.Background()
	a, b := testDB(t), testDB(t)
	addHost(t, a, "tower", "192.168.1.10")
	hb := addHost(t, b, "tower", "192.168.1.10")
	addApp(t, a, "pihole", "from a")
	appB := addApp(t, b, "pihole", "from b")
	dep, err := b.CreateDeployment(ctx, &Deployment{AppID: appB.ID, HostID: hb.ID, Command: "x"})
	if err != nil {
		t.Fatal(err)
	}
	if err := b.UpsertInstallation(ctx, appB.ID, hb.ID, nil, dep.ID); err != nil {
		t.Fatal(err)
	}

	atA, atB := exchange(t, a, b)
	// The hosts agree and become one; the apps differ and are asked about.
	if atA.Conflicts != 1 || atB.Conflicts != 1 {
		t.Fatalf("results %+v %+v", atA, atB)
	}
	exchange(t, a, b)
	for name, db := range map[string]*DB{"a": a, "b": b} {
		hosts, _ := db.ListHosts(ctx)
		apps, _ := db.ListApps(ctx)
		if len(hosts) != 1 || len(apps) != 1 {
			t.Fatalf("%s has %d hosts and %d apps", name, len(hosts), len(apps))
		}
		if c := conflicts(t, db); len(c) != 1 || c[0].Kind != SyncKindApp {
			t.Fatalf("%s conflicts: %+v", name, c)
		}
	}
	c := conflicts(t, a)[0]
	if _, err := a.ResolveSyncConflict(ctx, c.Kind, c.Key, true); err != nil {
		t.Fatal(err)
	}
	exchange(t, a, b)
	if appNamed(t, a, "pihole").InstallCommand != "from b" {
		t.Fatal("a did not take b's app")
	}
	// The installation b had on its own copies came across onto a's.
	if ins, _ := a.ListInstallations(ctx); len(ins) != 1 {
		t.Fatalf("installations at a: %+v", ins)
	}
	sameShared(t, a, b)
}

func TestSyncUninstallThenInstallAgain(t *testing.T) {
	ctx := context.Background()
	a, b := testDB(t), testDB(t)
	h := addHost(t, a, "tower", "192.168.1.10")
	app := addApp(t, a, "pihole", "x")
	install := func(params map[string]string) {
		t.Helper()
		dep, err := a.CreateDeployment(ctx, &Deployment{AppID: app.ID, HostID: h.ID, Command: "x"})
		if err != nil {
			t.Fatal(err)
		}
		if err := a.UpsertInstallation(ctx, app.ID, h.ID, params, dep.ID); err != nil {
			t.Fatal(err)
		}
	}
	count := func(db *DB) int {
		ins, err := db.ListInstallations(ctx)
		if err != nil {
			t.Fatal(err)
		}
		return len(ins)
	}
	install(map[string]string{"v": "1"})
	exchange(t, a, b)
	if count(b) != 1 {
		t.Fatal("the installation did not cross")
	}
	if err := a.ForgetInstallation(ctx, app.ID, h.ID); err != nil {
		t.Fatal(err)
	}
	exchange(t, a, b)
	if count(b) != 0 {
		t.Fatal("the removal did not cross")
	}
	install(map[string]string{"v": "2"})
	exchange(t, a, b)
	ins, _ := b.ListInstallations(ctx)
	if len(ins) != 1 || ins[0].Params["v"] != "2" {
		t.Fatalf("the second install at b: %+v", ins)
	}
	// A redeploy with new parameters is a change like any other.
	install(map[string]string{"v": "3"})
	exchange(t, a, b)
	if ins, _ := b.ListInstallations(ctx); ins[0].Params["v"] != "3" {
		t.Fatalf("the redeploy at b: %+v", ins)
	}
	sameShared(t, a, b)
}

// The machine an instance runs on is at 127.0.0.1 there and nowhere else.
func TestSyncSharesTheHomeHostUnderAnAddressOthersCanUse(t *testing.T) {
	ctx := context.Background()
	a, b := testDB(t), testDB(t)
	home := addHost(t, a, "pia", "127.0.0.1")
	if err := a.SetHostSelf(ctx, home.ID, true, "machine-a"); err != nil {
		t.Fatal(err)
	}
	updater, err := a.CreateApp(ctx, &App{Name: "HostMan", InstallCommand: "x", HealthType: HealthNone, SelfUpdate: true})
	if err != nil {
		t.Fatal(err)
	}
	_ = updater
	addHost(t, a, "scratch", "localhost")

	// Before a probe has said where the machine is, there is nothing to share.
	exchange(t, a, b)
	if hosts, _ := b.ListHosts(ctx); len(hosts) != 0 {
		t.Fatalf("b got %d hosts", len(hosts))
	}
	if apps, _ := b.ListApps(ctx); len(apps) != 0 {
		t.Fatal("the self-update app crossed")
	}

	facts := HostFacts{IsSelf: true, MachineID: "machine-a", Addresses: []HostAddress{{Interface: "eth0", Address: "192.168.1.5"}}}
	if err := a.MarkHostOnline(ctx, home.ID, facts); err != nil {
		t.Fatal(err)
	}
	exchange(t, a, b)
	there := hostNamed(t, b, "pia")
	if there == nil || there.Address != "192.168.1.5" || there.IsSelf {
		t.Fatalf("pia at b: %+v", there)
	}
	if got := hostNamed(t, a, "pia").Address; got != "127.0.0.1" {
		t.Fatalf("pia at a moved to %s", got)
	}
	if atA, atB := exchange(t, a, b); atA.Changed() || atB.Changed() {
		t.Fatalf("a settled pair changed: %+v %+v", atA, atB)
	}

	// b renames it, and tries another address: the name is b's to change, the
	// address is not.
	there.Name, there.Address = "pi-a", "10.9.9.9"
	if err := b.UpdateHost(ctx, there); err != nil {
		t.Fatal(err)
	}
	exchange(t, a, b)
	exchange(t, a, b)
	if h := hostNamed(t, a, "pi-a"); h == nil || h.Address != "127.0.0.1" {
		t.Fatalf("at a: %+v", h)
	}
	if h := hostNamed(t, b, "pi-a"); h == nil || h.Address != "192.168.1.5" {
		t.Fatalf("at b: %+v", h)
	}

	// The machine gets another address; b hears.
	facts.Addresses[0].Address = "192.168.1.77"
	if err := a.MarkHostOnline(ctx, home.ID, facts); err != nil {
		t.Fatal(err)
	}
	exchange(t, a, b)
	if h := hostNamed(t, b, "pi-a"); h.Address != "192.168.1.77" {
		t.Fatalf("at b after the move: %+v", h)
	}

	// b deletes it: gone from b's list for a moment, but a's own machine is
	// not b's to remove, and it comes back.
	if err := b.DeleteHost(ctx, hostNamed(t, b, "pi-a").ID); err != nil {
		t.Fatal(err)
	}
	exchange(t, a, b)
	exchange(t, a, b)
	if hostNamed(t, a, "pi-a") == nil || hostNamed(t, b, "pi-a") == nil {
		t.Fatal("the home host did not survive being deleted elsewhere")
	}
	if len(conflicts(t, a))+len(conflicts(t, b)) != 0 {
		t.Fatal("conflicts left over")
	}
	sameShared(t, a, b)
}

func TestSyncRefusesItsOwnState(t *testing.T) {
	ctx := context.Background()
	a := testDB(t)
	s, err := a.ExportSync(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := a.ApplySync(ctx, s); err == nil {
		t.Fatal("a database applied its own state")
	}
}

// Deleting a host takes its installations with it on both sides.
func TestSyncDeletingAHostTakesItsInstallations(t *testing.T) {
	ctx := context.Background()
	a, b := testDB(t), testDB(t)
	h := addHost(t, a, "tower", "192.168.1.10")
	app := addApp(t, a, "pihole", "x")
	dep, err := a.CreateDeployment(ctx, &Deployment{AppID: app.ID, HostID: h.ID, Command: "x"})
	if err != nil {
		t.Fatal(err)
	}
	if err := a.UpsertInstallation(ctx, app.ID, h.ID, nil, dep.ID); err != nil {
		t.Fatal(err)
	}
	exchange(t, a, b)
	if err := b.DeleteHost(ctx, hostNamed(t, b, "tower").ID); err != nil {
		t.Fatal(err)
	}
	exchange(t, a, b)
	if ins, _ := a.ListInstallations(ctx); len(ins) != 0 || hostNamed(t, a, "tower") != nil {
		t.Fatal("the host or its installation is still at a")
	}
	sameShared(t, a, b)
}

// A conflict settled differently on each side before they next speak must be
// asked about again: the two picks are themselves two changes made apart.
func TestSyncConflictSettledDifferentlyOnEachSideIsAskedAgain(t *testing.T) {
	ctx := context.Background()
	a, b := testDB(t), testDB(t)
	app := addApp(t, a, "pihole", "v1")
	exchange(t, a, b)
	other := appNamed(t, b, "pihole")

	app.InstallCommand = "from a"
	if err := a.UpdateApp(ctx, app); err != nil {
		t.Fatal(err)
	}
	other.InstallCommand = "from b"
	if err := b.UpdateApp(ctx, other); err != nil {
		t.Fatal(err)
	}
	exchange(t, a, b)

	// Each keeps its own copy.
	for _, db := range []*DB{a, b} {
		c := conflicts(t, db)[0]
		if _, err := db.ResolveSyncConflict(ctx, c.Kind, c.Key, false); err != nil {
			t.Fatal(err)
		}
	}
	exchange(t, a, b)
	if len(conflicts(t, a)) != 1 || len(conflicts(t, b)) != 1 {
		t.Fatalf("differing picks were not asked about again: a has %d, b has %d",
			len(conflicts(t, a)), len(conflicts(t, b)))
	}

	// Both now pick a's: the same pick twice is not a conflict.
	ca := conflicts(t, a)[0]
	if _, err := a.ResolveSyncConflict(ctx, ca.Kind, ca.Key, false); err != nil {
		t.Fatal(err)
	}
	cb := conflicts(t, b)[0]
	if _, err := b.ResolveSyncConflict(ctx, cb.Kind, cb.Key, true); err != nil {
		t.Fatal(err)
	}
	exchange(t, a, b)
	if len(conflicts(t, a))+len(conflicts(t, b)) != 0 {
		t.Fatal("the same pick on both sides was asked about")
	}
	if appNamed(t, b, "pihole").InstallCommand != "from a" {
		t.Fatal("b did not end with the copy both kept")
	}
	sameShared(t, a, b)
}
