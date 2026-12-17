package io.github.chinmay28.hostman.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FailoverTest {
    private val ok = ProbeResult.Healthy("v1")
    private fun down(reason: String = "timed out") = ProbeResult.Failed(reason)

    private fun servers(n: Int, active: Int = 0): ServerList =
        (0 until n).fold(ServerList()) { l, i -> l.add("s$i.local").getOrThrow() }.use(active)

    private var now = 1_000L
    private fun policy(n: Int, active: Int = 0, failBack: Boolean = false) = Failover(servers(n, active), { now }, failBack)

    /** Drives the server in use to two failed probes; answers what the second asks for. */
    private fun declareDown(f: Failover, reason: String = "timed out"): FailoverStep {
        assertEquals(FailoverStep.ProbeActive, f.tick())
        assertEquals(FailoverStep.Wait, f.activeResult(down(reason)))
        assertEquals(FailoverStep.ProbeActive, f.tick())
        return f.activeResult(down(reason))
    }

    @Test
    fun aHealthyServerIsLookedAtEveryTickAndNothingElse() {
        val f = policy(3)
        repeat(5) {
            assertEquals(FailoverStep.ProbeActive, f.tick())
            assertEquals(FailoverStep.Wait, f.activeResult(ok))
        }
        assertEquals(0, f.active)
        assertEquals(15_000L, Failover.INTERVAL_MS)
    }

    @Test
    fun oneFailedProbeMovesNobody() {
        val f = policy(2)
        f.tick()
        assertEquals(FailoverStep.Wait, f.activeResult(down()))
        assertEquals(1, f.failures)
        // A good answer in between starts the count again.
        f.tick()
        assertEquals(FailoverStep.Wait, f.activeResult(ok))
        assertEquals(0, f.failures)
        f.tick()
        assertEquals(FailoverStep.Wait, f.activeResult(down()))
    }

    @Test
    fun twoFailuresInARowTryTheOthersInListOrderSkippingTheOneInUse() {
        val f = policy(4, active = 1)
        assertEquals(FailoverStep.Search(listOf(0, 2, 3)), declareDown(f))
    }

    @Test
    fun theFirstHealthyOneIsSwitchedToAndAnnounced() {
        val f = policy(3)
        declareDown(f, "connection refused")
        now = 42_000
        val step = f.searchResult(listOf(1 to down("name not found"), 2 to ok)) as FailoverStep.SwitchTo
        assertEquals(2, step.index)
        val e = step.event!!
        assertEquals(FailoverEvent.Kind.FAILOVER, e.kind)
        assertEquals(42_000L, e.at)
        assertEquals("http://s0.local:8899", e.from)
        assertEquals("http://s2.local:8899", e.to)
        assertEquals("connection refused", e.reason)
        assertEquals(2, f.active)
        assertEquals(0, f.failures)
        // The new one is the one looked at from now on.
        assertEquals(FailoverStep.ProbeActive, f.tick())
        assertEquals(FailoverStep.Wait, f.activeResult(ok))
    }

    @Test
    fun aLoadErrorCountsAndAsksForAProbeAtOnce() {
        val f = policy(2)
        assertEquals(FailoverStep.ProbeActive, f.loadFailed("timed out"))
        assertEquals(FailoverStep.Search(listOf(1)), f.activeResult(down()))
    }

    @Test
    fun aLoadErrorWhileAProbeIsOutWaitsForIt() {
        val f = policy(2)
        assertEquals(FailoverStep.ProbeActive, f.tick())
        assertEquals(FailoverStep.Wait, f.loadFailed("timed out"))
        // That probe failing makes two.
        assertEquals(FailoverStep.Search(listOf(1)), f.activeResult(down()))
    }

    @Test
    fun aTickWhileAProbeIsOutDoesNothing() {
        val f = policy(2)
        f.tick()
        assertEquals(FailoverStep.Wait, f.tick())
        // A stray search result is ignored too.
        assertEquals(FailoverStep.Wait, f.searchResult(listOf(1 to ok)))
    }

    @Test
    fun noneAnsweringIsAnnouncedOnceAndEveryServerIsTriedEachTick() {
        val f = policy(3, active = 1)
        declareDown(f)
        val first = f.searchResult(listOf(0 to down(), 2 to down())) as FailoverStep.NoneReachable
        assertEquals(FailoverEvent.Kind.NONE_REACHABLE, first.event!!.kind)
        assertNull(first.event!!.to)
        assertEquals("http://s1.local:8899", first.event!!.from)
        assertTrue(f.noneReachable)
        repeat(3) {
            assertEquals(FailoverStep.Search(listOf(0, 1, 2)), f.tick())
            assertEquals(FailoverStep.NoneReachable(null), f.searchResult(listOf(0 to down(), 1 to down(), 2 to down())))
        }
        // Load errors while nothing answers add nothing.
        assertEquals(FailoverStep.Wait, f.loadFailed("timed out"))
    }

    @Test
    fun recoveringToAnotherServerIsAFailover() {
        val f = policy(3, active = 1)
        declareDown(f, "HTTP 503")
        f.searchResult(listOf(0 to down(), 2 to down()))
        f.tick()
        val step = f.searchResult(listOf(0 to ok)) as FailoverStep.SwitchTo
        assertEquals(0, step.index)
        assertEquals(FailoverEvent.Kind.FAILOVER, step.event!!.kind)
        assertEquals("HTTP 503", step.event!!.reason)
        assertFalse(f.noneReachable)
    }

    @Test
    fun theServerInUseComingBackFirstIsJustReloaded() {
        val f = policy(3, active = 0)
        declareDown(f)
        f.searchResult(listOf(1 to down(), 2 to down()))
        f.tick()
        assertEquals(FailoverStep.Recovered, f.searchResult(listOf(0 to ok)))
        assertEquals(0, f.active)
        assertFalse(f.noneReachable)
        assertEquals(FailoverStep.ProbeActive, f.tick())
    }

    @Test
    fun withOneServerThereIsNothingToSearchOrAnnounce() {
        val f = policy(1)
        assertEquals(FailoverStep.NoneReachable(null), declareDown(f))
        assertEquals(FailoverStep.Search(listOf(0)), f.tick())
        assertEquals(FailoverStep.Recovered, f.searchResult(listOf(0 to ok)))
    }

    @Test
    fun noAutomaticFailBack() {
        assertFalse(Failover.FAIL_BACK)
        val f = policy(3)
        declareDown(f)
        f.searchResult(listOf(1 to ok))
        // The first server is back; the policy still looks only at the one in use.
        repeat(3) {
            assertEquals(FailoverStep.ProbeActive, f.tick())
            assertEquals(FailoverStep.Wait, f.activeResult(ok))
        }
        assertEquals(1, f.active)
    }

    @Test
    fun failBackWhenTurnedOnPrefersTheEarlierServersQuietly() {
        val f = policy(3, active = 2, failBack = true)
        assertEquals(FailoverStep.Search(listOf(0, 1, 2)), f.tick())
        // Only the one in use answers: stay.
        assertEquals(FailoverStep.Wait, f.searchResult(listOf(0 to down(), 1 to down(), 2 to ok)))
        assertEquals(FailoverStep.Search(listOf(0, 1, 2)), f.tick())
        assertEquals(FailoverStep.SwitchTo(1, null), f.searchResult(listOf(0 to down(), 1 to ok)))
        assertEquals(1, f.active)
    }

    @Test
    fun anEmptyListAsksForNothing() {
        val f = Failover(ServerList(), { now })
        assertEquals(FailoverStep.Wait, f.tick())
        assertEquals(FailoverStep.Wait, f.loadFailed("timed out"))
    }
}
