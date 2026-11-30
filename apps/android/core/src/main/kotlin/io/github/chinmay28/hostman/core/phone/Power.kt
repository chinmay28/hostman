package io.github.chinmay28.hostman.core.phone

/** Reboot, shut down or sleep a host over SSH. hostops/power.go. */
object Power {
    const val REBOOT = "reboot"
    const val SHUTDOWN = "shutdown"
    const val SLEEP = "sleep"
    val actions = listOf(REBOOT, SHUTDOWN, SLEEP)

    const val STATE_FILE = "/sys/power/state"
    const val ROUTE_FILE = "/proc/net/route"
    const val NET_SYS_DIR = "/sys/class/net"

    private const val EXIT_NEEDS_ROOT = 2
    private const val EXIT_NO_SLEEP = 3

    fun command(action: String): String {
        if (action !in actions) throw Invalid("\"$action\" is not something a host's power can be asked to do")
        return Shell.elevate(Scripts.power, action, STATE_FILE)
    }

    /** Arms wake-on-LAN before a shutdown or sleep, so Wake can bring it back. */
    fun armWakeCommand(): String = Shell.elevate(Scripts.armWake, ROUTE_FILE, NET_SYS_DIR)

    fun wakeArmed(out: String): Boolean = out.trim() == "armed"

    /** What a power script's result means, as Power reports it; null for success. */
    fun outcome(res: CommandResult, action: String, user: String, host: String): Exception? = when (res.exitCode) {
        0 -> null
        EXIT_NEEDS_ROOT -> NeedsRoot(user, host)
        EXIT_NO_SLEEP -> Invalid("$host cannot sleep: its kernel offers no suspend state")
        else -> IllegalStateException(Shell.lastLine(res.stderr, res.stdout) ?: "could not $action $host (exit ${res.exitCode})")
    }

    /** One button on a host's power card and the question it asks first. apps/web/src/lib/power.ts. */
    data class Choice(
        val action: String,
        val label: String,
        val busy: String,
        val unavailable: String?,
        val confirmTitle: String,
        val confirmBody: String,
        val done: String,
    )

    private class Wording(val label: String, val busy: String, val confirmTitle: String, val confirmBody: String, val done: String)

    private val wording = mapOf(
        REBOOT to Wording(
            "Reboot", "Rebooting…", "Reboot {name}?",
            "Everything running on the machine stops and starts again.",
            "{name} is rebooting. It will show as offline until it answers again.",
        ),
        SHUTDOWN to Wording(
            "Shut down", "Shutting down…", "Shut down {name}?",
            "Everything running on the machine stops, and it stays off. {back}",
            "{name} is shutting down. It stays offline until someone turns it on.",
        ),
        SLEEP to Wording(
            "Sleep", "Putting to sleep…", "Put {name} to sleep?",
            "What is running is kept in memory but stops answering. {back}",
            "{name} is going to sleep. It stays offline until something wakes it.",
        ),
    )

    /** The phone has no home host, so anything with a wired card's address can be woken. */
    fun canWake(host: Host) = host.wakeMac.isNotEmpty()

    private fun wayBack(host: Host) = if (canWake(host)) {
        "HostMan can try to wake it over the network afterwards, which works where wake-on-LAN is enabled in its firmware. Failing that, it takes its power button."
    } else {
        "HostMan cannot bring it back: that takes its power button."
    }

    fun choices(host: Host): List<Choice> = actions.map { action ->
        val w = wording.getValue(action)
        val unavailable = when {
            host.status != HostStatus.ONLINE -> "${host.name} is not online."
            action == SLEEP && !host.canSleep -> "${host.name} has no sleep state to enter."
            else -> null
        }
        Choice(
            action, w.label, w.busy, unavailable,
            w.confirmTitle.replace("{name}", host.name),
            w.confirmBody.replace("{back}", wayBack(host)),
            w.done.replace("{name}", host.name),
        )
    }

    fun done(choice: Choice, host: Host, wakeArmed: Boolean): String = when {
        choice.action == REBOOT || !canWake(host) -> choice.done
        wakeArmed -> choice.done + " Wake-on-LAN is switched on, so Wake can bring it back."
        else -> choice.done + " Wake-on-LAN could not be switched on there, so Wake may not work."
    }

    /** The Wake button: offered for a host that is not answering. */
    data class WakeChoice(val offered: Boolean, val unavailable: String?, val done: String)

    fun wakeChoice(host: Host) = WakeChoice(
        offered = host.status != HostStatus.ONLINE,
        unavailable = if (host.wakeMac.isEmpty()) {
            "HostMan has not seen a wired network card on ${host.name}, so it has nothing to send a wake packet to."
        } else {
            null
        },
        done = "Wake packet sent to ${host.name}, and HostMan sends it again over the next minute in case the machine was still going down. If it is listening it will show as online soon after.",
    )
}
