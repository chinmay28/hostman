package io.github.chinmay28.hostman.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import io.github.chinmay28.hostman.core.phone.Deploy
import io.github.chinmay28.hostman.core.phone.Display
import io.github.chinmay28.hostman.core.phone.Health
import io.github.chinmay28.hostman.core.phone.Host
import io.github.chinmay28.hostman.core.phone.HostStatus
import io.github.chinmay28.hostman.core.phone.HostValidation
import io.github.chinmay28.hostman.core.phone.Installation
import io.github.chinmay28.hostman.core.phone.Power
import io.github.chinmay28.hostman.core.phone.ProvisionResult
import io.github.chinmay28.hostman.core.phone.Sample
import io.github.chinmay28.hostman.core.phone.TestResult
import io.github.chinmay28.hostman.core.phone.Tone
import io.github.chinmay28.hostman.phone.Wake
import kotlinx.coroutines.launch

private fun now() = System.currentTimeMillis()

/** The dashboard: one card per host, with what is deployed to it. */
@Composable
fun OverviewScreen(model: PhoneModel, nav: NavHostController, shell: Shell) {
    val hosts by model.hosts.collectAsState()
    val installs by model.installations.collectAsState()
    val samples by model.samples.collectAsState()
    val running by model.running.collectAsState()
    val notice = model.phone.notice
    TabPage {
        if (notice != null) item { Banner(notice, Tone.GOOD) }
        if (running.isNotEmpty()) {
            item { SectionTitle("Deploying now") }
            items(running, key = { "r${it.id}" }) { d ->
                HmCard(onClick = { nav.navigate("deployment/${d.id}") }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Title(d.appName)
                            Sub("to ${d.hostName} · ${Display.duration(d.startedAt, now())}")
                        }
                        HmBadge(Display.deploymentBadge(d.status))
                    }
                }
            }
            item { SectionTitle("Hosts") }
        }
        val list = hosts
        when {
            list == null -> item { Empty("Loading…") }
            list.isEmpty() -> item {
                Empty("No hosts yet. Add the machine you want to deploy to.") { Primary("Add a host") { nav.navigate("hosts/new") } }
            }
            else -> items(list, key = { it.id }) { h ->
                HostSummary(h, samples[h.id], installs.filter { it.hostId == h.id }, nav, shell)
            }
        }
    }
}

@Composable
private fun HostSummary(host: Host, sample: Sample?, installs: List<Installation>, nav: NavHostController, shell: Shell) {
    HmCard(onClick = { nav.navigate("host/${host.id}") }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Title(host.name)
                Sub(host.address + (sample?.let { " · " + Display.ago(it.takenAt, now()) } ?: ""), maxLines = 1, mono = true)
            }
            HmBadge(Display.hostBadge(host.status))
        }
        if (sample != null) {
            Meters(sample)
        } else {
            Sub(host.lastError.ifEmpty { "Waiting for the first reading…" }, Modifier.padding(top = 10.dp))
        }
        if (installs.isNotEmpty()) {
            Divider()
            val passing = installs.count { it.healthStatus == Health.PASSING }
            val failing = installs.count { it.healthStatus == Health.FAILING }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Apps", fontSize = 11.sp, color = LocalHm.current.textDim)
                Text(if (passing + failing > 0) "$passing of ${installs.size} healthy" else installs.size.toString(), fontSize = 11.sp, fontFamily = Mono)
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                for (i in installs) {
                    val c = LocalHm.current
                    Box(
                        Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(999.dp)).background(
                            when (i.healthStatus) { Health.PASSING -> c.good; Health.FAILING -> c.bad; else -> c.border },
                        ),
                    )
                }
            }
            for (i in installs.sortedBy { it.healthStatus != Health.FAILING }) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable { nav.navigate("app/${i.appId}") },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val c = LocalHm.current
                    Dot(when (i.healthStatus) { Health.PASSING -> c.good; Health.FAILING -> c.bad; else -> c.textDim })
                    Column(Modifier.weight(1f)) {
                        Text(i.appName + InstallVersion(i), fontSize = 14.sp, maxLines = 1)
                        if (i.healthStatus == Health.FAILING) Sub(i.healthDetail, maxLines = 1)
                    }
                    val url = io.github.chinmay28.hostman.core.phone.InstallFacts.url(i)
                    if (url.isNotEmpty()) TextButton(onClick = { shell.openUrl(url) }) { Text("Open") }
                }
            }
        }
    }
}

@Suppress("FunctionName")
private fun InstallVersion(i: Installation) = io.github.chinmay28.hostman.core.phone.InstallFacts.version(i).let { if (it.isEmpty()) "" else "  $it" }

/** CPU, memory and the main disk: the three bars a host is read by. */
@Composable
fun Meters(s: Sample) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Meter("CPU", s.cpuPct, "${Math.round(s.cpuPct)}%", Modifier.weight(1f))
        val mem = Display.percent(s.memUsed, s.memTotal)
        Meter("Memory", mem, "${Math.round(mem)}%", Modifier.weight(1f))
        val disk = Display.primaryDisk(s.disks)
        if (disk != null) {
            Meter("Disk ${disk.mount}", Display.percent(disk.usedBytes, disk.totalBytes), Display.bytes(disk.totalBytes - disk.usedBytes) + " free", Modifier.weight(1f))
        } else {
            Meter("Disk", 0.0, "—", Modifier.weight(1f))
        }
    }
}

@Composable
fun HostsScreen(model: PhoneModel, nav: NavHostController) {
    val hosts by model.hosts.collectAsState()
    val installs by model.installations.collectAsState()
    TabPage {
        val list = hosts
        when {
            list == null -> item { Empty("Loading…") }
            list.isEmpty() -> item { Empty("No hosts yet.") { Primary("Add a host") { nav.navigate("hosts/new") } } }
            else -> items(list, key = { it.id }) { h ->
                HmCard(onClick = { nav.navigate("host/${h.id}") }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Title(h.name)
                            Sub("${h.username}@${h.address}" + (if (h.port != 22) ":${h.port}" else ""), maxLines = 1, mono = true)
                            val n = installs.count { it.hostId == h.id }
                            Sub((if (h.os.isNotEmpty()) Display.osName(h.os) + " · " else "") + "$n app${if (n == 1) "" else "s"}", maxLines = 1)
                        }
                        HmBadge(Display.hostBadge(h.status))
                    }
                }
            }
        }
    }
}

@Composable
fun HostDetailScreen(model: PhoneModel, nav: NavHostController, id: Long) {
    val host by model.host(id).collectAsState(initial = null)
    val samples by model.samples.collectAsState()
    val installs by model.installations.collectAsState()
    val deployments by model.deploymentsForHost(id).collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<TestResult?>(null) }
    var settingUp by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var confirmPower by remember { mutableStateOf<Power.Choice?>(null) }
    var removing by remember { mutableStateOf(false) }
    val h = host ?: run {
        Page("Host", nav) { item { Empty("Loading…") } }
        return
    }
    Page(h.name, nav, action = { TextButton(onClick = { nav.navigate("host/$id/edit") }) { Text("Edit") } }) {
        error?.let { item { Banner(it, Tone.BAD) } }
        notice?.let { item { Banner(it, Tone.WARN) } }
        item {
            HmCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Title("${h.username}@${h.address}" + (if (h.port != 22) ":${h.port}" else ""), mono = true)
                        Sub((h.os.ifEmpty { "Not yet identified" }.let(Display::osName)) + " · seen " + Display.ago(h.lastSeenAt, now()))
                    }
                    HmBadge(Display.hostBadge(h.status))
                }
                if (h.status != HostStatus.ONLINE && h.lastError.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Banner(h.lastError, Tone.BAD)
                }
                if (h.status == HostStatus.ONLINE && !h.sudoOk) {
                    Spacer(Modifier.height(12.dp))
                    Banner(
                        "Passwordless sudo isn't set up for ${h.username}. Deployments that need root will fail — set up access with the host's password, or run the command in Settings.",
                        Tone.WARN,
                    )
                }
                Actions {
                    Secondary(if (testing) "Testing…" else "Test connection", enabled = !testing) {
                        testing = true
                        scope.launch {
                            model.io { hosts.test(store.host(id)!!) }.onSuccess { result = it }.onFailure { error = it.message }
                            testing = false
                        }
                    }
                    if (h.status != HostStatus.ONLINE || !h.sudoOk) Primary("Set up access") { settingUp = true }
                }
            }
        }
        samples[id]?.let { s ->
            item { SectionTitle("Right now") }
            item {
                HmCard {
                    Meters(s)
                    Divider()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Sub("Uptime ${Display.uptime(s.uptimeS)} · load ${"%.2f".format(s.load1)}")
                        s.tempC?.let { Sub("%.1f °C".format(it)) }
                    }
                    for (d in s.disks.drop(1)) {
                        Spacer(Modifier.height(8.dp))
                        Meter(d.mount, Display.percent(d.usedBytes, d.totalBytes), Display.bytes(d.totalBytes - d.usedBytes) + " free")
                    }
                    if (s.swapTotal > 0) {
                        Spacer(Modifier.height(8.dp))
                        Meter("Swap", Display.percent(s.swapUsed, s.swapTotal), Display.bytes(s.swapUsed))
                    }
                }
            }
        }
        item { SectionTitle("Power") }
        item {
            HmCard {
                val wake = Power.wakeChoice(h)
                if (wake.offered) {
                    Sub(wake.unavailable ?: "Not answering? Send it a wake-on-LAN packet from this phone.")
                    Actions {
                        Primary("Wake", enabled = wake.unavailable == null) {
                            scope.launch {
                                model.io { Wake.send(h.wakeMac) }.onSuccess { notice = wake.done }.onFailure { error = it.message }
                            }
                        }
                    }
                } else {
                    Sub("Restart the machine, or send it down for the night.")
                    Actions {
                        for (c in Power.choices(h)) Secondary(c.label, enabled = c.unavailable == null) { confirmPower = c }
                    }
                }
            }
        }
        item { SectionTitle("Manage") }
        item {
            HmCard(onClick = { nav.navigate("host/$id/services") }) {
                Title("Services")
                Sub("The systemd services and timers installed here by hand: status, start, stop, restart, logs.")
            }
        }
        val here = installs.filter { it.hostId == id }
        if (here.isNotEmpty()) {
            item { SectionTitle("Apps here") }
            items(here, key = { "i${it.id}" }) { i ->
                HmCard(onClick = { nav.navigate("app/${i.appId}") }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Title(i.appName)
                            Sub(Display.installLine(i, now()), maxLines = 1)
                        }
                        HmBadge(Display.healthBadge(i.healthStatus))
                    }
                }
            }
        }
        item { SectionTitle("Details") }
        item {
            HmCard {
                Detail("Hostname", h.hostname.ifEmpty { "—" })
                Detail("Kernel", h.kernel.ifEmpty { "—" })
                Detail("Architecture", h.arch.ifEmpty { "—" })
                Detail("Passwordless sudo", if (h.sudoOk) "Yes" else "No", mono = false)
                Detail("Host key", io.github.chinmay28.hostman.core.phone.SshKey.fingerprintOf(h.hostKey).ifEmpty { "not yet seen" })
                if (h.wakeMac.isNotEmpty()) Detail("Wired card", h.wakeMac)
            }
        }
        if (deployments.isNotEmpty()) {
            item { SectionTitle("Deployments here") }
            items(deployments, key = { "d${it.id}" }) { d ->
                HmCard(onClick = { nav.navigate("deployment/${d.id}") }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Title(d.appName + if (d.kind == Deploy.UNINSTALL) " (uninstall)" else "")
                            Sub(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(d.startedAt))
                        }
                        HmBadge(Display.deploymentBadge(d.status))
                    }
                }
            }
        }
        item {
            Spacer(Modifier.height(16.dp))
            Secondary("Remove this host", danger = true) { removing = true }
        }
    }

    result?.let { r ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { result = null },
            title = { Text(if (r.ok) "Connection works" else "Could not connect") },
            text = {
                Column {
                    if (r.ok) {
                        Text("${r.hostname} · ${Display.osName(r.os)} · ${r.arch}", fontFamily = Mono, fontSize = 13.sp)
                        Text(if (r.sudoOk) "Passwordless sudo works." else "No passwordless sudo.", Modifier.padding(top = 8.dp))
                    } else {
                        Text(r.error, color = LocalHm.current.bad)
                    }
                    for (hint in r.hints) Text("• $hint", Modifier.padding(top = 8.dp), fontSize = 14.sp)
                }
            },
            confirmButton = { TextButton(onClick = { result = null }) { Text("OK") } },
        )
    }
    if (settingUp) SetUpAccess(model, h) { settingUp = false }
    confirmPower?.let { c ->
        Confirm(c.confirmTitle, c.confirmBody, c.label, danger = true, onDismiss = { confirmPower = null }) {
            scope.launch {
                model.io {
                    val armed = ops.power(h, c.action)
                    val text = Power.done(c, h, armed)
                    store.changeHost(h.id) { it.sentDown(text, System.currentTimeMillis()) }
                    text
                }.onSuccess { notice = it }.onFailure { error = it.message }
            }
        }
    }
    if (removing) {
        Confirm(
            "Remove ${h.name}?", "HostMan on this phone will forget this host, what it deployed there and its readings. The machine is left alone.", "Remove",
            danger = true, onDismiss = { removing = false },
        ) {
            scope.launch {
                model.io { store.deleteHost(id) }
                nav.popBackStack()
            }
        }
    }
}

/** Set up access: the host's password, once, to authorize the phone's key and grant sudo. */
@Composable
fun SetUpAccess(model: PhoneModel, h: Host, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ProvisionResult?>(null) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text("Set up access to ${h.name}") },
        text = {
            Column {
                val r = result
                if (r == null) {
                    Text(
                        "Sign in once with ${h.username}'s password. HostMan authorizes this phone's key and sets up passwordless sudo, then checks the key alone works. The password is used for that one connection and kept nowhere.",
                        fontSize = 14.sp,
                    )
                    OutlinedTextField(
                        password, { password = it }, label = { Text("Password for ${h.username}") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    )
                } else {
                    for (s in r.steps) {
                        Row(Modifier.padding(vertical = 3.dp)) {
                            Text(if (s.ok) "✓" else "✗", color = if (s.ok) LocalHm.current.good else LocalHm.current.bad, modifier = Modifier.width(22.dp))
                            Column {
                                Text(s.name, fontSize = 14.sp)
                                if (s.detail.isNotEmpty()) Sub(s.detail)
                            }
                        }
                    }
                    for (hint in r.hints) Text("• $hint", Modifier.padding(top = 8.dp), fontSize = 14.sp)
                }
            }
        },
        confirmButton = {
            if (result == null) {
                TextButton(enabled = !busy && password.isNotBlank(), onClick = {
                    busy = true
                    scope.launch {
                        model.io { hosts.provision(store.host(h.id)!!, password) }
                            .onSuccess { result = it }
                            .onFailure { result = ProvisionResult(error = it.message.orEmpty(), steps = listOf(io.github.chinmay28.hostman.core.phone.ProvisionStep("Set up", false, it.message.orEmpty()))) }
                        password = ""
                        busy = false
                    }
                }) { Text(if (busy) "Setting up…" else "Set up") }
            } else {
                TextButton(onClick = onDone) { Text("Done") }
            }
        },
        dismissButton = { if (result == null && !busy) TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

/** Add or edit a host; a password on a new host sets up access straight away, as the web form does. */
@Composable
fun HostFormScreen(model: PhoneModel, nav: NavHostController, id: Long?) {
    val existing by (if (id != null) model.host(id) else kotlinx.coroutines.flow.flowOf(null)).collectAsState(initial = null)
    var loaded by remember { mutableStateOf(id == null) }
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("22") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var provisioned by remember { mutableStateOf<ProvisionResult?>(null) }
    val scope = rememberCoroutineScope()
    if (!loaded) existing?.let { h -> name = h.name; address = h.address; port = h.port.toString(); user = h.username; loaded = true }

    Page(if (id == null) "Add a host" else "Edit host", nav) {
        error?.let { item { Banner(it, Tone.BAD) } }
        provisioned?.let { r -> item { Banner(if (r.ok) "Set up: " + r.steps.joinToString(" · ") { it.name } else r.error + " " + r.hints.joinToString(" "), if (r.ok) Tone.GOOD else Tone.WARN) } }
        item {
            HmCard {
                Field("Name", name, "nakedpi") { name = it }
                Field("Address", address, "nakedpi.local or 192.168.2.123", KeyboardType.Uri) { address = it }
                Field("SSH port", port, "22", KeyboardType.Number) { port = it }
                Field("SSH user", user, "pi") { user = it }
                if (id == null) {
                    OutlinedTextField(
                        password, { password = it }, label = { Text("Password (optional)") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    )
                    Sub("Give the user's password and HostMan signs in once to authorize this phone's key and set up passwordless sudo. Leave it empty to do that yourself with the commands in Settings.")
                }
                Actions {
                    Primary(if (busy) "Saving…" else "Save", enabled = !busy) {
                        busy = true
                        error = null
                        scope.launch {
                            val r = model.io {
                                val h = HostValidation.normalize(
                                    (existing ?: Host(name = "", address = "", username = "")).copy(
                                        name = name, address = address, port = port.trim().toIntOrNull() ?: -1, username = user,
                                    ),
                                )
                                val addressChanged = existing != null && (existing!!.address != h.address || existing!!.port != h.port)
                                val saved = if (id == null) store.createHost(h) else h.copy(hostKey = if (addressChanged) "" else h.hostKey).also { store.updateHost(it) }
                                val prov = if (password.isNotBlank()) hosts.provision(saved, password) else null
                                if (prov == null) runCatching { hosts.probe(store.host(saved.id)!!) }
                                saved to prov
                            }
                            password = ""
                            busy = false
                            r.onSuccess { (saved, prov) ->
                                if (prov != null && !prov.ok) {
                                    provisioned = prov
                                } else {
                                    nav.popBackStack()
                                    if (id == null) nav.navigate("host/${saved.id}")
                                }
                            }.onFailure { error = it.message }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Field(label: String, value: String, hint: String = "", type: KeyboardType = KeyboardType.Text, mono: Boolean = false, lines: Int = 1, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange,
        label = { Text(label) },
        placeholder = { if (hint.isNotEmpty()) Text(hint) },
        singleLine = lines == 1,
        minLines = lines,
        keyboardOptions = KeyboardOptions(keyboardType = type),
        textStyle = androidx.compose.ui.text.TextStyle(fontFamily = if (mono) Mono else null, fontSize = if (mono) 13.sp else 16.sp),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    )
}
