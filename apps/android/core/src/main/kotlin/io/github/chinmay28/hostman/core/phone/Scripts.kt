package io.github.chinmay28.hostman.core.phone

/**
 * The shell scripts the phone runs on hosts. They are the server's own, byte
 * for byte, kept as resources beside this class: ScriptsTest reads the Go
 * constants out of server/internal and fails the moment the two differ, so a
 * fix on one side cannot be forgotten on the other.
 */
object Scripts {
    /** metrics.probeScript: facts and one sample, in one round trip. */
    val probe: String by lazy { load("probe.sh") }

    /** hostops.unitListScript: the hand-installed services and timers. */
    val units: String by lazy { load("units.sh") }

    /** hostops.showScript: one unit, with what systemd will not say read from the kernel. */
    val unit: String by lazy { load("unit.sh") }

    /** hostops.actionScript: one systemctl verb against one unit. */
    val unitAction: String by lazy { load("unit-action.sh") }

    /** hostops.logScript: the tail of a unit's journal, base64-encoded. */
    val unitLog: String by lazy { load("unit-log.sh") }

    /** hostops.powerScript: reboot, shut down or sleep, three seconds later. */
    val power: String by lazy { load("power.sh") }

    /** hostops.armWakeScript: turn on wake-on-LAN before a host goes down. */
    val armWake: String by lazy { load("arm-wake.sh") }

    /** hosts.authorizeScript, a Go format string: `%[1]s` is the quoted key. */
    val authorize: String by lazy { load("authorize.go-fmt") }

    /** hosts.sudoersScript, a Go format string: `%[1]s` is the quoted user. */
    val sudoers: String by lazy { load("sudoers.go-fmt") }

    /**
     * Go's fmt.Sprintf for the one shape these templates use: `%[1]s` is the
     * argument and `%%` a percent sign.
     */
    fun goFormat(template: String, arg: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < template.length) {
            when {
                template.startsWith("%[1]s", i) -> { out.append(arg); i += 5 }
                template.startsWith("%%", i) -> { out.append('%'); i += 2 }
                else -> { out.append(template[i]); i++ }
            }
        }
        return out.toString()
    }

    private fun load(name: String): String =
        Scripts::class.java.getResourceAsStream("scripts/$name")?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: error("missing script $name")
}
