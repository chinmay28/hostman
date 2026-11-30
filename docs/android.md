# HostMan on Android

The HostMan app puts HostMan on an Android phone. It works one of two ways, and
switching between them is one tap from the main screen of either:

| Mode | What runs where | Use it when |
|---|---|---|
| **Connect to a server** (thin client) | HostMan runs on another machine — usually the Raspberry Pi the [installer](../README.md#install) put it on. The phone opens its web interface, as a browser would. | You already run HostMan, and want it on your phone. This is the usual way, and the whole of HostMan. |
| **Run on this phone** (native) | HostMan is an app of its own on the phone: its own hosts, apps and SSH key, kept in the app, reaching your hosts over SSH from the phone. No server, nothing listening. | You have no always-on machine to run HostMan on, or want a HostMan in your pocket that does not depend on one. |

How it is built is in [apps/android/README.md](../apps/android/README.md).

## Install the app

Every [release](https://github.com/chinmay28/hostman/releases) attaches it as
`hostman.apk`, and the latest is always at:

```
https://github.com/chinmay28/hostman/releases/latest/download/hostman.apk
```

Open that address on the phone, download the APK, and open it. Android asks once
to let your browser install apps; allow it. A newer release installs over the
old one, keeping your settings and the phone's hosts, apps and key. It needs
Android 10 or newer, on any processor.

## The first screen

The app asks where your HostMan is: two cards, **Connect to a server** and
**Run on this phone**, and **Continue** once one is chosen. The app's version is
under it; the developer badge is at the bottom (tap it).

- **Connect to a server.** Type its address — `nakedpi.local`,
  `192.168.2.123`, or `https://hostman.example.com` — or tap **Find on this
  network**, which lists every HostMan that answers on your Wi-Fi. An address
  with no `http://` or `https://` means `http://` on HostMan's own port, 8899.
  The search needs a HostMan from the same release as the app or later (it
  answers on UDP port 8900; `-discovery-port 0` turns that off); an older one is
  still reachable by typing its address.
- **Run on this phone.** The native app opens on its Overview, with no hosts
  yet. Add one by address, with the SSH user's password once so HostMan can
  authorize the phone's key — or by running the two commands its Settings shows.

The choice is remembered: later launches go straight to it.

## Switching

Switching is instant and loses nothing: each mode keeps its own state — the
phone's hosts, apps and key; the server's address — and a switch never deletes
or moves either.

- **From the server's page:** the thin strip above it says which server you are
  on (`● nakedpi.local:8899`); **Run on this phone** beside it switches.
- **From the phone app:** the chip in the header says **On this phone**; it and
  the **⋮** menu offer **Use a server (http://nakedpi.local:8899)**. Settings has
  the same button under *Where HostMan runs*.
- **From the home screen:** long-press the icon for **Switch to server** or
  **Switch to phone**.
- **In the app settings** (⚙ on the strip, HostMan's own *⚙ App settings*, or
  a long press on the icon): *Run on this phone*.

If no server has been named yet, switching to one opens the address screen; a
good address switches, and **Back** leaves you on the phone exactly as you were.

## Run on this phone

It is HostMan's web interface, rebuilt natively: the same four tabs — Overview,
Hosts, Apps, Settings — the same cards, badges, colours (light and dark with the
phone) and words, and the same rules, because they are the server's own code
ported to the app and checked against it.

**What it does**

- **Hosts.** Add by name, address, port and user. With the user's password, it
  signs in once, authorizes the phone's key, writes `/etc/sudoers.d/hostman`
  and reconnects with the key alone to prove it — *Set up access* repeats that
  on a host later. **Test connection** says which part is missing. The host's
  SSH key is pinned at first contact; a changed one is refused loudly.
- **Status and metrics.** Every host is probed when the app opens and once a
  minute while it is open: CPU, memory, disks, swap, load, uptime and
  temperature, plus hostname, OS, kernel and sudo. The phone keeps the latest
  reading of each.
- **Apps.** A name and its one-line install command, with `{{name}}`
  parameters (quoted for you), an optional uninstall command and a health check
  (`http://{HOST}:8787/` or `countroster.service`). Checked when saved, with the
  server's messages.
- **Deploying.** Pick a host, see the parameters and the exact command, deploy:
  the log streams live, and a deployment keeps running — and reporting in a
  notification with its latest line, then how it ended — after you leave the
  app. **Redeploy** reopens it with the parameters used last; **Uninstall** runs
  the uninstall command; **Forget** drops the record and leaves the host alone.
  Each card says `On nakedpi · v1.4.0 · port 8787`, with **Open** for its page.
- **Health.** After a deploy and every minute while the app is open.
- **Services.** The systemd services and timers installed on a host by hand,
  with the same filters; each one's state, memory, PID, restarts, what starts
  it, **Start/Stop/Restart/Reload**, *Start at boot*, and its journal at 50, 200
  or 1000 lines.
- **Power.** Reboot, shut down or sleep a host (wake-on-LAN armed first), and
  **Wake** one that is down — the packet goes from the phone, so the host must
  be on the same network as the phone.

**Not in the phone app yet.** Port forwarding (there is no HostMan machine to
listen on), the shell, files, adding or deleting services, cron, boot history,
sleep schedules, torrents, VirtualBox, Ollama, Claude Code, metrics history and
the busiest processes, anything while the app is closed, and updating HostMan
itself. All of it is in the server; switch to one for it. The app's own Settings
lists the same.

**The SSH key** is made on the phone, as a server makes its own: an ed25519
pair whose private half is stored encrypted with a key held in the Android
Keystore. Settings shows the public half (copy it), its fingerprint, and the two
commands for setting a host up by hand; **Make a new key** replaces it, after
which every host needs the new one. The private key is never exported.

**Your data** is in the app's private storage, which Android's backups leave
out. **Uninstalling the app deletes it**, so export first. Settings → *Your
data*:

- **Export to a file / Import a file.** A JSON file of your hosts (with their
  pinned keys), apps and what is installed where:

  ```json
  {"format": "hostman-export", "version": 1, "exportedAt": "2026-11-30T12:00:00Z",
   "hosts": [{"name": "nakedpi", "address": "nakedpi.local", "port": 22,
              "username": "pi", "hostKey": "ssh-ed25519 AAAA…", "wakeMac": ""}],
   "apps": [{"name": "CountRoster", "description": "", "installCommand": "curl … | sudo bash",
             "uninstallCommand": "", "params": [{"name": "port", "label": "Port",
             "default": "8787", "help": "", "required": false}],
             "healthType": "http", "healthTarget": "http://{HOST}:8787/"}],
   "installations": [{"appName": "CountRoster", "hostName": "nakedpi", "params": {"port": "8787"}}]}
  ```

  The three lists are the server's own API shapes (`GET /api/hosts`,
  `/api/apps`, `/api/installations`), so a file put together from those three
  responses imports too. An import adds what is missing and never overwrites:
  a host or app whose name is already here is left as it is.
- **Import from a server / Copy to a server.** The same, straight from or to a
  HostMan server's API (the thin client's address by default, with its PIN if
  it has one). Copying adds the phone's hosts and apps the server lacks;
  installations come from deployments there. The server and the phone each
  have their own SSH key, so a host moved either way needs *Set up access* once
  on the other side.

**Upgrading from the full-stack mode.** Earlier versions ran HostMan's server on
the phone. The first time the native app opens after the upgrade, it brings that
server's hosts, apps, installations **and SSH key** across, so every host goes
on trusting the phone; the old database is read, not changed.

## Connect to a server

The app shows the server's own web interface, so everything the browser does,
the app does: hosts, apps and deployments with their logs, shells, services,
files, cron, port forwards, Claude Code. What the app adds:

- **Following a deployment.** Open a running deployment and the app puts it in a
  notification: what is being deployed where, and the last line it printed.
  When it ends the notification says how — *Deployed CountRoster to nakedpi*, or
  *… failed* with the reason; tap it for the log. The deployment runs on the
  server; **Stop following** stops the watching, not the deployment. If HostMan
  goes quiet — updating itself restarts it half way through — the app keeps
  asking for ten minutes. *Follow deployments in a notification* in the app's
  settings turns it off.
- **A PIN** set on the server (`HOSTMAN_PIN`) is asked for by the page, as in a
  browser, once per sign-in.
- **Other sites** — an app's own page, a forwarded port, Claude Code's sign-in —
  open in the phone's browser. HostMan's own pages stay in the app.
- **Uploading** in the file browser opens Android's file picker; pick several
  files at once.
- **Shells** are HostMan's own web terminal, as in a browser.

## App settings

Behind ⚙ on the strip above the server's page, HostMan's own *⚙ App settings*
(Settings, under *This app*), and a long press on the app's icon.

| Setting | What it does |
|---|---|
| Run on this phone | On: the native app. Off: the server below. Each keeps its own data. |
| Server address, Find servers | Which HostMan the thin client opens. |
| Follow deployments in a notification | See above (the phone app always shows its own deployments). |
