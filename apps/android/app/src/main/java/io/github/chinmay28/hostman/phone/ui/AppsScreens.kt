package io.github.chinmay28.hostman.phone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import io.github.chinmay28.hostman.core.phone.App
import io.github.chinmay28.hostman.core.phone.AppValidation
import io.github.chinmay28.hostman.core.phone.Deploy
import io.github.chinmay28.hostman.core.phone.Display
import io.github.chinmay28.hostman.core.phone.Health
import io.github.chinmay28.hostman.core.phone.InstallFacts
import io.github.chinmay28.hostman.core.phone.Installation
import io.github.chinmay28.hostman.core.phone.Param
import io.github.chinmay28.hostman.core.phone.Templates
import io.github.chinmay28.hostman.core.phone.Tone
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

private fun now() = System.currentTimeMillis()

@Composable
fun AppsScreen(model: PhoneModel, nav: NavHostController, shell: Shell) {
    val apps by model.apps.collectAsState()
    val installs by model.installations.collectAsState()
    TabPage {
        val list = apps
        when {
            list == null -> item { Empty("Loading…") }
            list.isEmpty() -> item {
                Empty("No apps yet. An app is a name and the one-line command that installs it.") { Primary("Add an app") { nav.navigate("apps/new") } }
            }
            else -> items(list, key = { it.id }) { a ->
                val here = installs.filter { it.appId == a.id }
                HmCard(onClick = { nav.navigate("app/${a.id}") }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Title(a.name)
                            Sub(
                                when (here.size) {
                                    0 -> a.description.ifEmpty { "Not deployed yet" }
                                    1 -> Display.installLine(here[0], now())
                                    else -> "On ${here.size} hosts"
                                },
                                maxLines = 1,
                            )
                        }
                        val url = if (here.size == 1) InstallFacts.url(here[0]) else ""
                        if (url.isNotEmpty()) TextButton(onClick = { shell.openUrl(url) }) { Text("Open") }
                        here.firstOrNull { it.healthStatus == Health.FAILING }?.let { HmBadge(Display.healthBadge(Health.FAILING)) }
                    }
                }
            }
        }
    }
}

@Composable
fun AppDetailScreen(model: PhoneModel, nav: NavHostController, shell: Shell, id: Long) {
    val app by model.app(id).collectAsState(initial = null)
    val installs by model.installations.collectAsState()
    val deployments by model.deploymentsForApp(id).collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var forgetting by remember { mutableStateOf<Installation?>(null) }
    var uninstalling by remember { mutableStateOf<Installation?>(null) }
    var deleting by remember { mutableStateOf(false) }
    val a = app ?: run {
        Page("App", nav) { item { Empty("Loading…") } }
        return
    }
    val here = installs.filter { it.appId == id }
    Page(a.name, nav, action = { TextButton(onClick = { nav.navigate("app/$id/edit") }) { Text("Edit") } }) {
        error?.let { item { Banner(it, Tone.BAD) } }
        item {
            HmCard {
                if (a.description.isNotEmpty()) Text(a.description, Modifier.padding(bottom = 8.dp))
                Sub("Install command")
                Text(a.installCommand, fontFamily = Mono, fontSize = 12.5.sp, modifier = Modifier.padding(vertical = 4.dp))
                if (a.healthType != Health.NONE) Sub("Health check: ${a.healthType} ${a.healthTarget}", mono = true)
                Actions { Primary("Deploy") { nav.navigate("app/$id/deploy") } }
            }
        }
        if (here.isNotEmpty()) item { SectionTitle("Installed on") }
        items(here, key = { "i${it.id}" }) { i ->
            HmCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Title(i.hostName)
                        Sub(Display.installLine(i, now()), maxLines = 2)
                    }
                    HmBadge(Display.healthBadge(i.healthStatus))
                }
                if (i.healthStatus == Health.FAILING && i.healthDetail.isNotEmpty()) Sub(i.healthDetail, Modifier.padding(top = 6.dp))
                Actions {
                    Primary("Redeploy") { nav.navigate("app/$id/deploy?host=${i.hostId}") }
                    val url = InstallFacts.url(i)
                    if (url.isNotEmpty()) Secondary("Open") { shell.openUrl(url) }
                    if (a.healthType != Health.NONE) Secondary("Check now") {
                        scope.launch { model.io { health.checkAndRecord(store.installation(i.id)!!) }.onFailure { error = it.message } }
                    }
                    if (a.uninstallCommand.isNotBlank()) Secondary("Uninstall", danger = true) { uninstalling = i }
                    Secondary("Forget") { forgetting = i }
                }
            }
        }
        if (deployments.isNotEmpty()) {
            item { SectionTitle("Deployments") }
            items(deployments, key = { "d${it.id}" }) { d ->
                HmCard(onClick = { nav.navigate("deployment/${d.id}") }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Title(d.hostName + if (d.kind == Deploy.UNINSTALL) " (uninstall)" else "")
                            Sub(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(d.startedAt) + if (d.finishedAt != null) " · " + Display.duration(d.startedAt, d.finishedAt!!) else "")
                        }
                        HmBadge(Display.deploymentBadge(d.status))
                    }
                }
            }
        }
        item {
            Spacer(Modifier.height(16.dp))
            Secondary("Delete this app", danger = true) { deleting = true }
        }
    }
    forgetting?.let { i ->
        Confirm(
            "Forget ${a.name} on ${i.hostName}?",
            "HostMan stops listing it there and stops checking on it. Nothing on the host is touched — use this for an app removed by hand, or a host that is not coming back.",
            "Forget", onDismiss = { forgetting = null },
        ) { scope.launch { model.io { store.forgetInstallation(i.appId, i.hostId) } } }
    }
    uninstalling?.let { i ->
        Confirm(
            "Uninstall ${a.name} from ${i.hostName}?",
            "This runs the app's uninstall command on the host, with the parameters its install was given:\n\n" +
                runCatching { Templates.buildUninstallCommand(a, model.hosts.value.orEmpty().first { it.id == i.hostId }, i.params).first }.getOrElse { it.message.orEmpty() },
            "Uninstall", danger = true, onDismiss = { uninstalling = null },
        ) {
            scope.launch {
                model.io { deployer.startUninstall(store.installation(i.id)!!) }
                    .onSuccess { shell.runDeployment(it.id); nav.navigate("deployment/${it.id}") }
                    .onFailure { error = it.message }
            }
        }
    }
    if (deleting) {
        val on = here.joinToString(", ") { it.hostName }
        Confirm(
            "Delete ${a.name}?",
            "HostMan forgets the app and its history." + if (on.isNotEmpty()) " It keeps running on $on: after this there is nothing left here to remove it with." else "",
            "Delete", danger = true, onDismiss = { deleting = false },
        ) {
            scope.launch {
                model.io { store.deleteApp(id) }
                nav.popBackStack()
            }
        }
    }
}

/** Pick a host, fill in the parameters, see the exact command, deploy. Redeploy is this, prefilled. */
@Composable
fun DeployScreen(model: PhoneModel, nav: NavHostController, shell: Shell, appId: Long, hostId: Long) {
    val app by model.app(appId).collectAsState(initial = null)
    val hosts by model.hosts.collectAsState()
    val installs by model.installations.collectAsState()
    var chosen by remember { mutableStateOf(hostId) }
    val values = remember { mutableStateMapOf<String, String>() }
    var filledFor by remember { mutableStateOf(-1L) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val a = app ?: run {
        Page("Deploy", nav) { item { Empty("Loading…") } }
        return
    }
    val list = hosts.orEmpty()
    if (chosen == 0L && list.size == 1) chosen = list[0].id
    // A redeploy reopens the parameters that host was given last time.
    if (filledFor != chosen) {
        values.clear()
        val last = installs.firstOrNull { it.appId == appId && it.hostId == chosen }?.params.orEmpty()
        for (p in a.params) values[p.name] = last[p.name] ?: p.default
        filledFor = chosen
    }
    val host = list.firstOrNull { it.id == chosen }
    val preview = host?.let { runCatching { Templates.buildCommand(a, it, values.toMap()).first } }
    Page("Deploy ${a.name}", nav) {
        error?.let { item { Banner(it, Tone.BAD) } }
        item { SectionTitle("To") }
        item {
            if (list.isEmpty()) {
                Empty("Add a host first.") { Primary("Add a host") { nav.navigate("hosts/new") } }
            } else {
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (h in list) FilterChip(selected = chosen == h.id, onClick = { chosen = h.id }, label = { Text(h.name) })
                }
            }
        }
        if (a.params.isNotEmpty()) {
            item { SectionTitle("Parameters") }
            item {
                HmCard {
                    for (p in a.params) {
                        Field(p.label + if (p.required) " *" else "", values[p.name].orEmpty(), p.default, mono = true) { values[p.name] = it }
                        if (p.help.isNotEmpty()) Sub(p.help, Modifier.padding(bottom = 8.dp))
                    }
                }
            }
        }
        if (preview != null) {
            item { SectionTitle("Will run on ${host.name}") }
            item {
                preview.fold(
                    onSuccess = { LogView("$ $it") },
                    onFailure = { Banner(it.message.orEmpty(), Tone.WARN) },
                )
            }
        }
        item {
            Actions {
                Primary(if (busy) "Starting…" else "Deploy", enabled = !busy && host != null && preview?.isSuccess == true) {
                    busy = true
                    scope.launch {
                        model.io { deployer.start(Deploy.INSTALL, appId, chosen, values.toMap()) }
                            .onSuccess {
                                shell.runDeployment(it.id)
                                nav.popBackStack()
                                nav.navigate("deployment/${it.id}")
                            }
                            .onFailure { error = it.message; busy = false }
                    }
                }
            }
        }
    }
}

@Composable
fun AppFormScreen(model: PhoneModel, nav: NavHostController, id: Long?) {
    val existing by (if (id != null) model.app(id) else flowOf(null)).collectAsState(initial = null)
    var loaded by remember { mutableStateOf(id == null) }
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var install by remember { mutableStateOf("") }
    var uninstall by remember { mutableStateOf("") }
    var healthType by remember { mutableStateOf(Health.NONE) }
    var healthTarget by remember { mutableStateOf("") }
    val params = remember { mutableStateListOf<Param>() }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    if (!loaded) existing?.let { a ->
        name = a.name; description = a.description; install = a.installCommand; uninstall = a.uninstallCommand
        healthType = a.healthType; healthTarget = a.healthTarget; params.clear(); params.addAll(a.params); loaded = true
    }
    Page(if (id == null) "Add an app" else "Edit app", nav) {
        error?.let { item { Banner(it, Tone.BAD) } }
        item {
            HmCard {
                Field("Name", name, "CountRoster") { name = it }
                Field("Description", description) { description = it }
                Field("Install command", install, "curl -fsSL https://…/quickstart.sh | sudo bash", KeyboardType.Uri, mono = true, lines = 3) { install = it }
                Sub("Write {{name}} where a parameter goes, without quotes: values are quoted for you. {{host}}, {{hostname}} and {{user}} are always there.", Modifier.padding(bottom = 8.dp))
                Field("Uninstall command (optional)", uninstall, "… | sudo bash -s -- --uninstall", KeyboardType.Uri, mono = true, lines = 2) { uninstall = it }
            }
        }
        item { SectionTitle("Parameters") }
        itemsIndexed(params) { i, p ->
            HmCard {
                Field("Name", p.name, "port", mono = true) { params[i] = p.copy(name = it) }
                Field("Label", p.label, "Port") { params[i] = p.copy(label = it) }
                Field("Default", p.default, mono = true) { params[i] = p.copy(default = it) }
                Field("Help", p.help) { params[i] = p.copy(help = it) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(p.required, { params[i] = p.copy(required = it) })
                    Text("Required", Modifier.weight(1f))
                    TextButton(onClick = { params.removeAt(i) }) { Text("Remove", color = LocalHm.current.bad) }
                }
            }
        }
        item { Secondary("Add a parameter") { params.add(Param("")) } }
        item { SectionTitle("Health check") }
        item {
            HmCard {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((t, label) in listOf(Health.NONE to "None", Health.HTTP to "HTTP URL", Health.SYSTEMD to "systemd unit")) {
                        FilterChip(selected = healthType == t, onClick = { healthType = t }, label = { Text(label) })
                    }
                }
                if (healthType == Health.HTTP) Field("URL", healthTarget, "http://{HOST}:8787/", KeyboardType.Uri, mono = true) { healthTarget = it }
                if (healthType == Health.SYSTEMD) Field("Unit", healthTarget, "countroster.service", mono = true) { healthTarget = it }
                Sub("{HOST} is whichever machine is being checked, in one pair of braces and any case.")
            }
        }
        item {
            Actions {
                Primary("Save") {
                    scope.launch {
                        model.io {
                            val a = AppValidation.normalize(
                                (existing ?: App(name = "", installCommand = "")).copy(
                                    name = name, description = description, installCommand = install, uninstallCommand = uninstall,
                                    params = params.toList(), healthType = healthType, healthTarget = healthTarget,
                                ),
                            )
                            if (id == null) store.createApp(a) else a.also { store.updateApp(it) }
                        }.onSuccess { saved ->
                            nav.popBackStack()
                            if (id == null) nav.navigate("app/${saved.id}")
                        }.onFailure { error = it.message }
                    }
                }
            }
        }
    }
}

@Composable
fun DeploymentScreen(model: PhoneModel, nav: NavHostController, shell: Shell, id: Long) {
    val dep by model.deployment(id).collectAsState(initial = null)
    val d = dep ?: run {
        Page("Deployment", nav) { item { Empty("Loading…") } }
        return
    }
    Page(d.appName, nav, action = {
        if (d.status == Deploy.RUNNING) TextButton(onClick = { shell.cancelDeployment(id) }) { Text("Cancel", color = LocalHm.current.bad) }
    }) {
        item {
            HmCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Title((if (d.kind == Deploy.UNINSTALL) "from " else "to ") + d.hostName)
                        Sub(Display.duration(d.startedAt, d.finishedAt ?: now()) + if (d.exitCode != null) " · exit ${d.exitCode}" else "")
                    }
                    HmBadge(Display.deploymentBadge(d.status))
                }
                if (d.error.isNotEmpty() && d.status != Deploy.CANCELED) Sub(d.error, Modifier.padding(top = 6.dp))
                if (d.status == Deploy.SUCCEEDED && d.kind == Deploy.INSTALL) {
                    Actions { Secondary("Deploy again") { nav.navigate("app/${d.appId}/deploy?host=${d.hostId}") } }
                }
            }
        }
        item { LogView(d.log.ifEmpty { "Connecting…" }) }
        item { Spacer(Modifier.height(24.dp)) }
    }
}
