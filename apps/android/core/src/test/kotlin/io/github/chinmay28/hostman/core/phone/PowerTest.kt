package io.github.chinmay28.hostman.core.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** hostops/power.go and apps/web/src/lib/power.ts. */
class PowerTest {
    private val pi = Host(name = "pi", address = "pi.local", username = "u", status = HostStatus.ONLINE, wakeMac = "a8:a1:59:0c:1f:2e")

    @Test fun onlyTheThreeActions() {
        for (a in listOf("hibernate", "", "reboot; rm -rf /")) {
            try {
                Power.command(a)
                fail("$a was allowed")
            } catch (_: Invalid) {
            }
        }
    }

    /** The real script refuses a sleep the kernel cannot do, and anything without root, before scheduling anything. */
    @Test fun theScriptChecksBeforeItSchedules() {
        val state = File(ScriptRunner.tempDir(), "state").apply { writeText("freeze disk\n") }
        val res = ScriptRunner.run(Shell.asUser(Scripts.power, "sleep", state.path))
        assertEquals(3, res.exitCode)
        assertTrue(Power.outcome(res, "sleep", "u", "pi") is Invalid)
        if (System.getProperty("user.name") != "root") {
            state.writeText("freeze mem disk\n")
            val noRoot = ScriptRunner.run(Shell.asUser(Scripts.power, "sleep", state.path))
            assertEquals(2, noRoot.exitCode)
            assertTrue(Power.outcome(noRoot, "sleep", "u", "pi") is NeedsRoot)
        }
        assertEquals(64, ScriptRunner.run(Shell.asUser(Scripts.power, "hibernate", state.path)).exitCode)
        assertNull(Power.outcome(CommandResult("scheduled\n", "", 0), "reboot", "u", "pi"))
    }

    @Test fun choices() {
        val c = Power.choices(pi)
        assertEquals(listOf("Reboot", "Shut down", "Sleep"), c.map { it.label })
        assertEquals("pi has no sleep state to enter.", c[2].unavailable)
        assertEquals("Shut down pi?", c[1].confirmTitle)
        assertTrue(c[1].confirmBody.contains("HostMan can try to wake it"))
        assertTrue(Power.choices(pi.copy(wakeMac = ""))[1].confirmBody.contains("HostMan cannot bring it back"))
        assertTrue(Power.choices(pi.copy(status = HostStatus.OFFLINE)).all { it.unavailable == "pi is not online." })
    }

    @Test fun done() {
        val shutdown = Power.choices(pi)[1]
        assertEquals("pi is shutting down. It stays offline until someone turns it on. Wake-on-LAN is switched on, so Wake can bring it back.", Power.done(shutdown, pi, true))
        assertTrue(Power.done(shutdown, pi, false).endsWith("so Wake may not work."))
        assertEquals("pi is rebooting. It will show as offline until it answers again.", Power.done(Power.choices(pi)[0], pi, true))
    }

    @Test fun wake() {
        assertEquals(false, Power.wakeChoice(pi).offered)
        assertEquals(true, Power.wakeChoice(pi.copy(status = HostStatus.OFFLINE)).offered)
        assertNull(Power.wakeChoice(pi).unavailable)
        assertTrue(Power.wakeChoice(pi.copy(wakeMac = "")).unavailable!!.contains("nothing to send a wake packet to"))
    }
}
