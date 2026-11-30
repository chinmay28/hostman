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

## Unreleased

### HostMan for Android

- **Run on this phone is a native app now.** Choosing *Run on this phone* on
  the first screen — SAND Vault's two cards, *Connect to a server* and *Run on
  this phone* — opens HostMan as an Android app of its own: Overview, Hosts,
  Apps and Settings as on the web, with its own database and its own SSH key,
  reaching your hosts over SSH from the phone. Add a host by address (with its
  password once to set up access), see its status and metrics, add apps by
  their install command, deploy, redeploy and uninstall with the log streaming
  live and a notification that follows the deployment after you leave the app,
  check health, manage a host's services (start, stop, restart, reload, boot,
  logs), and reboot, shut down, sleep or wake a host. The rules are the
  server's own, ported and tested against it, and the scripts it runs are the
  server's, byte for byte. Not in the phone app yet: port forwards, shell,
  files, cron, boot history, sleep schedules, torrents, VirtualBox, Ollama,
  Claude Code; the server has all of them.
- **The server no longer runs on the phone.** The full-stack mode's Go server,
  its supervisor, DNS watcher and PIN are gone from the APK, which needs no Go
  or Node to build and runs on any processor. Upgrading brings that server's
  hosts, apps, installations and SSH key into the native app, once.
- **Switching is one tap, and loses nothing.** A strip above the server's page
  says which server you are on and switches to the phone; the native app's
  header says *On this phone* and switches to the server; the home-screen icon's
  long press offers *Switch to server* / *Switch to phone*. Each mode keeps its
  own data. With no server set yet, switching asks for its address, and Back
  stays on the phone.
- **Move your hosts and apps between phone and server.** Export to and import
  from a JSON file in the server's own API shapes, or import from and copy to a
  HostMan server directly (with its PIN if it has one).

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
