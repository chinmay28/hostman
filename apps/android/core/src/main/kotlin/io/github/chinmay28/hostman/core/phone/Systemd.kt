package io.github.chinmay28.hostman.core.phone

import java.util.Base64

/** One service or timer, as systemd describes it. hostops.Unit. */
data class SystemdUnit(
    val name: String,
    val description: String = "",
    val load: String = "",
    val active: String = "",
    val sub: String = "",
    val fileState: String = "",
    val path: String = "",
    val template: Boolean = false,
    val timer: Boolean = false,
    val triggers: String = "",
    val nextS: Long = 0,
    val lastS: Long = 0,
    val mainPid: Int = 0,
    val memory: Long = 0,
    /** "cgroup", "rss", or "" — see hostops.Unit.MemoryFrom. */
    val memoryFrom: String = "",
    val restarts: Int = 0,
    val sinceS: Long = 0,
    val result: String = "",
    val loadError: String = "",
    val startedBy: List<String> = emptyList(),
)

data class UnitList(val units: List<SystemdUnit>, val asUser: String, val truncated: Boolean)

data class UnitLog(val name: String, val lines: Int, val content: String, val truncated: Boolean, val asUser: String)

/** A host that needs root for what was asked, and does not have passwordless sudo. hostops.ErrNeedsRoot. */
class NeedsRoot(user: String, host: String) :
    Exception("this needs root on the host: $user needs passwordless sudo on $host to do that")

/**
 * Services over SSH: the server's systemd screens (hostops/systemd.go), with
 * its scripts and its parsing. SystemdTest runs the same scripts against the
 * same stand-in systemctl and journalctl the server's tests use.
 */
object Systemd {
    const val MAX_UNITS = 300
    const val MAX_LOG_BYTES = 256 shl 10
    const val MIN_LOG_LINES = 20
    const val MAX_LOG_LINES = 2000
    const val DEFAULT_LOG_LINES = 200

    /** Where an administrator's own unit files live. */
    val unitDirs = listOf("/etc/systemd/system", "/usr/local/lib/systemd/system")
    const val CGROUP_ROOT = "/sys/fs/cgroup"
    const val PROC_DIR = "/proc"

    /** Every verb HostMan asks systemd for; anything else belongs on a terminal. */
    val actions = setOf("start", "stop", "restart", "reload", "enable", "disable")

    private val unitPattern = Regex("""^[A-Za-z0-9_:@][A-Za-z0-9_.:@\\-]{0,238}\.(service|timer)$""")

    /** The command that lists the hand-installed units. */
    fun listCommand(limit: Int = MAX_UNITS, dirs: List<String> = unitDirs): String =
        Shell.elevate(Scripts.units, limit.toString(), *dirs.toTypedArray())

    fun showCommand(unit: String, cgroupRoot: String = CGROUP_ROOT, procDir: String = PROC_DIR): String =
        Shell.elevate(Scripts.unit, cleanUnit(unit), cgroupRoot, procDir)

    fun actionCommand(unit: String, action: String): String {
        val clean = cleanUnit(unit)
        if (action !in actions) throw Invalid("\"$action\" is not something HostMan will ask systemd to do")
        return Shell.elevate(Scripts.unitAction, clean, action)
    }

    fun logCommand(unit: String, lines: Int): String =
        Shell.elevate(Scripts.unitLog, cleanUnit(unit), clampLines(lines).toString(), MAX_LOG_BYTES.toString())

    /** Normalises a unit name: a bare name gets ".service". */
    fun cleanUnit(name: String): String {
        var n = name.trim()
        if (n.isEmpty()) throw Invalid("a service name is required")
        if (!n.contains('.')) n += ".service"
        if (!unitPattern.matches(n)) throw Invalid("\"$n\" is not a systemd service name")
        return n
    }

    fun clampLines(lines: Int): Int = when {
        lines <= 0 -> DEFAULT_LOG_LINES
        lines < MIN_LOG_LINES -> MIN_LOG_LINES
        lines > MAX_LOG_LINES -> MAX_LOG_LINES
        else -> lines
    }

    /**
     * "systemd refused you" rather than "systemd refused": a host without
     * passwordless sudo answers a start with a password prompt nobody sees.
     */
    fun error(res: CommandResult, user: String, host: String, fallback: String): Exception {
        val detail = (res.stderr + res.stdout).lowercase()
        if ("interactive authentication required" in detail || "access denied" in detail || "permission denied" in detail) {
            return NeedsRoot(user, host)
        }
        return IllegalStateException(Shell.lastLine(res.stderr, res.stdout) ?: "$fallback (exit ${res.exitCode})")
    }

    /** Reads a listing or a single unit's description. */
    fun parseUnitList(out: String): UnitList {
        val found = sections(out)
        val clock = HostClock(
            uptime = first(found["uptime"]).toDoubleOrNull() ?: 0.0,
            now = (first(found["now"]).toDoubleOrNull() ?: 0.0).toLong(),
        )
        val units = parseShowBlocks(found["units"].orEmpty(), clock).sortedBy { it.name.lowercase() }
        return UnitList(units, first(found["user"]), !found["truncated"].isNullOrEmpty())
    }

    /** One unit from [Scripts.unit]'s output, with the kernel's figures filled in. */
    fun parseUnit(out: String): SystemdUnit? {
        val unit = parseUnitList(out).units.firstOrNull() ?: return null
        return applyCgroup(unit, sections(out)["cgroup"].orEmpty())
    }

    fun parseUnitLog(out: String, name: String, lines: Int): UnitLog {
        val found = sections(out)
        val raw = try {
            Base64.getDecoder().decode(found["log"].orEmpty().joinToString(""))
        } catch (e: IllegalArgumentException) {
            throw IllegalStateException("the host returned something that is not a log: ${e.message}")
        }
        var body = String(raw, Charsets.UTF_8)
        var truncated = false
        val size = first(found["size"]).toLongOrNull()
        if (size != null && size > raw.size) {
            truncated = true
            val cut = body.indexOf('\n')
            if (cut >= 0) body = body.substring(cut + 1)
        }
        return UnitLog(name, lines, body, truncated, first(found["user"]))
    }

    internal data class HostClock(val uptime: Double, val now: Long)

    /** Splits marker-delimited output, keeping every byte of a line. hostops.sections. */
    internal fun sections(out: String): Map<String, List<String>> {
        val found = LinkedHashMap<String, MutableList<String>>()
        var current = ""
        for (raw in out.removeSuffix("\n").split('\n')) {
            val line = raw.removeSuffix("\r")
            if (line.startsWith("@@")) {
                current = line.removePrefix("@@").trim()
                found[current] = mutableListOf()
                continue
            }
            if (current.isEmpty()) continue
            found.getValue(current).add(line)
        }
        return found
    }

    private fun first(lines: List<String>?): String = lines?.firstOrNull()?.trim().orEmpty()

    internal fun parseShowBlocks(lines: List<String>, clock: HostClock): List<SystemdUnit> {
        val units = ArrayList<SystemdUnit>()
        var props: MutableMap<String, String>? = null
        fun flush() {
            props?.let { p -> unitFromProps(p, clock)?.let(units::add) }
            props = null
        }
        for (line in lines) {
            val eq = line.indexOf('=')
            if (eq < 0) continue
            val key = line.substring(0, eq)
            if (key == "Id") flush()
            val p = props ?: HashMap<String, String>().also { props = it }
            p[key] = line.substring(eq + 1)
        }
        flush()
        return units
    }

    private val startedByOrder = listOf("TriggeredBy", "BoundBy", "RequiredBy", "UpheldBy", "WantedBy")

    internal fun unitFromProps(props: Map<String, String>, clock: HostClock): SystemdUnit? {
        val name = props["Id"]?.trim().orEmpty()
        if (name.isEmpty()) return null
        val active = props["ActiveState"].orEmpty()
        val stamp = if (active == "active" || active == "activating" || active == "reloading") {
            props["ActiveEnterTimestampMonotonic"]
        } else {
            props["InactiveEnterTimestampMonotonic"]
        }
        val timer = name.endsWith(".timer")
        val seen = hashSetOf(name)
        val startedBy = startedByOrder.flatMap { k -> props[k].orEmpty().trim().split(Regex("\\s+")).filter { it.isNotEmpty() } }
            .filter { seen.add(it) }
        return SystemdUnit(
            name = name,
            description = props["Description"].orEmpty(),
            load = props["LoadState"].orEmpty(),
            active = active,
            sub = props["SubState"].orEmpty(),
            fileState = props["UnitFileState"].orEmpty(),
            path = props["FragmentPath"].orEmpty(),
            result = props["Result"].orEmpty(),
            loadError = loadError(props["LoadError"].orEmpty()),
            template = isTemplate(name),
            timer = timer,
            mainPid = mainPid(props),
            restarts = atoi(props["NRestarts"]),
            memory = memoryBytes(props["MemoryCurrent"].orEmpty()),
            startedBy = startedBy,
            sinceS = sinceSeconds(stamp.orEmpty(), clock.uptime),
            triggers = if (timer) props["Unit"].orEmpty().trim() else "",
            nextS = if (timer) nextElapse(props, clock) else 0,
            lastS = if (timer) agoSeconds(props["LastTriggerUSec"].orEmpty(), clock.now) else 0,
        )
    }

    private fun mainPid(props: Map<String, String>): Int {
        val pid = atoi(props["MainPID"])
        if (pid > 0) return pid
        return when (props["ActiveState"]) {
            "active", "activating", "reloading", "deactivating" -> {
                val sub = props["SubState"]
                if (sub != "exited" && sub != "dead") atoi(props["ExecMainPID"]) else 0
            }
            else -> 0
        }
    }

    private fun applyCgroup(u: SystemdUnit, lines: List<String>): SystemdUnit {
        val values = lines.mapNotNull { l -> l.indexOf('=').takeIf { it >= 0 }?.let { l.substring(0, it) to l.substring(it + 1).trim() } }.toMap()
        var unit = u
        if (unit.memory > 0) {
            unit = unit.copy(memoryFrom = "cgroup")
        } else {
            val mem = memoryBytes(values["memory"].orEmpty())
            val from = values["from"]
            if (mem > 0 && (from == "cgroup" || from == "rss")) unit = unit.copy(memory = mem, memoryFrom = from)
        }
        if (unit.mainPid == 0) {
            values["procs"]?.trim()?.split(Regex("\\s+"))?.firstOrNull { it.isNotEmpty() }?.let { unit = unit.copy(mainPid = atoi(it)) }
        }
        return unit
    }

    fun isTemplate(name: String) = name.endsWith("@.service") || name.endsWith("@.timer")

    private fun nextElapse(props: Map<String, String>, clock: HostClock): Long {
        val rt = microSeconds(props["NextElapseUSecRealtime"].orEmpty())
        if (rt > 0 && clock.now > 0) return maxOf(rt - clock.now, 0)
        val mono = microSeconds(props["NextElapseUSecMonotonic"].orEmpty())
        if (mono > 0 && clock.uptime > 0) return maxOf(mono - clock.uptime.toLong(), 0)
        return 0
    }

    private fun agoSeconds(stamp: String, now: Long): Long {
        val at = microSeconds(stamp)
        if (at <= 0 || now <= 0) return 0
        return maxOf(now - at, 0)
    }

    /** systemd's microsecond stamps as whole seconds; "infinity" and unsigned -1 are 0. */
    internal fun microSeconds(value: String): Long {
        val n = value.trim().toULongOrNull() ?: return 0
        if (n > Long.MAX_VALUE.toULong()) return 0
        return n.toLong() / 1_000_000
    }

    internal fun sinceSeconds(stamp: String, uptime: Double): Long {
        val micros = stamp.trim().toLongOrNull() ?: return 0
        if (micros <= 0 || uptime <= 0) return 0
        return maxOf(uptime.toLong() - micros / 1_000_000, 0)
    }

    internal fun memoryBytes(value: String): Long {
        val n = value.trim().toULongOrNull() ?: return 0
        if (n > Long.MAX_VALUE.toULong()) return 0
        return n.toLong()
    }

    private fun atoi(value: String?): Int = value?.trim()?.toIntOrNull() ?: 0

    /** The message out of a D-Bus error: `org.freedesktop.DBus.Error.InvalidArgs "Invalid argument"`. */
    internal fun loadError(value: String): String {
        val v = value.trim()
        if (v.isEmpty()) return ""
        val open = v.indexOf('"')
        if (open >= 0) {
            val quoted = v.substring(open + 1).removeSuffix("\"")
            if (quoted.isNotEmpty()) return quoted
        }
        return v
    }

    /** The systemd health check's command and its verdict. deploy.Checker.checkSystemd. */
    fun isActiveCommand(renderedQuotedUnit: String) = "systemctl is-active -- $renderedQuotedUnit"
}
