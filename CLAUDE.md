# Working in this repository

## The version comes from the commit

The version is `vYEAR.MONTH.PATCH`. YEAR.MONTH is the month of HEAD's committer
date, in the committer's own timezone, and PATCH is the commit count
(`git rev-list --count HEAD`); `scripts/version.mjs` is the one place it is
assembled, and `server/internal/version` receives it at link time as `Patch`
and `Date`. There is nothing to bump: the line moves by itself with the first
commit of a new month, and a rebuild of an old commit still reports what it
shipped as. Never take the version from the build clock in a build that has a
commit to ask, and never write one by hand — not in source, not in a test (an
asserted literal would change with every commit).

Every build stamps both values through the script — `make`, the installer, the
release workflow and the Android app's Gradle build — so the binary, the PWA
and the APK always agree. A shallow clone reports patch 0 on purpose (the count
would be a plausible lie); anything that builds a release needs the whole
commit graph (`fetch-depth: 0`, `--filter=blob:none`).

`make version` prints the version this tree would build as.

A release is cut by a `## vYEAR.MONTH.PATCH` section in `CHANGELOG.md` naming
the commit's own version (see `.github/workflows/release.yml`). Describe work
under `## Unreleased` at the top; the maintainer renames it when releasing.

## The Android app

`apps/android` is two modes under one first screen; `apps/android/README.md`
says how and why. **Connect to a server** is HostMan's web UI in a web view.
**Run on this phone** is HostMan as a native Kotlin/Compose app — no server
process and no web view on the phone (the Go server is no longer built into the
APK). Rules that keep it working:

- **Decisions live in `:core`** (plain Kotlin, JVM-tested, no Android
  imports); `:app` is platform glue. `./gradlew --no-daemon --max-workers=2
  -PcoreOnly :core:test` needs no SDK.
- **The native mode is the one place HostMan's logic runs outside the
  server**, and it is a port, not a second design: `core/phone` carries the
  server's command rendering, validation, probe parsing, systemd screens,
  power, provisioning, health checks and deploy runner, each with the Go
  tests' cases as JUnit tests. The shell scripts it runs on hosts are the
  server's constants copied byte for byte into
  `core/src/main/resources/…/phone/scripts`, and `ScriptsTest` fails when one
  differs from its Go constant — **a change to one of those scripts, or to the
  rules ported beside it, is made on both sides in the same commit.** The
  README's table maps each Kotlin file to its Go source.
- **Switching modes never touches the other mode's data**: `core/ModeSwitch`
  decides every switch (main screens, settings, launcher shortcut), the phone's
  data is its own Room file, and the server's address is kept while on the
  phone. The phone's SSH key is Keystore-wrapped and never exported.
- **Server-side additions for the phone stay additive.** `internal/discovery`
  (the thin client's network search) and the flags and variables the old
  full-stack mode used (`-managed-by`, `-forward-bind`, `-discovery-port`,
  `-name`, `HOSTMAN_DNS_FILE`/`HOSTMAN_DNS`/`HOSTMAN_TZ` in `internal/hostenv`)
  are inert at their defaults except the network-search answer (on unless
  `-discovery-port 0`); the discovery constants and the session cookie name
  are checked against the Go source by `:core` tests.

The page's hooks into the app go through `apps/web/src/lib/nativeApp.ts`,
feature-detected on `window.hostmanApp`, and must do nothing in a browser.
Icons come from `art/hostman-logo.png` via `make icons`; `make icons-check`
fails on drift.
