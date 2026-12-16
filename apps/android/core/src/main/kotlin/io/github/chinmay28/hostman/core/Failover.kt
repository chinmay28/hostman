package io.github.chinmay28.hostman.core

/** What the app does next, as [Failover] answers it. */
sealed interface FailoverStep {
    /** Nothing until the next tick. */
    data object Wait : FailoverStep

    /** Probe the server in use now, and report it with [Failover.activeResult]. */
    data object ProbeActive : FailoverStep

    /**
     * Probe [candidates] (indices into the list) in this order, stopping at
     * the first that answers healthy, and report every result with
     * [Failover.searchResult].
     */
    data class Search(val candidates: List<Int>) : FailoverStep

    /**
     * Make [index] the server in use and open its start page. [event] is
     * what to announce and journal: always set for a failover.
     */
    data class SwitchTo(val index: Int, val event: FailoverEvent?) : FailoverStep

    /**
     * No server answered: keep the "cannot reach" screen up. [event] is set
     * only the first time, so it is announced once rather than every tick.
     */
    data class NoneReachable(val event: FailoverEvent?) : FailoverStep

    /** The server in use answers again after none did: reload it where it is. */
    data object Recovered : FailoverStep
}

/**
 * When to give up on the server in use and which one to try instead — the
 * whole failover policy, with no threads and no I/O. The app runs a timer
 * every [INTERVAL_MS] while a server is on screen, calls [tick], does the
 * probing a step asks for ([ServerProbe]) off the main thread, and hands
 * the results back; this answers what to do with them.
 *
 * - The server in use is given up on after [FAILURES_TO_DECLARE] failed
 *   probes in a row — a load error in the web view counts as one and asks
 *   for a probe at once — so one dropped packet does not move anybody.
 * - Then the others are tried in list order, the one in use skipped, and
 *   the first healthy one is switched to.
 * - When none answers, every server (the one in use included) is tried
 *   each tick until one does; that announces once, when it starts.
 * - Never back on its own ([failBack] false): a server earlier in the list
 *   coming back would reload the page under the person. They go back by
 *   picking it. Turning [failBack] on makes each tick try the servers
 *   before the one in use first.
 */
class Failover(
    private val servers: ServerList,
    private val clock: () -> Long = System::currentTimeMillis,
    private val failBack: Boolean = FAIL_BACK,
) {
    private enum class Phase { IDLE, PROBING_ACTIVE, SEARCH_OTHERS, SEARCH_ALL, SEARCH_PREFERRED }

    /** The server in use, as an index into the list. */
    var active: Int = servers.active
        private set

    /** Failed probes of [active] in a row. */
    var failures: Int = 0
        private set

    /** Whether no server answered at the last look. */
    var noneReachable: Boolean = false
        private set

    private var phase = Phase.IDLE
    private var lastReason = "no answer"

    /** The timer fired. */
    fun tick(): FailoverStep {
        if (phase != Phase.IDLE || servers.isEmpty) return FailoverStep.Wait
        return when {
            noneReachable -> search(Phase.SEARCH_ALL, servers.entries.indices.toList())
            failBack && active > 0 -> search(Phase.SEARCH_PREFERRED, (0..active).toList())
            else -> {
                phase = Phase.PROBING_ACTIVE
                FailoverStep.ProbeActive
            }
        }
    }

    /**
     * The web view could not load a page of the server in use (a network
     * failure, not an answer from HostMan). Counts as a failed probe and
     * asks for another at once.
     */
    fun loadFailed(reason: String): FailoverStep {
        if (noneReachable || servers.isEmpty) return FailoverStep.Wait
        failures++
        lastReason = reason
        // A probe already on its way will answer for this too.
        if (phase != Phase.IDLE) return FailoverStep.Wait
        if (failures >= FAILURES_TO_DECLARE) return searchOthers()
        phase = Phase.PROBING_ACTIVE
        return FailoverStep.ProbeActive
    }

    /** What probing the server in use found. */
    fun activeResult(r: ProbeResult): FailoverStep {
        if (phase != Phase.PROBING_ACTIVE) return FailoverStep.Wait
        phase = Phase.IDLE
        return onActive(r)
    }

    /** What a [FailoverStep.Search] found: each server probed, in the order probed. */
    fun searchResult(results: List<Pair<Int, ProbeResult>>): FailoverStep {
        val was = phase
        if (was != Phase.SEARCH_OTHERS && was != Phase.SEARCH_ALL && was != Phase.SEARCH_PREFERRED) return FailoverStep.Wait
        phase = Phase.IDLE
        val found = results.firstOrNull { it.second is ProbeResult.Healthy }?.first
        return when (was) {
            Phase.SEARCH_PREFERRED -> when {
                found != null && found < active -> switchTo(found, announce = false)
                found == active -> onActive(results.first { it.first == active }.second)
                else -> onActive(results.firstOrNull { it.first == active }?.second ?: ProbeResult.Failed(lastReason))
            }
            else -> when (found) {
                null -> noneAnswered()
                active -> {
                    noneReachable = false
                    failures = 0
                    FailoverStep.Recovered
                }
                else -> switchTo(found, announce = true)
            }
        }
    }

    private fun onActive(r: ProbeResult): FailoverStep = when (r) {
        is ProbeResult.Healthy -> {
            failures = 0
            FailoverStep.Wait
        }
        is ProbeResult.Failed -> {
            failures++
            lastReason = r.reason
            if (failures >= FAILURES_TO_DECLARE) searchOthers() else FailoverStep.Wait
        }
    }

    private fun searchOthers(): FailoverStep {
        val others = servers.entries.indices.filter { it != active }
        return if (others.isEmpty()) noneAnswered() else search(Phase.SEARCH_OTHERS, others)
    }

    private fun search(p: Phase, candidates: List<Int>): FailoverStep {
        phase = p
        return FailoverStep.Search(candidates)
    }

    private fun noneAnswered(): FailoverStep {
        if (noneReachable) return FailoverStep.NoneReachable(null)
        noneReachable = true
        // With one server there is nowhere to fail over to: the app's own
        // "cannot reach" screen says it all, as it always has.
        val event = if (servers.size < 2) {
            null
        } else {
            FailoverEvent(clock(), FailoverEvent.Kind.NONE_REACHABLE, describe(active), null, lastReason)
        }
        return FailoverStep.NoneReachable(event)
    }

    private fun switchTo(to: Int, announce: Boolean): FailoverStep {
        val event = if (announce) FailoverEvent(clock(), FailoverEvent.Kind.FAILOVER, describe(active), describe(to), lastReason) else null
        active = to
        failures = 0
        noneReachable = false
        return FailoverStep.SwitchTo(to, event)
    }

    private fun describe(i: Int): String = FailoverJournal.describe(servers.entries[i])

    companion object {
        /** How often the server in use is looked at while it is on screen. */
        const val INTERVAL_MS = 15_000L

        /** Failed probes in a row before the server in use is given up on. */
        const val FAILURES_TO_DECLARE = 2

        /** Whether to go back to an earlier server by itself when it returns. Deliberately not. */
        const val FAIL_BACK = false
    }
}
