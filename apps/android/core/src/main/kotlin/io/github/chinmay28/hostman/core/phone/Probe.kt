package io.github.chinmay28.hostman.core.phone

/** One read of a host: metrics.Probe, less the per-process list the phone does not show. */
data class ProbeResult(val facts: HostFacts, val sample: Sample)

/**
 * Reads the output of [Scripts.probe] exactly as metrics.parseProbe does.
 * ProbeTest is the server's collect_test.go.
 */
object Probe {
    fun parse(out: String, now: Long): ProbeResult {
        val sections = splitSections(out)
        if (sections.isEmpty()) throw IllegalStateException("probe returned no recognizable output")

        var facts = HostFacts()
        sections["facts"]?.takeIf { it.size >= 4 }?.let {
            facts = facts.copy(hostname = it[0], kernel = it[1], arch = it[2], os = it[3].trim('"'))
        }
        facts = facts.copy(
            sudoOk = sections["sudo"]?.firstOrNull() == "yes",
            machineId = sections["machineid"]?.firstOrNull()?.trim().orEmpty(),
            wakeMac = sections["wake"]?.firstOrNull()?.let { WakeOnLan.parseMac(it) }?.let { WakeOnLan.format(it) }.orEmpty(),
            canSleep = sections["tools"]?.contains("sleep") == true,
        )

        var sample = Sample(takenAt = now)
        val cpu1 = sections["cpu1"]
        val cpu2 = sections["cpu2"]
        if (!cpu1.isNullOrEmpty() && !cpu2.isNullOrEmpty()) sample = sample.copy(cpuPct = cpuUsage(cpu1[0], cpu2[0]))
        sections["uptime"]?.firstOrNull()?.let { field(it, 0).toDoubleOrNull() }?.let { sample = sample.copy(uptimeS = it.toLong()) }
        sections["loadavg"]?.firstOrNull()?.let { sample = sample.copy(load1 = field(it, 0).toDoubleOrNull() ?: 0.0) }
        sample = meminfo(sections["meminfo"].orEmpty(), sample)
        sample = sample.copy(disks = parseDf(sections["df"].orEmpty()))
        sections["temp"]?.firstOrNull()?.trim()?.toDoubleOrNull()?.takeIf { it > 0 }?.let { sample = sample.copy(tempC = it / 1000) }
        return ProbeResult(facts, sample)
    }

    internal fun splitSections(out: String): Map<String, List<String>> {
        val sections = LinkedHashMap<String, MutableList<String>>()
        var current = ""
        for (raw in out.split('\n')) {
            val line = raw.trimEnd('\r')
            if (line.startsWith("@@")) {
                current = line.removePrefix("@@").trim()
                sections[current] = mutableListOf()
                continue
            }
            if (current.isEmpty() || line.isBlank()) continue
            sections.getValue(current).add(line.trim())
        }
        return sections
    }

    private fun cpuUsage(before: String, after: String): Double {
        val (t1, i1) = cpuTotals(before) ?: return 0.0
        val (t2, i2) = cpuTotals(after) ?: return 0.0
        if (t2 <= t1) return 0.0
        val busy = (t2 - t1) - (i2 - i1)
        return (busy.toDouble() / (t2 - t1) * 100).coerceIn(0.0, 100.0)
    }

    /** Total jiffies and idle (idle + iowait), or null for anything that is not a cpu line. */
    private fun cpuTotals(line: String): Pair<Long, Long>? {
        val fields = line.trim().split(Regex("\\s+"))
        if (fields.size < 5 || fields[0] != "cpu") return null
        var total = 0L
        var idle = 0L
        for ((i, f) in fields.drop(1).withIndex()) {
            val v = f.toLongOrNull() ?: continue
            if (i < 8) total += v
            if (i == 3 || i == 4) idle += v
        }
        return if (total > 0) total to idle else null
    }

    private fun meminfo(lines: List<String>, s: Sample): Sample {
        val vals = HashMap<String, Long>()
        for (line in lines) {
            val key = line.substringBefore(':', "")
            if (key.isEmpty()) continue
            val kb = field(line.substringAfter(':').trim(), 0).toLongOrNull() ?: continue
            vals[key] = kb * 1024
        }
        val total = vals["MemTotal"] ?: 0
        val used = vals["MemAvailable"]?.let { total - it }
            ?: (total - (vals["MemFree"] ?: 0) - (vals["Buffers"] ?: 0) - (vals["Cached"] ?: 0))
        val swapTotal = vals["SwapTotal"] ?: 0
        return s.copy(
            memTotal = total,
            memUsed = used.coerceAtLeast(0),
            swapTotal = swapTotal,
            swapUsed = (swapTotal - (vals["SwapFree"] ?: 0)).coerceAtLeast(0),
        )
    }

    private val pseudoFs = setOf(
        "tmpfs", "devtmpfs", "none", "overlay", "squashfs", "udev", "run",
        "efivarfs", "sysfs", "proc", "devpts", "securityfs", "cgroup", "cgroup2", "pstore",
        "bpf", "configfs", "debugfs", "tracefs", "fusectl", "hugetlbfs", "mqueue", "nsfs",
        "ramfs", "binfmt_misc", "systemd-1",
    )
    private val pseudoMounts = listOf("/proc", "/sys", "/dev", "/run")

    internal fun parseDf(lines: List<String>): List<Disk> {
        val disks = ArrayList<Disk>()
        val seen = HashSet<String>()
        for (line in lines) {
            val f = line.trim().split(Regex("\\s+"))
            if (f.size < 6 || f[0] == "Filesystem") continue
            val device = f[0]
            if (device in pseudoFs || device.startsWith("/dev/loop")) continue
            val mount = f.drop(5).joinToString(" ")
            if (mount in seen || pseudoMounts.any { mount == it || mount.startsWith("$it/") }) continue
            val total = f[1].toLongOrNull() ?: continue
            val used = f[2].toLongOrNull() ?: continue
            if (total <= 0) continue
            seen += mount
            disks += Disk(mount, device, total * 1024, used * 1024)
        }
        return disks.sortedWith(
            compareBy<Disk> { it.mount != "/" }.thenByDescending { it.totalBytes }.thenBy { it.mount },
        )
    }

    private fun field(line: String, i: Int): String = line.trim().split(Regex("\\s+")).getOrElse(i) { "" }
}

/** Wake-on-LAN: the packet and the addresses it may name. wol.ParseMAC and wol.MagicPacket. */
object WakeOnLan {
    /** The discard port magic packets go to. wol.Port. */
    const val PORT = 9

    /** When the packet is sent again after the first, in ms: wol.Repeats, for a machine still on its way down. */
    val repeatsMs = listOf(5_000L, 15_000L, 30_000L, 60_000L)

    /** Six bytes, or null for anything that is not one network card's address. */
    fun parseMac(s: String): ByteArray? {
        val t = s.trim()
        val parts = when {
            t.count { it == ':' } == 5 -> t.split(':')
            t.count { it == '-' } == 5 -> t.split('-')
            else -> return null
        }
        if (parts.any { it.length != 2 }) return null
        val bytes = ByteArray(6)
        for ((i, p) in parts.withIndex()) bytes[i] = (p.toIntOrNull(16) ?: return null).toByte()
        if (bytes.all { it == 0.toByte() } || bytes.all { it == 0xff.toByte() }) return null
        return bytes
    }

    fun format(mac: ByteArray): String = mac.joinToString(":") { "%02x".format(it.toInt() and 0xff) }

    /** Six bytes of 0xff, then the address sixteen times. */
    fun magicPacket(mac: ByteArray): ByteArray {
        require(mac.size == 6)
        val p = ByteArray(6 + 16 * 6) { 0xff.toByte() }
        for (i in 0 until 16) mac.copyInto(p, 6 + i * 6)
        return p
    }
}
