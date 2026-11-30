package io.github.chinmay28.hostman.core.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** server/internal/metrics/collect_test.go, less the process list the phone does not show. */
class ProbeTest {
    /** What the probe prints on a Raspberry Pi: the server's own fixture. */
    private val sampleOutput = """@@facts
nakedpi
6.6.31+rpt-rpi-v8
aarch64
Debian GNU/Linux 12 (bookworm)
@@sudo
yes
@@tools
virtualbox
ollama
sleep
@@wake
A8:A1:59:0C:1F:2E
@@pagesize
4096
@@cpu1
cpu  1000 20 300 5000 100 0 10 0 0 0
@@proc1
1 400 2000 systemd
219 1000 60000 python3
@@uptime
104523.12 830192.44
@@loadavg
0.52 0.61 0.58 1/210 4821
@@meminfo
MemTotal:        8000000 kB
MemAvailable:    6000000 kB
MemFree:         5000000 kB
SwapTotal:        200000 kB
SwapFree:         150000 kB
@@df
Filesystem     1024-blocks     Used Available Capacity Mounted on
/dev/mmcblk0p2    60000000 20000000  37000000      36% /
/dev/mmcblk0p1      520000    60000    460000      12% /boot/firmware
tmpfs               400000        0    400000       0% /dev/shm
/dev/loop0           50000    50000         0     100% /snap/core
@@temp
48123
@@cpu2
cpu  1100 20 340 5400 120 0 12 0 0 0
@@proc2
1 402 2000 systemd
219 1071 61000 python3
"""

    @Test fun parseProbe() {
        val p = Probe.parse(sampleOutput, 0)
        assertEquals("nakedpi", p.facts.hostname)
        assertEquals("Debian GNU/Linux 12 (bookworm)", p.facts.os)
        assertEquals("aarch64", p.facts.arch)
        assertTrue(p.facts.sudoOk)
        assertEquals("a8:a1:59:0c:1f:2e", p.facts.wakeMac)
        assertTrue(p.facts.canSleep)
        assertEquals(142.0 / 562.0 * 100, p.sample.cpuPct, 0.01)
        assertEquals(2000000L * 1024, p.sample.memUsed)
        assertEquals(8000000L * 1024, p.sample.memTotal)
        assertEquals(50000L * 1024, p.sample.swapUsed)
        assertEquals(0.52, p.sample.load1, 0.0)
        assertEquals(104523L, p.sample.uptimeS)
        assertEquals(48.123, p.sample.tempC!!, 0.001)
        assertEquals("tmpfs and loop devices are noise", 2, p.sample.disks.size)
        val root = p.sample.disks[0]
        assertEquals("/", root.mount)
        assertEquals("/dev/mmcblk0p2", root.device)
        assertEquals(20000000L * 1024, root.usedBytes)
        assertEquals("/boot/firmware", p.sample.disks[1].mount)
    }

    @Test fun parseProbeMissingSections() {
        val out = """@@facts
box
5.15.0
x86_64
Ubuntu 22.04.4 LTS
@@sudo
no
@@cpu1
cpu  10 0 5 100 0 0 0 0 0 0
@@uptime
50.0 100.0
@@loadavg
0.00 0.01 0.05 1/100 200
@@meminfo
MemTotal:        1000000 kB
MemFree:          400000 kB
Buffers:           50000 kB
Cached:           150000 kB
@@df
Filesystem     1024-blocks     Used Available Capacity Mounted on
/dev/sda1         10000000  4000000   6000000      40% /
@@temp
@@cpu2
cpu  10 0 5 100 0 0 0 0 0 0
"""
        val p = Probe.parse(out, 0)
        assertFalse(p.facts.sudoOk)
        assertEquals("", p.facts.wakeMac)
        assertFalse(p.facts.canSleep)
        assertNull(p.sample.tempC)
        assertEquals("no MemAvailable: free + buffers + cached", 400000L * 1024, p.sample.memUsed)
        assertEquals(0L, p.sample.swapTotal)
        assertEquals(0L, p.sample.swapUsed)
        assertEquals("a zero-length interval is not 100% busy", 0.0, p.sample.cpuPct, 0.0)
    }

    @Test fun parseProbeGarbage() {
        try {
            Probe.parse("bash: /proc/stat: Permission denied\n", 0)
            fail("expected an error when no sections are present")
        } catch (_: IllegalStateException) {
        }
    }

    @Test fun parseDfPrimaryFirst() {
        val disks = Probe.parseDf(
            listOf(
                "Filesystem     1024-blocks     Used Available Capacity Mounted on",
                "efivarfs               512      271       241      54% /sys/firmware/efi/efivars",
                "/dev/vda2         41000000 12000000  27000000      31% /",
                "/dev/vda1           500000   100000    400000      20% /boot",
                "/dev/vdb1        200000000 10000000 190000000       5% /mnt/data",
            ),
        )
        assertEquals(listOf("/", "/mnt/data", "/boot"), disks.map { it.mount })
        assertEquals("/dev/vda2", disks[0].device)
    }

    @Test fun parseDfNoRoot() {
        val disks = Probe.parseDf(
            listOf(
                "Filesystem     1024-blocks     Used Available Capacity Mounted on",
                "/dev/sda1           500000   100000    400000      20% /boot",
                "/dev/sdb1        200000000 10000000 190000000       5% /srv",
            ),
        )
        assertEquals("/srv", disks[0].mount)
    }

    @Test fun probeKeepsOnlyAUsableWakeAddress() {
        for (line in listOf("00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff", "cat: no such file", "")) {
            val p = Probe.parse("@@facts\nh\nk\na\nos\n@@wake\n$line\n@@pagesize\n4096\n", 0)
            assertEquals("wake line $line", "", p.facts.wakeMac)
        }
    }

    @Test fun magicPacket() {
        val mac = WakeOnLan.parseMac("A8:A1:59:0C:1F:2E")!!
        val p = WakeOnLan.magicPacket(mac)
        assertEquals(102, p.size)
        assertTrue(p.take(6).all { it == 0xff.toByte() })
        for (i in 0 until 16) assertTrue(p.copyOfRange(6 + i * 6, 12 + i * 6).contentEquals(mac))
        assertEquals("a8:a1:59:0c:1f:2e", WakeOnLan.format(WakeOnLan.parseMac("a8-a1-59-0c-1f-2e")!!))
    }
}
