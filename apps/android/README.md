# HostMan for Android — how it is built

The app (`apps/android`) is two things under one first screen, SAND Vault's
two cards: **Connect to a server**, HostMan's own web interface in a web view in
front of a HostMan on another machine (thin client), and **Run on this phone**,
HostMan as a native Kotlin app with its own data and SSH key and no server or
web view at all. Using it is in the [guide](../../docs/android.md).

```
 ┌──────────────────────────── the phone ───────────────────────────────────┐
 │ SetupActivity (two cards) ── ConfigStore: mode + server address          │
 │      │ remote                               │ on this phone              │
 │      ▼                                      ▼                            │
 │ MainActivity                          NativeActivity (Compose)           │
 │  mode strip ⇄ switch                   header chip ⇄ switch              │
 │  WebView ── the server's page          phone/ui: Overview Hosts Apps     │
 │   hostman-bridge.js ⇄ PageBridge                Settings …               │
 │   DeploymentService (polls the server)  PhoneModel ── Room (phone/data)  │
 │      │                                  NativeDeployService (runs it)    │
 │      │                                  core/phone: HostService, Deployer│
 │      │                                   HostOps, HealthChecker, JschSsh │
 └──────┼─────────────────────────────────────────┼─────────────────────────┘
        ▼                                         ▼
  http://nakedpi.local:8899                hosts, over SSH from the phone
```

## Two modes, one switch

`core/AppConfig` keeps the mode and the server's address side by side, and
`core/ModeSwitch` decides every switch: to the phone always applies; to a
server applies when an address is set, else nothing is saved and the address
screen (`SetupActivity` with `EXTRA_ADDRESS_ONLY`) comes up, saving the server
mode only with a good address — Back leaves the phone mode as it was. The same
decision serves the strip above the web view, the native header's chip and menu,
both Settings screens and the launcher's dynamic shortcut (`ModeSwitcher`,
`SwitchModeActivity`). Neither mode's data is touched by a switch: the phone's
database is its own file (`hostman-phone.db`), the address stays in
preferences. `MainActivity` stays the launcher activity, so pinned icons keep
working, and hands over to `NativeActivity` when the phone mode is chosen.

## Run on this phone

**Why native, not the server on the phone.** Earlier versions packaged the Go
server as `libhostman.so` and ran it under a foreground service, with a
supervisor, a DNS watcher, a PIN only the app knew and the web view signing
itself in. All of that is gone: no server process, no loopback port for every
other app to reach, no Go in the build. What the phone mode needs from the
server — command rendering, the probe, the systemd screens, provisioning,
health checks — is small, deterministic and already tested there, so it is
ported, and held to the server by tests.

**`:core/phone` is the server, in Kotlin** (plain JVM, no Android):

| Kotlin | Server |
|---|---|
| `Templates` (render, quoting, health targets, prelude) | `deploy/command.go`, `target.go` |
| `AppValidation`, `HostValidation` | `api/apps.go`, `api/hosts.go` normalize |
| `InstallFacts` (ports, version, Open link) | `deploy/ports.go`, `version.go`, `url.go` |
| `Probe` (facts + sample), `WakeOnLan` | `metrics/collect.go`, `wol` |
| `Systemd` (list, show, act, log, errors) | `hostops/systemd.go` |
| `Power` (reboot/shutdown/sleep, arm wake, the card's words) | `hostops/power.go`, `apps/web/src/lib/power.ts` |
| `HostService` (pinning, probe, test, provision) | `hosts/service.go`, `provision.go` |
| `Deployer`, `DeployLog`, `HealthChecker` | `deploy/runner.go`, `health.go` |
| `Host.online/failed/sentDown` | `store.MarkHostOnline/Failed/SentDown` |
| `SshKey` (ed25519, OpenSSH PEM, fingerprint) | `sshx/keys.go` |
| `Display` (badges, bytes, ago, summaries) | `apps/web/src/lib/format.ts`, `components/status.tsx` |
| `Transfer` (export file, server lists) | the API's JSON shapes |

**Kept in step by tests.** The shell scripts are not rewritten: they are the
server's constants, copied byte for byte into `core/src/main/resources/…/scripts`,
and `ScriptsTest` reads each Go constant out of `server/internal` (resolving
`+` and named constants) and fails on any difference — fix the server, copy the
constant. `SystemdTest`, `HostServiceTest` and `PowerTest` run those scripts
through a real `/bin/sh` against the same stand-in `systemctl` and `journalctl`
the Go tests use; `TemplatesTest`, `InstallFactsTest`, `ProbeTest` and the rest
are the Go tests' cases, one for one. Constants the phone shares with the server
(unit directories, limits, the wake-on-LAN port and repeats) are checked against
the Go source the same way.

**SSH is JSch** (`com.github.mwiede:jsch`, BSD; bundled JZlib BSD and jBCrypt
ISC), with Ed25519 and Curve25519 from Bouncy Castle (`bcprov-jdk18on`, MIT),
because Android has neither before API 33 — `JschSsh` points JSch at its
Bouncy Castle implementations, so a minSdk 29 phone and a JVM behave alike, with
no desugaring. It lives in `:core` and is plain Java, so `JschSshTest` drives
it against a real `sshd` on the build machine (skipped where there is none):
commands, stdin, streaming, cancel, trust on first use, a changed key, an ECDSA
key the Go server pinned (its type is asked for first), an unauthorized key,
the probe on a real Linux host and a deployment end to end. No pseudo-terminal,
as the server.

**The key** (`KeyVault`) is made on the phone (`SshKey.generate`), kept as the
OpenSSH PEM the server keeps, encrypted with AES-256-GCM under a key held in the
Android Keystore, in `files/phone/ssh_key.enc`. Nothing exports it.
`LegacyImport` adopts the old on-phone server's key, once, with its hosts and
apps, if that database is there.

**Storage is Room** (`phone/data`): `hosts`, `apps`, `installations`,
`deployments` and the latest `samples`, with the server's column names, unique
names and cascades. `RoomPhoneStore` implements the core's `PhoneStore`, which
tests replace with `MemoryStore`. The schema is exported to `app/schemas`.

**Portability.** `core/phone/Transfer` writes and reads `hostman-export` v1:
the server's API shapes for hosts, apps and installations (by name) in one
object, plus each host's pinned key. `ServerTransfer` reads the same three
lists from a server's API (signing in with its PIN through `core/SessionLogin`)
and adds the phone's hosts and apps to one with `POST /api/hosts` and
`/api/apps`. The format is in the guide.

**Deployments** run in `NativeDeployService`, a `specialUse` foreground service
that holds the SSH session after the screen is left, saves the log to Room as it
streams (the deployment screen follows the database), shows the last line in the
notification through `core/DeploymentSnapshot`, takes **Cancel**, and gives the
health check its minute to see the app come up. A process killed mid-deployment
marks it interrupted at the next start.

**The UI** (`phone/ui`) is Compose and Material 3 in the web client's tokens
(`Theme.kt` is `styles.css`'s `:root` and its dark twin), monospace where the
web sets monospace, the web's screens and words. `PhoneModel` exposes Room flows
and runs actions off the main thread; while a screen is up it probes every host
and checks every installation once a minute. Nothing runs with the app closed.

**Not in the phone app yet**, listed in its Settings and in the guide: port
forwards, shell, files, adding or deleting services, cron, boot history, sleep
schedules, torrents, VirtualBox, Ollama, Claude Code, metrics history and
processes, background monitoring, self-update. Each is an SSH job the server
does well and the phone could do later; a partial screen is worse than none.

## Connect to a server

The web UI already does everything, and is built for a phone, so the thin client
shows the server's page and adds only what a web view lacks — and the one thing
the web cannot do: report on a deployment after the person has left.

- **Deployments in a notification** (`DeploymentService`,
  `core/DeploymentWatch`). The deployment page calls
  `window.hostmanApp.watchDeployment(id, title)` for a running deployment
  (`apps/web/src/lib/nativeApp.ts`, nothing in a browser). A foreground service
  polls `GET /api/deployments/{id}` every 3 s with the web view's cookies, shows
  the last line of output, and posts how it ended. An unreachable server is
  retried every 10 s for ten minutes — a self-update restarts HostMan half way —
  before it gives up. It watches; it never runs or stops anything.
- **Find on this network** (`LanDiscovery`, `core/DiscoveryProtocol`, the Go
  responder in [`server/internal/discovery`](../../server/internal/discovery)):
  a UDP broadcast, answered with port, name and version, only from private
  addresses. `DiscoveryProtocolTest` checks the constants against the Go source.
- **Downloads and the share sheet** (the bridge, `Downloads`, `Sharing`,
  `SaveToDownloadsActivity`), ported whole from SAND Vault.
- **The mode strip** above the page: where HostMan is and the switch.
- **The developer badge** on the setup screen and in the native header, flashed
  full screen natively (`DevFlash`, `core/DevFlashCurve` — the web's keyframes,
  checked against `styles.css` by a test).

`core/NavigationPolicy` keeps only the origin's pages (and `blob:`/`data:`) in
the web view; other `http(s)` goes to the phone's browser; `intent:` is
sanitised as Chrome does; `javascript:`, `file:`, `content:` and `ws:` are
refused. `assets/hostman-bridge.js` and the `HostManAndroid` object are given to
the origin alone; messages are `core/Bridge.kt` (`hello`, `settings`, `watch`,
and the chunked file transfer whose limits `core/Transfers.kt` enforces),
tested page-side against the real script in `apps/web/src/lib/bridge.test.ts`.

## Code layout

```
apps/android/
├── core/   plain Kotlin, JVM-tested, no Android:
│           AppConfig, ModeSwitch, Origin, NavigationPolicy, SessionLogin,
│           DeploymentWatch, Bridge, Transfers, FileNames, AcceptTypes,
│           DiscoveryProtocol, DevFlashCurve
│           phone/  the native mode's domain: Model, Store (+ MemoryStore),
│                   Shell, Scripts (+ resources/…/scripts), Templates, Apps,
│                   Probe, Systemd, Power, Hosts, Deployer, SshKey, JschSsh,
│                   Transfer, Display
└── app/    the Android shell around it:
            MainActivity, PageBridge + assets/hostman-bridge.js,
            DeploymentService, Downloads, Sharing, SaveToDownloadsActivity,
            SetupActivity, SettingsActivity, ModeSwitcher, DevFlash,
            LanDiscovery, ConfigStore
            phone/  NativeActivity, NativeDeployService, Phone, KeyVault,
                    LegacyImport, ServerTransfer, Wake,
                    data/ (Room), ui/ (Compose)
```

```sh
./gradlew --no-daemon --max-workers=2 -PcoreOnly :core:test   # no Android SDK needed
./gradlew --no-daemon --max-workers=2 :app:lintDebug :app:assembleRelease
make android                                                   # from the repo root, version-stamped
```

The build needs a JDK 17+ and the Android SDK; no Go, no Node. The icons are cut
from `art/hostman-logo.png` by `make icons`
([tools/icongen](../../tools/icongen/README.md)). The version is the
repository's: `-PappVersionName`/`-PappVersionCode` (the commit count) from
`scripts/version.mjs`, `dev`/`1` unstamped. Releases are signed with one fixed
key, read from the `ANDROID_KEYSTORE_BASE64` and `ANDROID_KEYSTORE_PASSWORD`
repository secrets (a PKCS12 keystore, alias `harbor`, shared by every Harbor
app), so each release installs over the last. A build without them, any local
build included, falls back to the debug key.
