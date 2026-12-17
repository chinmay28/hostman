# Changelog

Releases are `vYEAR.MONTH.PATCH` — a calendar version, where YEAR.MONTH is the
month of the release's commit and the patch number is the repository's commit
count, so `v2026.11.42` is the 42nd commit, made in November 2026. See
[`server/internal/version/version.go`](./server/internal/version/version.go).

Each section below is the body of the corresponding GitHub release, and is what
cuts it: `.github/workflows/release.yml` publishes a commit only when this file
has a `## <version>` heading naming that commit's own version exactly. A push to
`main` without one is an ordinary commit; a tag without one is refused. Work not
yet released sits under `## Unreleased`, which never matches a version — rename
it to the version when cutting the release.

## v2026.12.109

### Android app

- **The page has the whole screen.** The line above it — where HostMan comes
  from and **Switch** — is gone. Both now open the app's settings, in a first
  section, *Where HostMan runs*: the server in use (or *On this phone*), one
  tap to **Switch to this phone** / **Switch to** the server, which closes
  Settings onto the new mode, and *Servers* beside it. The launcher shortcuts
  are unchanged: *Switch to …* and *Settings*.
- **Settings on any server.** HostMan's page tells the app it has its
  *App settings* button. A page that does not — from a server older than the
  button — gets a small settings button of the app's own in its bottom left
  corner, above the tab bar, so the app's settings are never out of reach.

## v2026.12.108

### Android app

- **More than one server.** *Connect to a server* is now a list: add, name,
  edit, reorder and remove servers in the app's settings (*Servers*), and tap
  one to use it now. The address you had becomes the first entry by itself.
- **Automatic failover.** While a server is on screen the app checks its
  `/api/health` every 15 seconds; after two failed checks in a row (a page
  that fails to load counts as one) it opens the next server in the list that
  answers, on its start page. It does not move back by itself — pick the first
  server again when it is back. With no server answering it keeps trying all
  of them.
- **Told when it happens.** Each failover shows a notice in the app and a
  notification on a new *Server failover* channel (the app asks to notify when
  you save a second server), and is kept in *Failover history* — the last 20,
  with when and why.
- Each server keeps its own sign-in, even two HostMans on one machine; a
  deployment followed in a notification stays with the server it runs on.

## v2026.12.107

### Sync

- **Two HostMans can be kept the same.** Settings has a new *Sync with another
  HostMan*: give either one the other's address (and PIN) and both end up with
  the same hosts, apps and installations, and stay that way. Each keeps working
  by itself while the other is off and catches up when it is back.
- **A change made on both is asked about.** If the same host, app or
  installation was changed on both before they next spoke — or changed on one
  and deleted on the other — nothing is overwritten: both show the two versions
  until you choose one, on either.
- Each HostMan keeps its own SSH key and adds the other's public key to the
  hosts it can reach, so a HostMan you sync with can run commands on your
  hosts. Status, telemetry, health checks, deployment logs and sleep schedules
  stay per-HostMan. See *Syncing two HostMans* in the README.

### Updating

- **Updating an existing install no longer fails and rolls back.**
  The migration that adds a host's IP addresses was placed above two older
  ones instead of after them, so an existing install was handed the
  power-schedule migration a second time, stopped with `migration 24: table
  power_schedules already exists`, and the installer put the previous version
  back. The migration is now last, where every existing install — including
  one that ran the misplaced order — upgrades cleanly. Nothing was lost in a
  failed attempt; run the update again.

### Settings

- **Sheets on the Settings tab fit the screen again.** The key fingerprint is
  one long word, wider than its card on a phone, and it stuck out past the
  screen edge. A phone lays the tab bar and every sheet out to the widest
  thing on the page, so Update HostMan and Rotate key opened with their
  buttons cut off at the bottom and right. Long words now break onto the next
  line, on every page.

### Hosts

- **A host's page shows its IP address.** The first card on a host's page now
  has the host's IPv4 address under the `user@address` it was added by, so a
  host added by name says where it actually is. A host with several — wired
  and Wi-Fi, a VPN — lists each with its interface (`eth0 192.168.1.5 · wlan0
  192.168.1.9`), the one carrying the default route first. Docker's and other
  container bridges are left out. The cards on the Hosts tab show the same
  line in small text. The address appears after the host's next reading.

- **A host that is on but hung says so.** When a host accepted HostMan's
  connection and then never answered, its page showed `probe failed (exit
  137):` — the status of the kill HostMan itself sends after waiting 25
  seconds. It now says the host is switched on and something on it is hung or
  very slow, which is a different thing to go and look at than a machine that
  is off.

### Files

- **Download a file or a folder from a host.** The ⋯ sheet of every file and
  folder, and the page a file opens on, now have **Download**: the item is
  saved onto the device you are holding — in the Android app, into
  *Downloads/HostMan*. It is streamed from the host through HostMan and never
  held, so its size is limited only by where it is going, and the browser
  shows its own progress. A folder comes as a `.tar` of itself, made by the
  host as it is sent. A download that is cut off shows as failed rather than
  as a short file. For scripts it is
  `GET /api/hosts/{id}/files/download?path=`.

### Hosts

- **HostMan no longer gets in the way of the sleep it asked for.** Putting a
  host to sleep could fail, and on a machine with an NVIDIA card leave the
  graphics driver deadlocked until a reboot. Two things did it. HostMan kept
  polling the host as it went, and the probe's `df` waiting on a FUSE mount (an
  NTFS disk) is a process the kernel cannot freeze, so the suspend was given
  up; a host is now left unpolled for 90 seconds after it accepts a sleep, a
  shutdown or a reboot, or until Wake is pressed. And when `systemctl suspend`
  failed, HostMan went on to write to `/sys/power/state` itself, suspending the
  machine without the drivers' preparation; sleep is now asked for one way
  only, and a suspend that fails is left failed.
- **A scheduled sleep that did not take says so.** A host still answering
  three minutes after it accepted its scheduled sleep has that recorded on its
  schedule card, in place of "put to sleep".

## v2026.12.96

### Android app

- **Switch between a server and the phone in one tap.** A line above the page
  says which HostMan it is — *On this phone* or the server's name — with a
  **Switch** to the other, and a long press on the icon offers *Switch to …*
  beside Settings. Nothing is moved or deleted: each mode keeps its address,
  or its hosts and key, for when you switch back.

### Installing and updating

- **Updating an older install no longer fails on its database.** The sleep and
  wake-on-LAN changes each added a database migration above the
  port-forwarding ones instead of after them. An install that already had port
  forwarding was handed that migration a second time, stopped with
  `duplicate column name: forward_port`, and was rolled back. The migrations
  are back in the order they first shipped, with the two new ones last, so
  every install from before, between and after those changes upgrades.
- **An update no longer dies on one failed lookup.** The installer makes two
  trips to GitHub for the source — the commits, then the new commit's files —
  and a resolver that dropped the second ended the update on git's
  `could not fetch … from promisor remote` and nothing else. Both trips are
  now tried three times, and a failure says what failed and that nothing was
  changed.

### Torrents

- **Remove several torrents at once.** With more than one torrent in the list,
  **Select torrents to remove** puts a tick on every card and a bar under the
  header with the count, **Select all** and **Remove N**. The sheet asks the
  same question a single removal does — keep the files or delete them too,
  saying how much is downloaded across the selection — once for all of them.
  Deluge is handed the whole selection in one go rather than a torrent at a
  time.

### Hosts

- **Power: reboot, shut down or sleep.** The host page's Restart card is now
  **Power**, with a button for each. Every one asks before it does anything —
  the question says what will and will not bring the machine back, since
  HostMan can only watch a host return from a reboot — so a stray tap costs a
  Cancel. Sleep works where the host's kernel offers a suspend state (an x86 PC
  running Linux); where it does not, as on a Raspberry Pi, the button is
  disabled and says why. `POST /api/hosts/{id}/reboot` is replaced by
  `POST /api/hosts/{id}/power` with `{"action": "reboot" | "shutdown" | "sleep"}`.
- **Wake a host that is asleep or off.** Once a host stops answering, its
  Power card offers **Wake**, which sends a wake-on-LAN packet
  (`POST /api/hosts/{id}/wake`) to the address of its wired network card,
  recorded while it was up. Sleep and Shut down switch wake-on-LAN on for that
  card before the machine goes, where `ethtool` is installed, and say whether
  it took. It works for a host on the same network as HostMan, on a wired card,
  with wake-on-LAN enabled in its firmware; the button is disabled, with the
  reason, for a host on Wi-Fi or one HostMan has not probed since this release.
- **A sleep and wake schedule.** A host's page has a **Sleep and wake
  schedule** card under Power: a sleep time, a wake time and the days of the
  week, which can be set, changed and removed. HostMan then does what the Sleep
  and Wake buttons do, at those minutes, and the card says what comes next and
  what it last did — or why it could not. The times are on HostMan's own clock,
  which the form shows, and each is taken on its own day, so a weekday schedule
  leaves the host asleep over the weekend. It is offered for a host that can
  sleep and that HostMan can wake: not a Raspberry Pi, not a host on Wi-Fi, and
  not the machine HostMan runs on. An event missed by more than five minutes
  because HostMan was not running is dropped, not run late.
  `GET`, `PUT` and `DELETE /api/hosts/{id}/power/schedule`.
- **Wake pressed straight after Sleep now works.** The Wake button appears the
  moment a host accepts a sleep or a shutdown, a few seconds before the machine
  has gone, and a packet sent in between woke nothing and said nothing. The
  packet is now sent again 5, 15, 30 and 60 seconds after the first. Sending
  the host down again from HostMan, or removing it, cancels the ones not yet
  sent.
- **A host sent down from HostMan goes on saying so.** "Put to sleep from
  HostMan" used to be replaced by the poller's connection error within about
  twenty seconds. The notice now stays as the host's error until it answers
  again, across a restart of HostMan too. A changed host key is still reported
  as that.

## v2026.11.85

### Torrents

- **A list of picked `.torrent` files is added several at a time.** Files went
  to the host one after another, and each add was followed by a full read of
  the downloader — two SSH sessions and two runs of `deluge-console` per file,
  which on a Pi made a season take minutes. Now four go at once, each add
  answers only whether deluge took the torrent, and the downloader is read
  once when the list has gone. The first file still goes alone, so a stopped
  daemon is started once.

## v2026.11.84

### Torrents

- **Add several `.torrent` files in one go.** Picking files on the Torrents
  screen now puts them on a list, and each further pick adds to it; **Add N
  files** hands every one to deluge as a torrent of its own, saying which is
  going (`Adding 2 of 5…`). The list is there because a phone's picker cannot
  be relied on for several files at once — some hand over one, some hand over
  nothing when several were ticked — so picking one at a time builds the same
  list. One that is not a torrent, or that deluge will not take, does not cost
  the rest: the others are added, and the screen names the ones that were not
  and why.
- **Pick a folder of `.torrent` files.** For a phone whose picker gives up one
  file at a time, **Pick a folder of .torrent files** takes every `.torrent`
  under the folder, subfolders included, onto the list in one go. Whatever else
  is in the folder is left out rather than reported.

## v2026.11.79

**Downloads:** `hostman-<version>-linux-arm64` and `-linux-amd64` (the server,
static, with the web UI built in) and **`hostman.apk`** (new: HostMan for
Android — on the phone, open
`https://github.com/chinmay28/hostman/releases/latest/download/hostman.apk` and
install it; see [`docs/android.md`](./docs/android.md)). All are in
`SHA256SUMS`. `scripts/quickstart.sh` still builds from source on the machine,
as before.

### HostMan for Android

A phone app for HostMan, in two modes you can switch between in its settings:

- **Connect to a server.** HostMan runs on your Pi and the phone opens it. Type
  the address, or tap **Find on this network** to list every HostMan that
  answers on your Wi-Fi.
- **Run HostMan on this phone.** The whole of HostMan runs on the phone — its
  SSH key, its database, deployments, shells — with nothing else to keep
  running. It is always behind a PIN (yours, or a secret only the app knows),
  finds `.local` hosts by multicast DNS, and can serve other devices on the
  Wi-Fi when you give it a PIN for them. It cannot manage the phone itself or
  update itself: a newer `hostman.apk` is the update.

Either way the app shows HostMan's own web interface, so everything the browser
does, the app does. What it adds:

- **Deployments keep reporting after you leave.** Open a running deployment and
  it follows you into the notification shade with its latest output, then says
  how it ended. Tap it for the log.
- The file picker for uploads, other sites in the phone's browser, the app's
  settings from HostMan's Settings tab or a long press on its icon, and the
  developer badge on the first screen.

### On the server

- **Answers the app's network search** on UDP port 8900, from private
  addresses only. `-discovery-port 0` turns it off; `-name` sets what it is
  listed as.
- New flags for a HostMan that something else runs, all inert by default:
  `-managed-by` (no home host and no self-update), `-forward-bind` (where port
  forwards listen), and `HOSTMAN_DNS_FILE` / `HOSTMAN_DNS` / `HOSTMAN_TZ` for a
  host without `/etc/resolv.conf` or a zone of its own.

### The version comes from the commit

The version is still `vYEAR.MONTH.PATCH`, but YEAR.MONTH is now the month of
the commit being built rather than constants bumped by hand, so
`make bump-version` is gone. `make version` still prints it.
