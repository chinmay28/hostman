package io.github.chinmay28.hostman.core.phone

import org.junit.Assert.assertEquals
import org.junit.Test

/** The web client's format.ts and status.tsx, as the phone says them. */
class DisplayTest {
    @Test fun bytes() {
        assertEquals("0 B", Display.bytes(0))
        assertEquals("512 B", Display.bytes(512))
        assertEquals("1.5 KB", Display.bytes(1536))
        assertEquals("120 MB", Display.bytes(120L * 1024 * 1024))
        assertEquals("7.6 GB", Display.bytes(8_160_000_000))
    }

    @Test fun times() {
        assertEquals("—", Display.uptime(0))
        assertEquals("5m", Display.uptime(300))
        assertEquals("2h 5m", Display.uptime(7500))
        assertEquals("1d 5h", Display.uptime(104523))
        assertEquals("just now", Display.ago(0, 30_000))
        assertEquals("a minute ago", Display.ago(0, 60_000))
        assertEquals("3 min ago", Display.ago(0, 180_000))
        assertEquals("2h ago", Display.ago(0, 7_200_000))
        assertEquals("never", Display.ago(null, 0))
        assertEquals("1m 5s", Display.duration(0, 65_000))
    }

    @Test fun badges() {
        assertEquals("Needs attention", Display.hostBadge(HostStatus.ERROR).text)
        assertEquals("Not responding", Display.healthBadge(Health.FAILING).text)
        assertEquals(Tone.WARN, Display.deploymentBadge(Deploy.INTERRUPTED).tone)
        assertEquals("Finished", Display.serviceBadge(SystemdUnit("x.service", active = "active", sub = "exited")).text)
        assertEquals("Waiting", Display.serviceBadge(SystemdUnit("x.timer", active = "active", timer = true)).text)
        assertEquals("Started by backup.timer", Display.bootBadge(SystemdUnit("b.service", fileState = "static", startedBy = listOf("backup.timer")))!!.text)
    }

    @Test fun services() {
        val units = listOf(SystemdUnit("a.service", active = "active"), SystemdUnit("b.timer", timer = true, active = "active", nextS = 30), SystemdUnit("c.service", active = "failed"))
        assertEquals("2 services · 1 timer", Display.tally(units))
        assertEquals(listOf("c.service"), units.filter { Display.inFilter(it, Display.UnitFilter.FAILED) }.map { it.name })
        assertEquals("due in under a minute", Display.summarize(units[1]))
        assertEquals("Photo sync · up 1h 0m", Display.summarize(SystemdUnit("p.service", description = "Photo sync", active = "active", sinceS = 3600)))
    }

    @Test fun installLine() {
        val i = Installation(appId = 1, hostId = 1, hostName = "nakedpi", params = mapOf("ref" to "v1.4.0", "port" to "8787"), updatedAt = 0)
        assertEquals("On nakedpi · v1.4.0 · port 8787 · updated 3 min ago", Display.installLine(i, 180_000))
    }

    @Test fun primaryDisk() {
        val disks = listOf(Disk("/sys/firmware/efi/efivars", "efivarfs", 512, 1), Disk("/srv", "/dev/sdb1", 200, 1), Disk("/boot", "/dev/sda1", 100, 1))
        assertEquals("/srv", Display.primaryDisk(disks)!!.mount)
    }
}
