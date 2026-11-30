package io.github.chinmay28.hostman.core.phone

import kotlin.math.roundToLong

/** A badge's colour, as the web's .badge classes name them. */
enum class Tone { GOOD, WARN, BAD, NEUTRAL, ACCENT }

data class Badge(val text: String, val tone: Tone, val dot: Boolean = false, val pulse: Boolean = false)

/**
 * The words and numbers on the screens, as the web client writes them
 * (apps/web/src/lib/format.ts and components/status.tsx), so the two read the
 * same. DisplayTest holds their cases.
 */
object Display {
    fun bytes(n: Long): String {
        if (n <= 0) return "0 B"
        val units = listOf("B", "KB", "MB", "GB", "TB")
        var v = n.toDouble()
        var u = 0
        while (v >= 1024 && u < units.size - 1) {
            v /= 1024
            u++
        }
        val shown = if (v >= 100 || u == 0) Math.round(v).toString() else "%.1f".format(java.util.Locale.ROOT, v)
        return "$shown ${units[u]}"
    }

    fun percent(used: Long, total: Long): Double = if (total == 0L) 0.0 else (used.toDouble() / total * 100).coerceIn(0.0, 100.0)

    /** "" for a calm bar, else "warn" at 75% and "bad" at 90%. */
    fun severity(pct: Double): Tone? = when {
        pct >= 90 -> Tone.BAD
        pct >= 75 -> Tone.WARN
        else -> null
    }

    fun uptime(seconds: Long): String {
        if (seconds <= 0) return "—"
        val d = seconds / 86400
        val h = seconds % 86400 / 3600
        val m = seconds % 3600 / 60
        return when {
            d > 0 -> "${d}d ${h}h"
            h > 0 -> "${h}h ${m}m"
            else -> "${m}m"
        }
    }

    fun duration(fromMs: Long, toMs: Long): String {
        val s = maxOf(0, ((toMs - fromMs) / 1000.0).roundToLong())
        if (s < 60) return "${s}s"
        val m = s / 60
        if (m < 60) return "${m}m ${s % 60}s"
        return "${m / 60}h ${m % 60}m"
    }

    fun ago(atMs: Long?, nowMs: Long): String {
        if (atMs == null) return "never"
        val s = ((nowMs - atMs) / 1000.0).roundToLong()
        if (s < 45) return "just now"
        if (s < 90) return "a minute ago"
        val m = (s / 60.0).roundToLong()
        if (m < 60) return "$m min ago"
        val h = (m / 60.0).roundToLong()
        if (h < 24) return "${h}h ago"
        val d = (h / 24.0).roundToLong()
        return "${d}d ago"
    }

    fun osName(os: String) = os.replace(" GNU/Linux", "")

    fun serviceName(unit: String) = unit.removeSuffix(".service")

    /** The disk a one-disk card means: root, else the largest real one. lib/disk.ts. */
    fun primaryDisk(disks: List<Disk>): Disk? {
        val real = disks.filter { d -> d.totalBytes > 0 && listOf("/proc", "/sys", "/dev", "/run").none { d.mount == it || d.mount.startsWith("$it/") } }
        return real.firstOrNull { it.mount == "/" } ?: real.maxByOrNull { it.totalBytes }
    }

    fun hostBadge(status: String) = when (status) {
        HostStatus.ONLINE -> Badge("Online", Tone.GOOD, dot = true)
        HostStatus.OFFLINE -> Badge("Offline", Tone.BAD, dot = true)
        HostStatus.ERROR -> Badge("Needs attention", Tone.BAD, dot = true)
        else -> Badge("Not checked", Tone.NEUTRAL, dot = true)
    }

    fun healthBadge(status: String) = when (status) {
        Health.PASSING -> Badge("Healthy", Tone.GOOD)
        Health.FAILING -> Badge("Not responding", Tone.BAD)
        Health.UNCHECKED -> Badge("No health check", Tone.NEUTRAL)
        else -> Badge("Unknown", Tone.NEUTRAL)
    }

    fun deploymentBadge(status: String) = when (status) {
        Deploy.RUNNING -> Badge("Running", Tone.ACCENT, dot = true, pulse = true)
        Deploy.SUCCEEDED -> Badge("Succeeded", Tone.GOOD)
        Deploy.FAILED -> Badge("Failed", Tone.BAD)
        Deploy.CANCELED -> Badge("Canceled", Tone.WARN)
        else -> Badge("Interrupted", Tone.WARN)
    }

    fun serviceBadge(u: SystemdUnit) = when (u.active) {
        "active" -> when {
            u.timer -> Badge("Waiting", Tone.GOOD, dot = true)
            u.sub == "exited" -> Badge("Finished", Tone.NEUTRAL, dot = true)
            else -> Badge("Running", Tone.GOOD, dot = true)
        }
        "failed" -> Badge("Failed", Tone.BAD, dot = true)
        "activating" -> Badge("Starting", Tone.ACCENT, dot = true, pulse = true)
        "deactivating" -> Badge("Stopping", Tone.WARN, dot = true, pulse = true)
        "reloading" -> Badge("Reloading", Tone.ACCENT, dot = true, pulse = true)
        else -> Badge("Stopped", Tone.NEUTRAL, dot = true)
    }

    fun bootBadge(u: SystemdUnit): Badge? = when (u.fileState) {
        "enabled" -> Badge("Starts at boot", Tone.ACCENT)
        "enabled-runtime" -> Badge("Until reboot", Tone.WARN)
        "disabled" -> Badge("Manual start", Tone.NEUTRAL)
        "static" -> Badge(
            if (u.startedBy.size == 1) "Started by ${serviceName(u.startedBy[0])}" else "Started by another unit",
            Tone.NEUTRAL,
        )
        "masked" -> Badge("Masked", Tone.WARN)
        else -> null
    }

    /** The Services screen's filter chips. */
    enum class UnitFilter(val label: String) { ALL("All"), FAILED("Failed"), RUNNING("Running"), STOPPED("Stopped") }

    fun inFilter(u: SystemdUnit, f: UnitFilter) = when (f) {
        UnitFilter.RUNNING -> u.active == "active"
        UnitFilter.FAILED -> u.active == "failed"
        UnitFilter.STOPPED -> u.active != "active" && u.active != "failed"
        UnitFilter.ALL -> true
    }

    fun tally(units: List<SystemdUnit>): String {
        val timers = units.count { it.timer }
        val services = units.size - timers
        val parts = ArrayList<String>()
        if (services > 0 || timers == 0) parts += "$services service${if (services == 1) "" else "s"}"
        if (timers > 0) parts += "$timers timer${if (timers == 1) "" else "s"}"
        return parts.joinToString(" · ")
    }

    /** A service row's subtitle: what it is, and how long it has been that way. */
    fun summarize(u: SystemdUnit): String {
        val parts = ArrayList<String>()
        if (u.description.isNotEmpty() && u.description != u.name) parts += u.description
        when {
            u.template -> parts += "template"
            u.load == "not-found" -> parts += "no unit file"
            u.load == "masked" -> parts += "masked"
            u.timer -> parts += schedule(u)
            u.sinceS > 0 -> parts += "${if (u.active == "active") "up" else "since"} ${uptime(u.sinceS)}"
        }
        return parts.joinToString(" · ").ifEmpty { u.name }
    }

    fun schedule(u: SystemdUnit): String = when {
        u.active != "active" -> "not scheduled"
        u.nextS == 0L -> "due now"
        u.nextS < 60 -> "due in under a minute"
        else -> "next in ${uptime(u.nextS)}"
    }

    /** "On nakedpi · v1.4.0 · port 8787": an installation in one line. */
    fun installLine(inst: Installation, nowMs: Long): String {
        val parts = arrayListOf("On ${inst.hostName}")
        InstallFacts.version(inst).takeIf { it.isNotEmpty() }?.let { parts += it }
        val ports = InstallFacts.ports(inst)
        if (ports.isNotEmpty()) parts += (if (ports.size == 1) "port " else "ports ") + ports.joinToString(", ")
        parts += "updated " + ago(inst.updatedAt, nowMs)
        return parts.joinToString(" · ")
    }
}
