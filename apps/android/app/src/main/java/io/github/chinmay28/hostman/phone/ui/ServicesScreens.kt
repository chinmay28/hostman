package io.github.chinmay28.hostman.phone.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import io.github.chinmay28.hostman.core.phone.Badge
import io.github.chinmay28.hostman.core.phone.Display
import io.github.chinmay28.hostman.core.phone.SystemdUnit
import io.github.chinmay28.hostman.core.phone.Tone
import io.github.chinmay28.hostman.core.phone.UnitList
import io.github.chinmay28.hostman.core.phone.UnitLog
import kotlinx.coroutines.launch

/**
 * Every service and timer someone installed on the host by hand. Each of these
 * screens is an SSH session, so they refresh when asked and not on a timer, as
 * the web's do.
 */
@Composable
fun ServicesScreen(model: PhoneModel, nav: NavHostController, hostId: Long) {
    val host by model.host(hostId).collectAsState(initial = null)
    var list by remember { mutableStateOf<UnitList?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf(Display.UnitFilter.ALL) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(tick) {
        error = null
        model.io { ops.units(store.host(hostId)!!) }.onSuccess { list = it }.onFailure { error = it.message }
    }
    Page("Services", nav, action = { TextButton(onClick = { tick++ }) { Text("Refresh") } }) {
        error?.let { item { Banner(it, Tone.BAD) } }
        val l = list
        if (l == null && error == null) item { HmCard { Sub("Asking ${host?.name ?: "the host"} what it runs…") } }
        if (l != null) {
            val units = l.units
            item {
                HmCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Title(Display.tally(units))
                            val failed = units.count { it.active == "failed" }
                            val running = units.count { it.active == "active" }
                            Sub(if (failed > 0) "$failed of them failed" else "$running running, ${units.size - running - failed} stopped")
                        }
                        HmBadge(Badge("as ${l.asUser.ifEmpty { "unknown" }}", if (l.asUser == "root") Tone.ACCENT else Tone.NEUTRAL))
                    }
                    if (units.isNotEmpty()) {
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (f in Display.UnitFilter.entries) {
                                FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text("${f.label} ${units.count { Display.inFilter(it, f) }}") })
                            }
                        }
                    }
                    if (l.truncated) Sub("This host has more unit files than HostMan lists; the first ${units.size} are shown.", Modifier.padding(top = 8.dp))
                }
            }
            if (units.isEmpty()) item { Empty("Nothing installed here by hand yet: no unit files in /etc/systemd/system or /usr/local/lib/systemd/system.") }
            val shown = units.filter { Display.inFilter(it, filter) }.sortedBy { it.active != "failed" }
            items(shown, key = { it.name }) { u ->
                HmCard(onClick = { nav.navigate("host/$hostId/service?name=${android.net.Uri.encode(u.name)}") }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Title(Display.serviceName(u.name), mono = true)
                            Sub(Display.summarize(u), maxLines = 1)
                        }
                        HmBadge(Display.serviceBadge(u))
                    }
                }
            }
        }
    }
}

@Composable
fun ServiceScreen(model: PhoneModel, nav: NavHostController, hostId: Long, name: String) {
    var unit by remember { mutableStateOf<SystemdUnit?>(null) }
    var log by remember { mutableStateOf<UnitLog?>(null) }
    var lines by remember { mutableIntStateOf(50) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(tick) {
        model.io { ops.unit(store.host(hostId)!!, name) }.onSuccess { unit = it }.onFailure { error = it.message }
    }
    LaunchedEffect(tick, lines) {
        model.io { ops.log(store.host(hostId)!!, name, lines) }.onSuccess { log = it }.onFailure { error = it.message }
    }
    fun act(action: String) {
        busy = action
        error = null
        scope.launch {
            model.io { ops.act(store.host(hostId)!!, name, action) }.onFailure { error = it.message }
            busy = null
            tick++
        }
    }
    Page(Display.serviceName(name), nav, action = { TextButton(onClick = { tick++ }) { Text("Refresh") } }) {
        error?.let { item { Banner(it, Tone.BAD) } }
        val u = unit
        if (u == null) {
            item { HmCard { Sub("Asking the host about $name…") } }
        } else {
            item {
                HmCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Title(u.name, mono = true)
                            Sub(u.description.ifEmpty { u.name })
                        }
                        HmBadge(Display.serviceBadge(u))
                    }
                    Display.bootBadge(u)?.let { Row(Modifier.padding(top = 8.dp)) { HmBadge(it) } }
                    if (u.loadError.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Banner(u.loadError, Tone.BAD)
                    }
                    if (u.active == "failed" && u.result.isNotEmpty() && u.result != "success") {
                        Spacer(Modifier.height(8.dp))
                        Banner("It last stopped with: ${u.result}", Tone.BAD)
                    }
                    if (!u.template) {
                        Actions {
                            val running = u.active == "active" || u.active == "activating" || u.active == "reloading"
                            if (!running) Primary(if (busy == "start") "Starting…" else "Start", enabled = busy == null) { act("start") }
                            if (running) Secondary(if (busy == "stop") "Stopping…" else "Stop", enabled = busy == null) { act("stop") }
                            Secondary(if (busy == "restart") "Restarting…" else "Restart", enabled = busy == null) { act("restart") }
                            if (running && !u.timer) Secondary(if (busy == "reload") "Reloading…" else "Reload", enabled = busy == null) { act("reload") }
                        }
                    }
                    if (u.fileState == "enabled" || u.fileState == "disabled") {
                        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Start at boot")
                                Sub(if (u.fileState == "enabled") "Comes back after a reboot." else "Stays off after a reboot until started.")
                            }
                            Switch(checked = u.fileState == "enabled", enabled = busy == null, onCheckedChange = { act(if (it) "enable" else "disable") })
                        }
                    }
                }
            }
            item {
                HmCard {
                    if (u.timer) {
                        Detail("Starts", u.triggers.ifEmpty { "—" })
                        Detail("Next", Display.schedule(u), mono = false)
                        Detail("Last ran", if (u.lastS > 0) Display.uptime(u.lastS) + " ago" else "not since boot", mono = false)
                    } else {
                        Detail(if (u.active == "active") "Up for" else "For", if (u.sinceS > 0) Display.uptime(u.sinceS) else "—")
                        Detail("Memory", if (u.memory > 0) Display.bytes(u.memory) + if (u.memoryFrom == "rss") " (approx.)" else "" else "—")
                        Detail("PID", if (u.mainPid > 0) u.mainPid.toString() else if (u.active == "active" && u.sub == "exited") "none: it ran and exited" else "—")
                        Detail("Restarts", u.restarts.toString())
                    }
                    if (u.startedBy.isNotEmpty()) Detail("Started by", u.startedBy.joinToString(", "))
                    if (u.path.isNotEmpty()) Detail("Unit file", u.path)
                }
            }
        }
        item { SectionTitle("Log") }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                for (n in listOf(50, 200, 1000)) FilterChip(selected = lines == n, onClick = { lines = n }, label = { Text("$n lines") })
            }
        }
        item {
            val l = log
            if (l == null) Sub("Reading the journal…") else {
                if (l.truncated) Sub("The start of this log was cut to fit.", Modifier.padding(bottom = 6.dp))
                LogView(l.content.ifEmpty { "(nothing logged)" })
            }
        }
    }
}
