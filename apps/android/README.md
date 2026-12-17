# HostMan for Android — how it is built

The app (`apps/android`) is HostMan's own web interface in a web view, in front
of one of two servers: a HostMan on another machine (thin client), or the real
`hostman` binary running on the phone (full stack). Using it is in the
[guide](../../docs/android.md). It is modelled file for file on SAND Vault's
Android app in SAND Harbor.

```
 ┌──────────────────────── the phone ──────────────────────────────┐
 │  MainActivity                                                    │
 │   WebView ── HostMan's web UI, from Origin only                  │
 │     ▲  hostman-bridge.js (document start, Origin only)           │
 │     │  HostManAndroid ⇄ PageBridge: settings, watch, save, share │
 │     │                         │                                  │
 │     │                         ▼                                  │
 │     │                  DeploymentService ── GET /api/deployments/{id}
 │     │ thin client            full stack                          │
 │     │     │                http://127.0.0.1:8899  (PIN: the app's)
 │     │     │                     ▲                                │
 │     │     │   ServerService ── ServerSupervisor ── libhostman.so │
 │     │     │   (foreground)       restart, log    -managed-by …   │
 │     │     │                     ▲  HOSTMAN_DNS_FILE ← DnsWatcher │
 └─────┼─────┼─────────────────────┼────────────────────────────────┘
       │     ▼                     ▼
       │  http://nakedpi.local:8899   hosts, over SSH
```

## One interface, two servers

The web UI already does everything, and is built for a phone. A native client
would have to be written again for each screen and would fall behind the
moment the web gained one, so the app shows the server's page and adds only
what a web view lacks — and the one thing the web cannot do: report on a
deployment after the person has left.

Thin client and full stack differ in the origin the web view opens: the
configured server, or `http://127.0.0.1:<port>`. Everything else is the same
code keyed on that origin.

**Switching is one tap.** Nothing of the app's own sits above the page: the
web view fills the screen below the status bar. The first section of Settings,
*Where HostMan runs*, names the origin — "On this phone" or the server in use
— with a **Switch to this phone** / **Switch to nakedpi.local** row and the
*Servers* row beside it, and a dynamic launcher shortcut (the same words,
`ModeShortcuts`) sits beside the static Settings one. `core/ModeSwitch` decides
what a tap does from each state (go, stay for a shortcut naming the current
mode, ask for an address, refuse the phone where `libhostman.so` is missing)
and what both are labelled. Settings' row sends `MainActivity` the shortcut's
own intent (`ACTION_SWITCH`, marked as from Settings so it is not counted as a
shortcut use) and closes, so the switch lands on the new mode. Only the mode
is saved, then `MainActivity.adopt` does what coming back from Settings always
did: stop the phone's server when leaving it, start it when arriving. With no
address remembered, the switch opens `SetupActivity` on the server card and
saves nothing until Continue, so Back leaves the phone mode as it was.

**Settings is reachable whatever the server.** The page's own button (⚙ App
settings, on its Settings tab) calls `openSettings()`, and the page announces
that it has one with `settingsShown()` as soon as it is up
(`apps/web/src/lib/nativeApp.ts`). A page that has not announced one within
`SettingsButton.GRACE_MS` of finishing loading — an older server's, with no
such button — gets the app's own small, translucent ⚙ over it, bottom start on
the line of the page's add button and clear of its tab bar; one that has
announced gets nothing. `core/SettingsButton` makes that call; `MainActivity`
only draws it, and resets it with every new document. The error screen keeps
its Settings button, and the launcher's static *Settings* shortcut works in
every mode.

## More than one server, and failover

"Connect to a server" is an ordered list (`core/ServerList`: add, edit,
remove, move, use, duplicates refused by origin, addresses read by
`Origin.parse` as the single address always was). It is kept as JSON under
`servers` in the same preferences; the one in use is also written to the old
`server_address`, so a downgrade still finds its server. A saved single address
becomes the list of one the first time `ConfigStore` reads it, and nothing else
changes. `AppConfig.origin()` is the entry in use; `ModeSwitch` treats an empty
list as "no address" and names Settings' switch after the entry in use, so a switch
still saves the mode and nothing else — the list and its choice are kept on
the phone. The list is edited in `ServersActivity`, reached from Settings.

Failover is `core/Failover`, a state machine with no threads and no I/O.
`MainActivity` runs a main-thread `Handler` every 15 s between `onStart` and
`onStop` (never in the background, never on the phone), asks the policy what
to do, runs the probes it names on a worker thread (`core/ServerProbe`:
`GET /api/health`, 5 s + 5 s, read by `core/Health`, failures named in plain
words) and hands the results back. A main-frame `onReceivedError` (a network
failure, not an HTTP status) is a failed probe that asks for another at once.
The rules, each a test in `FailoverTest`: two failures in a row declare the
server in use down; the others are tried in list order, skipping it; the first
healthy one is switched to; none answering is announced once and then every
server is tried each tick; **no fail-back** (`Failover.FAIL_BACK`, one line).

A switch saves the entry in use and recreates the activity, exactly as a change
from Settings does: the web view, the bridge and `NavigationPolicy` are rebuilt
for the new origin, which opens on its start page. Each automatic switch goes
into `core/FailoverJournal` (20, newest first, JSON in the preferences, garbage
dropped), a `Snackbar` with *History* (`FailoverHistoryActivity`), and a
notification on the *Server failover* channel (`FailoverNotice`), whose
permission is asked for when a second server is saved.

Sessions stay with their server. Cookies belong to a host, not a port, so two
HostMans on one machine would see each other's `hostman_session`;
`WebSession.enter` (deciding with `core/SessionShelf`) puts the old origin's
session aside and restores the new one's — or none, so its own PIN screen
shows. `DeploymentService` keeps following a deployment on the server it was
started on, and its notification opens the deployment only there.

## The server on the phone

**The binary.** Full stack runs the real `hostman`, built by the app's Gradle
build (`buildHostmanWeb` then `buildHostmanServer`, before `preBuild`) with the
PWA embedded, and packaged as `lib/arm64-v8a/libhostman.so`: Android lets an app
execute files only from its native library directory, and only if they are
installed as files (`useLegacyPackaging`). `-PappServer=false` builds a thin
client without Go or Node.

It is `GOOS=linux GOARCH=arm64 CGO_ENABLED=0`, static, rather than
`GOOS=android`: HostMan's SQLite is `modernc.org/sqlite`, whose transpiled C
runtime wants a static Linux binary there (CountRoster's engine learned this).
Go's Linux port reads no zone database on Android, so the binary carries its
own (`-tags timetzdata`). 32-bit ARM and x86 are left out.

**What Android lacks**, and how the server is told (all additive; every flag
and variable is inert unset, so it is the same binary as everywhere else):

- `/etc/resolv.conf`. `DnsWatcher` writes the current network's DNS servers to
  a file on every network change and names it in `HOSTMAN_DNS_FILE`;
  [`server/internal/hostenv`](../../server/internal/hostenv) installs a resolver
  that re-reads it and asks those servers in turn (`HOSTMAN_DNS`, 1.1.1.1 and
  8.8.8.8, only while the phone names none). Names under `.local` are asked of
  multicast DNS as one-shot queries, which is what a Linux machine gets from
  avahi and a static binary never does.
- The local zone: Go on Android starts in UTC; `HOSTMAN_TZ` carries the phone's.
- A home host. HostMan normally registers the machine it runs on and updates
  itself through it. A phone has no sshd, no sudo and an APK instead of an
  installer, so the app passes `-managed-by "the HostMan Android app"`: no home
  host, no updater app, and `/api/self` says what updates HostMan instead, which
  Settings shows.
- `HOME`, `TMPDIR`, `XDG_*` and `USER` point at the app's own directories
  (`/sdcard` and `/data/local/tmp` are not writable; `os/user` has no
  `/etc/passwd`).

`core/ServerLaunch.kt` is the whole command line and environment, tested on its
own — including that every flag it passes is one `cmd/hostman` declares.

**Never open.** Every app on a phone can reach 127.0.0.1, and this server holds
a key that runs commands as root on every host. So it always runs behind
`HOSTMAN_PIN` (in the environment, not on the command line): the person's PIN
if they set one, else a random secret the app keeps in private storage. The app
signs its own web view in — `POST /api/session`, as the PIN screen does — and
hands the cookie to the web view's `CookieManager` before opening the page, and
again whenever the server restarts, since sessions live in its memory
(`core/SessionLogin`, `WebSession`). *Serve other devices* is refused until the
person has chosen a PIN of four characters or more.

**Binding.** Loopback by default, discovery off, port forwards on 127.0.0.1
(`-forward-bind`). *Serve other devices* binds `0.0.0.0`, answers the network
search on UDP 8900, and lets forwards listen on every interface.

**Keeping it running.** `ServerService` is a foreground service of type
`specialUse` owning one `ServerSupervisor`, exactly as SAND Vault's: health
wait on `/api/health`, restart with backoff, left down after five exits in two
minutes with the log's tail, SIGTERM (HostMan records an outcome for every
deployment in flight) then SIGKILL, and a stale server from an earlier run found
in `/proc` by its program path and ended first.

## Native where it pays

- **Deployments in a notification** (`DeploymentService`,
  `core/DeploymentWatch`). The deployment page calls
  `window.hostmanApp.watchDeployment(id, title)` for a running deployment
  (`apps/web/src/lib/nativeApp.ts`, nothing in a browser). A foreground service
  polls `GET /api/deployments/{id}` every 3 s with the web view's cookies, shows
  the last line of output (colour codes and progress-bar carriage returns
  resolved), and posts how it ended on its own channel. An unreachable server is
  retried every 10 s for ten minutes — a self-update restarts HostMan half way —
  before it gives up. It watches; it never runs or stops anything.
- **Find on this network** (`LanDiscovery`, `core/DiscoveryProtocol`, the Go
  responder in [`server/internal/discovery`](../../server/internal/discovery)):
  a UDP broadcast, answered with port, name and version, only from private
  addresses. `DiscoveryProtocolTest` checks the constants against the Go source.
- **Downloads and the share sheet** (the bridge, `Downloads`, `Sharing`,
  `SaveToDownloadsActivity`): ported whole from SAND Vault. The file browser's
  **Download** clicks an `<a download>` on HostMan's own address
  (`apps/web/src/lib/download.ts`), which the bridge hands to the app to fetch
  with the page's cookies into *Downloads/HostMan*; `navigator.share({files})`
  works the day the page uses it.
- **The developer badge** on the setup screen, flashed full screen natively
  (`DevFlash`, `core/DevFlashCurve` — the web's keyframes, checked against
  `styles.css` by a test).

Left to the web on purpose: the shell (HostMan's web terminal already works in
a web view; an `ssh://` hand-off would need a key the phone app has no business
holding), and every management screen.

## Navigation and the bridge

`core/NavigationPolicy` keeps only the origin's pages (and `blob:`/`data:`) in
the app; other `http(s)` — an app's page, a forwarded port, Claude Code's
sign-in — goes to the phone's browser; `intent:` is sanitised as Chrome does;
`javascript:`, `file:`, `content:` and `ws:` navigations are refused.

`assets/hostman-bridge.js` and the `HostManAndroid` object are given to the
origin alone (`addDocumentStartJavaScript` and `addWebMessageListener` with
that origin as the only rule). Messages are `core/Bridge.kt`: `hello`,
`settings`, `settings-shown`, `watch`, and the chunked file transfer (`begin`/`chunk`/`end`,
`fetch`, `share`) whose limits `core/Transfers.kt` enforces. The page side is
tested against the real script in `apps/web/src/lib/bridge.test.ts`, and
`BridgeTest` checks the script sends what `parse()` reads.

## Code layout

```
apps/android/
├── core/   plain Kotlin, JVM-tested, no Android:
│           Origin, NavigationPolicy, AppConfig, ModeSwitch, ServerList,
│           Failover, FailoverJournal, ServerProbe, ServerLaunch
│           (+ DnsList, MachineName), ServerSupervisor (+ RestartPolicy,
│           StaleServers), Health, SessionLogin (+ SessionShelf), DeploymentWatch, Bridge,
│           SettingsButton, Transfers, FileNames, AcceptTypes, DiscoveryProtocol,
│           DevFlashCurve
└── app/    the Android shell around it:
            MainActivity, ModeShortcuts, PageBridge + assets/hostman-bridge.js, WebSession,
            ServerService + LocalServer + DnsWatcher, DeploymentService,
            Downloads, Sharing, SaveToDownloadsActivity, SetupActivity,
            SettingsActivity, ServersActivity, FailoverHistoryActivity,
            FailoverNotice, DevFlash, LanDiscovery, ConfigStore
```

```sh
./gradlew --no-daemon -PcoreOnly :core:test        # no Android SDK needed
./gradlew --no-daemon :app:lintDebug :app:assembleRelease
make android                                       # from the repo root, version-stamped
```

The icons are cut from `art/hostman-logo.png` by `make icons`
([tools/icongen](../../tools/icongen/README.md)). The version is the
repository's: `-PappVersionName`/`-PappVersionCode` (the commit count) from
`scripts/version.mjs`, `dev`/`1` unstamped. Releases are signed with one fixed key, read from the `ANDROID_KEYSTORE_BASE64`
and `ANDROID_KEYSTORE_PASSWORD` repository secrets (a PKCS12 keystore, alias
`harbor`, shared by every Harbor app), so each release installs over the last.
A build without them, any local build included, falls back to the debug key.
