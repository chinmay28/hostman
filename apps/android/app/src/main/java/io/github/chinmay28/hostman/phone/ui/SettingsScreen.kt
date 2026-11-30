package io.github.chinmay28.hostman.phone.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chinmay28.hostman.BuildConfig
import io.github.chinmay28.hostman.R
import io.github.chinmay28.hostman.core.Origin
import io.github.chinmay28.hostman.core.phone.HostService
import io.github.chinmay28.hostman.core.phone.SshKey
import io.github.chinmay28.hostman.core.phone.Tone
import io.github.chinmay28.hostman.core.phone.Transfer
import io.github.chinmay28.hostman.phone.ServerTransfer
import kotlinx.coroutines.launch

/** What the phone app does not do yet: said here, in the docs, and nowhere as a half-working screen. */
val NOT_YET = listOf(
    "Port forwarding — there is no HostMan machine to listen on; the phone itself is the client",
    "Shell (a terminal on the host)",
    "Files: browse, edit, copy, move, send between hosts",
    "Adding and deleting services (start, stop, restart, logs and boot are here)",
    "Cron",
    "Boot history and why a host last went down",
    "Sleep schedules (sleep and wake now are here)",
    "Torrents, VirtualBox machines, Ollama models",
    "Claude Code sessions and Remote Control",
    "Metrics history and what is using the CPU — the phone keeps the latest reading only",
    "Checking on hosts and apps while the app is closed",
    "Updating HostMan itself (the app updates from its APK)",
)

@Composable
fun SettingsScreen(model: PhoneModel, shell: Shell) {
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf<SshKey?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<Pair<String, Tone>?>(null) }
    var rotating by remember { mutableStateOf(false) }
    var server by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tick) { model.io { vault.key() }.onSuccess { key = it } }

    TabPage {
        message?.let { (m, t) -> item { Banner(m, t) } }
        item { SectionTitle("Where HostMan runs") }
        item {
            HmCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Title("On this phone")
                        Sub("Hosts, apps and this phone's SSH key are kept here, in the app. Nothing listens for connections; the phone reaches your hosts over SSH.")
                    }
                }
                Actions { Primary(shell.switchLabel) { shell.switchMode() } }
                Sub("Switching keeps everything here as it is, and the server's address as it was.", Modifier.padding(top = 8.dp))
            }
        }

        item { SectionTitle("SSH key") }
        item {
            HmCard {
                val k = key
                if (k == null) {
                    Sub("Making this phone's key…")
                } else {
                    Sub("Hosts let HostMan in with this key. It was made on this phone and its private half never leaves it.")
                    Copyable(k.authorizedKey)
                    Sub(k.fingerprint, mono = true)
                    Actions { Secondary("Make a new key", danger = true) { rotating = true } }
                }
            }
        }
        key?.let { k ->
            item { SectionTitle("Setting a host up by hand") }
            item {
                HmCard {
                    Sub("Set up access does this with the host's password. Without one — password logins off — run these on the host, signed in as the user HostMan will connect as:")
                    val (trust, sudo) = HostService.manualCommands(k.authorizedKey)
                    Text("1. Trust this phone's key", fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                    Copyable(trust)
                    Text("2. Allow unattended installs", fontSize = 14.sp)
                    Copyable(sudo)
                }
            }
        }

        item { SectionTitle("Your data") }
        item {
            HmCard {
                Sub("An export holds your hosts, apps and what is installed where, in the server's own API shapes — never this phone's private key, logs or readings.")
                Actions {
                    Secondary("Export to a file") {
                        scope.launch {
                            model.io { Transfer.write(Transfer.bundleOf(store), System.currentTimeMillis()) }
                                .onSuccess { shell.saveFile("hostman-export.json", it) }
                                .onFailure { message = it.message.orEmpty() to Tone.BAD }
                        }
                    }
                    Secondary("Import a file") {
                        shell.openFile { text ->
                            scope.launch {
                                model.io { Transfer.importInto(store, Transfer.read(text), System.currentTimeMillis()) }
                                    .onSuccess { r -> message = (r.summary + r.problems.joinToString("") { "\n• $it" }) to (if (r.problems.isEmpty()) Tone.GOOD else Tone.WARN) }
                                    .onFailure { message = it.message.orEmpty() to Tone.BAD }
                            }
                        }
                    }
                }
                Actions {
                    Secondary("Import from a server") { server = "import" }
                    Secondary("Copy to a server") { server = "send" }
                }
            }
        }

        item { SectionTitle("About") }
        item {
            HmCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Title("HostMan")
                        Sub("Version ${BuildConfig.VERSION_NAME}", mono = true)
                    }
                    Image(
                        painterResource(R.drawable.dev_badge), contentDescription = "Show the developer badge",
                        modifier = Modifier.size(36.dp).clip(CircleShape).background(LocalHm.current.text).clickable { shell.devFlash() },
                    )
                }
                Text("Not in the phone app yet", fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                for (n in NOT_YET) Sub("• $n", Modifier.padding(vertical = 1.dp))
                Sub("All of it is in HostMan's server, which this app opens when you switch to a server.", Modifier.padding(top = 6.dp))
            }
        }
    }

    if (rotating) {
        Confirm(
            "Make a new SSH key?",
            "Every host will refuse this phone until it has the new public key. Set up access again on each, or add the new key by hand.",
            "Make a new key", danger = true, onDismiss = { rotating = false },
        ) {
            scope.launch { model.io { vault.rotate() }.onSuccess { key = it; message = "A new key was made. Hosts need it before HostMan can reach them again." to Tone.WARN } }
        }
    }
    server?.let { mode -> ServerDialog(model, shell, mode, onResult = { message = it }) { server = null } }
}

/** Asks which server (the thin client's address by default) and its PIN, then moves the data. */
@Composable
private fun ServerDialog(model: PhoneModel, shell: Shell, mode: String, onResult: (Pair<String, Tone>) -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf(shell.serverAddress) }
    var pin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text(if (mode == "import") "Import from a server" else "Copy to a server") },
        text = {
            Column {
                Text(
                    if (mode == "import") {
                        "Adds the server's hosts and apps, and what is installed where, to this phone. Anything already here keeps its settings. The server's SSH key stays on the server: each host needs this phone's key too (Set up access)."
                    } else {
                        "Adds this phone's hosts and apps to the server, skipping names it already has. The server trusts hosts with its own key, so set up access there as well."
                    },
                    fontSize = 14.sp,
                )
                OutlinedTextField(address, { address = it }, label = { Text("Server address") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                OutlinedTextField(
                    pin, { pin = it }, label = { Text("PIN, if it has one") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                error?.let { Text(it, color = LocalHm.current.bad, modifier = Modifier.padding(top = 8.dp)) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                val origin = Origin.parse(address).getOrElse { error = it.message; return@TextButton }
                busy = true
                scope.launch {
                    model.io {
                        val t = ServerTransfer(origin, pin)
                        if (mode == "import") {
                            val r = Transfer.importInto(store, t.fetch(), System.currentTimeMillis())
                            (r.summary + r.problems.joinToString("") { "\n• $it" }) to Tone.GOOD
                        } else {
                            val (added, skipped) = t.send(Transfer.bundleOf(store))
                            ("Added $added to ${origin}." + skipped.joinToString("") { "\n• $it" }) to (if (skipped.isEmpty()) Tone.GOOD else Tone.WARN)
                        }
                    }.onSuccess { onResult(it); onDone() }.onFailure { error = it.message; busy = false }
                }
            }) { Text(if (busy) "Working…" else if (mode == "import") "Import" else "Copy") }
        },
        dismissButton = { if (!busy) TextButton(onClick = onDone) { Text("Cancel") } },
    )
}
