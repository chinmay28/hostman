package io.github.chinmay28.hostman.core.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * server/internal/hostops/systemd_test.go: the same scripts, run against the
 * same stand-in systemctl and journalctl, read back the same way.
 */
class SystemdTest {
    private val fakeSystemctl = """#!/bin/sh
dir=${'$'}FAKE_SYSTEMD_DIR
mode=
units=
while [ ${'$'}# -gt 0 ]; do
  case "${'$'}1" in
    --no-pager|--) ;;
    -p) shift;;
    show) mode=show;;
    cat) mode=cat;;
    daemon-reload|reset-failed) mode=${'$'}1;;
    start|stop|restart|reload|enable|disable) mode=${'$'}1;;
    *) units="${'$'}units ${'$'}1";;
  esac
  shift
done
if [ "${'$'}mode" = show ]; then
  for u in ${'$'}units; do
    if [ -f "${'$'}dir/${'$'}u.props" ]; then cat "${'$'}dir/${'$'}u.props"
    else printf 'Id=%s\nDescription=%s\nLoadState=not-found\nActiveState=inactive\nSubState=dead\n' "${'$'}u" "${'$'}u"; fi
    echo
  done
  exit 0
fi
printf '%s%s\n' "${'$'}mode" "${'$'}units" >> "${'$'}dir/actions.log"
if [ -f "${'$'}dir/refuse" ]; then cat "${'$'}dir/refuse" >&2; exit 1; fi
exit 0
"""

    private val fakeJournalctl = """#!/bin/sh
dir=${'$'}FAKE_JOURNAL_DIR
unit=
n=10
while [ ${'$'}# -gt 0 ]; do
  case "${'$'}1" in
    --no-hostname) [ -n "${'$'}{FAKE_JOURNAL_MODERN:-}" ] || { echo "unrecognized option '--no-hostname'" >&2; exit 1; };;
    -u) unit=${'$'}2; shift;;
    -n) n=${'$'}2; shift;;
    *) ;;
  esac
  shift
done
[ -f "${'$'}dir/${'$'}unit" ] || { echo '-- No entries --'; exit 0; }
tail -n "${'$'}n" "${'$'}dir/${'$'}unit"
"""

    private class Fake(val bin: File, val state: File) {
        val env get() = mapOf("FAKE_SYSTEMD_DIR" to state.path, "FAKE_JOURNAL_DIR" to state.path)
    }

    private fun fake(): Fake {
        val bin = ScriptRunner.tempDir()
        ScriptRunner.executable(bin, "systemctl", fakeSystemctl)
        ScriptRunner.executable(bin, "journalctl", fakeJournalctl)
        return Fake(bin, ScriptRunner.tempDir())
    }

    private fun props(f: Fake, unit: String, vararg lines: String) =
        File(f.state, "$unit.props").writeText("Id=$unit\n" + lines.joinToString("\n") + "\n")

    private fun unitFile(dir: File, name: String) = File(dir, name).writeText("[Unit]\n")

    private fun list(f: Fake, limit: Int, vararg dirs: File): UnitList {
        val res = ScriptRunner.run(Shell.asUser(Scripts.units, limit.toString(), *dirs.map { it.path }.toTypedArray()), path = listOf(f.bin), env = f.env)
        assertEquals(res.stderr, 0, res.exitCode)
        return Systemd.parseUnitList(res.stdout)
    }

    @Test fun listsTheirServiceAndTimerFilesInTheDirectoriesGiven() {
        val f = fake()
        val etc = ScriptRunner.tempDir()
        val local = ScriptRunner.tempDir()
        for (n in listOf("photos.service", "backup.timer", "photos.socket", "notes.txt")) unitFile(etc, n)
        unitFile(local, "cache.service")
        File(etc, "multi-user.target.wants").mkdirs()
        File(etc, "photos.service.d").mkdirs()
        props(f, "photos.service", "ActiveState=active", "SubState=running")
        val got = list(f, Systemd.MAX_UNITS, etc, local, File(etc, "nowhere"))
        assertEquals(listOf("backup.timer", "cache.service", "photos.service"), got.units.map { it.name })
        assertFalse(got.truncated)
    }

    @Test fun dedupesAcrossDirectories() {
        val f = fake()
        val etc = ScriptRunner.tempDir()
        val local = ScriptRunner.tempDir()
        unitFile(etc, "photos.service")
        unitFile(local, "photos.service")
        assertEquals(1, list(f, Systemd.MAX_UNITS, etc, local).units.size)
    }

    @Test fun stopsAtTheLimit() {
        val f = fake()
        val etc = ScriptRunner.tempDir()
        for (i in 0 until 6) unitFile(etc, "svc-$i.service")
        val got = list(f, 3, etc)
        assertEquals(3, got.units.size)
        assertTrue(got.truncated)
    }

    @Test fun withNothingInstalled() {
        val f = fake()
        val got = list(f, Systemd.MAX_UNITS, ScriptRunner.tempDir())
        assertTrue(got.units.isEmpty())
        assertTrue("the listing still says who it ran as", got.asUser.isNotEmpty())
    }

    @Test fun readTheStateSystemdReports() {
        val f = fake()
        val etc = ScriptRunner.tempDir()
        unitFile(etc, "photos.service")
        unitFile(etc, "backup.service")
        props(
            f, "photos.service", "Description=Photo sync", "LoadState=loaded", "ActiveState=active", "SubState=running",
            "UnitFileState=enabled", "FragmentPath=/etc/systemd/system/photos.service", "MainPID=4213",
            "MemoryCurrent=52428800", "NRestarts=2", "Result=success",
            "ActiveEnterTimestampMonotonic=1000000", "InactiveEnterTimestampMonotonic=0",
        )
        props(
            f, "backup.service", "Description=Nightly backup", "LoadState=loaded", "ActiveState=failed", "SubState=failed",
            "UnitFileState=disabled", "FragmentPath=/etc/systemd/system/backup.service", "MainPID=0",
            "MemoryCurrent=[not set]", "Result=exit-code",
            "ActiveEnterTimestampMonotonic=1000000", "InactiveEnterTimestampMonotonic=2000000",
        )
        val by = list(f, Systemd.MAX_UNITS, etc).units.associateBy { it.name }
        val photos = by.getValue("photos.service")
        assertEquals("Photo sync", photos.description)
        assertEquals("running", photos.sub)
        assertEquals("enabled", photos.fileState)
        assertEquals(4213, photos.mainPid)
        assertEquals(2, photos.restarts)
        assertEquals(52428800L, photos.memory)
        assertEquals("/etc/systemd/system/photos.service", photos.path)
        val backup = by.getValue("backup.service")
        assertEquals("failed", backup.active)
        assertEquals("exit-code", backup.result)
        assertEquals(0L, backup.memory)
        assertTrue("the failed unit went down more recently", backup.sinceS < photos.sinceS && photos.sinceS > 0)
    }

    @Test fun markTemplates() {
        val f = fake()
        val etc = ScriptRunner.tempDir()
        unitFile(etc, "tunnel@.service")
        props(f, "tunnel@.service", "LoadState=loaded", "ActiveState=inactive")
        assertTrue(list(f, Systemd.MAX_UNITS, etc).units.single().template)
    }

    @Test fun unitReadsMemoryFromTheCgroupSystemdWillNotAccount() {
        val f = fake()
        props(f, "sand.service", "ActiveState=active", "SubState=running", "MainPID=0", "MemoryCurrent=[not set]", "ControlGroup=/system.slice/sand.service")
        val cg = ScriptRunner.tempDir()
        val proc = ScriptRunner.tempDir()
        val unit = File(cg, "system.slice/sand.service").apply { mkdirs() }
        File(unit, "memory.current").writeText("52428800\n")
        File(unit, "cgroup.procs").writeText("4213\n4290\n")
        val res = ScriptRunner.run(Shell.asUser(Scripts.unit, "sand.service", cg.path, proc.path), path = listOf(f.bin), env = f.env)
        assertEquals(0, res.exitCode)
        val got = Systemd.parseUnit(res.stdout)!!
        assertEquals(52428800L, got.memory)
        assertEquals("cgroup", got.memoryFrom)
        assertEquals(4213, got.mainPid)
    }

    @Test fun timersReadTheirScheduleFromEitherClock() {
        val clock = Systemd.HostClock(uptime = 3600.0, now = 1_700_000_000)
        val calendar = mapOf(
            "Id" to "backup.timer",
            "NextElapseUSecRealtime" to ((clock.now + 7200) * 1_000_000).toString(),
            "NextElapseUSecMonotonic" to "18446744073709551615",
            "LastTriggerUSec" to ((clock.now - 1800) * 1_000_000).toString(),
            "Unit" to "backup.service",
        )
        var u = Systemd.unitFromProps(calendar, clock)!!
        assertTrue(u.timer)
        assertEquals("backup.service", u.triggers)
        assertEquals(7200L, u.nextS)
        assertEquals(1800L, u.lastS)
        u = Systemd.unitFromProps(
            mapOf("Id" to "warmup.timer", "NextElapseUSecRealtime" to "0", "NextElapseUSecMonotonic" to ((3600 + 900) * 1_000_000L).toString(), "Unit" to "warmup.service"),
            clock,
        )!!
        assertEquals(900L, u.nextS)
        assertEquals(0L, u.lastS)
        u = Systemd.unitFromProps(mapOf("Id" to "backup.timer"), clock)!!
        assertEquals(0L, u.nextS)
        assertEquals("", u.triggers)
        u = Systemd.unitFromProps(mapOf("Id" to "photos.service", "Unit" to "photos.socket"), clock)!!
        assertFalse(u.timer)
        assertEquals("", u.triggers)
    }

    @Test fun timerTemplatesAreTemplates() {
        val cases = mapOf("tunnel@.timer" to true, "tunnel@.service" to true, "tunnel@home.timer" to false, "backup.timer" to false)
        for ((n, want) in cases) assertEquals(n, want, Systemd.isTemplate(n))
    }

    @Test fun descriptionsAreNotMistakenForMarkers() {
        val f = fake()
        val etc = ScriptRunner.tempDir()
        unitFile(etc, "odd.service")
        props(f, "odd.service", "Description=@@units is not a section here", "ActiveState=active")
        assertEquals("@@units is not a section here", list(f, Systemd.MAX_UNITS, etc).units.single().description)
    }

    @Test fun actionsReachSystemctl() {
        val f = fake()
        for (a in listOf("start", "stop", "restart", "reload", "enable", "disable")) {
            val res = ScriptRunner.run(Shell.asUser(Scripts.unitAction, "photos.service", a), path = listOf(f.bin), env = f.env)
            assertEquals(0, res.exitCode)
            assertTrue(res.stdout.contains("done"))
        }
        assertEquals(
            "start photos.service\nstop photos.service\nrestart photos.service\nreload photos.service\nenable photos.service\ndisable photos.service\n",
            File(f.state, "actions.log").readText(),
        )
    }

    @Test fun actionCarriesSystemdsRefusal() {
        val f = fake()
        File(f.state, "refuse").writeText("Job for photos.service failed. See 'systemctl status photos.service'.\n")
        val res = ScriptRunner.run(Shell.asUser(Scripts.unitAction, "photos.service", "start"), path = listOf(f.bin), env = f.env)
        assertNotEquals(0, res.exitCode)
        assertFalse(res.stdout.contains("done"))
        assertEquals("Job for photos.service failed. See 'systemctl status photos.service'.", Systemd.error(res, "u", "pi", "could not").message)
    }

    private fun readLog(f: Fake, unit: String, lines: Int, cap: Int, env: Map<String, String> = emptyMap()): UnitLog {
        val res = ScriptRunner.run(Shell.asUser(Scripts.unitLog, unit, lines.toString(), cap.toString()), path = listOf(f.bin), env = f.env + env)
        assertEquals(res.stderr, 0, res.exitCode)
        return Systemd.parseUnitLog(res.stdout, unit, lines)
    }

    @Test fun logReadsTheTail() {
        val f = fake()
        File(f.state, "photos.service").writeText((1..50).joinToString("") { "2026-08-10T03:%02d:00+0000 photos[42]: line $it\n".format(it % 60) })
        val log = readLog(f, "photos.service", 5, Systemd.MAX_LOG_BYTES)
        assertFalse(log.truncated)
        assertTrue(log.content.contains("line 50"))
        assertFalse(log.content.contains("line 45"))
    }

    @Test fun logTruncatesFromTheTop() {
        val f = fake()
        File(f.state, "photos.service").writeText((1..40).joinToString("") { "%03d %s\n".format(it, "x".repeat(40)) })
        val log = readLog(f, "photos.service", 40, 300)
        assertTrue(log.truncated)
        assertTrue(log.content.trim().endsWith("x".repeat(40)))
        for (line in log.content.trim().split('\n')) assertEquals("kept a partial line $line", 44, line.length)
    }

    @Test fun logFallsBackWhenNoHostnameIsUnknown() {
        val f = fake()
        File(f.state, "photos.service").writeText("started\n")
        assertEquals("started", readLog(f, "photos.service", 20, Systemd.MAX_LOG_BYTES).content.trim())
        assertEquals("started", readLog(f, "photos.service", 20, Systemd.MAX_LOG_BYTES, mapOf("FAKE_JOURNAL_MODERN" to "1")).content.trim())
    }

    @Test fun logWithNoEntries() {
        assertTrue(readLog(fake(), "quiet.service", 20, Systemd.MAX_LOG_BYTES).content.contains("No entries"))
    }

    @Test fun cleanUnit() {
        val ok = mapOf(
            "photos.service" to "photos.service", "  photos.service  " to "photos.service", "photos" to "photos.service",
            "tunnel@.service" to "tunnel@.service", "tunnel@home.service" to "tunnel@home.service",
            "my-app_2.service" to "my-app_2.service", "backup.timer" to "backup.timer", "tunnel@.timer" to "tunnel@.timer",
        )
        for ((input, want) in ok) assertEquals(want, Systemd.cleanUnit(input))
        for (bad in listOf(
            "", "photos.socket", "photos.mount", "multi-user.target", "photos.service; rm -rf /", "photos service.service",
            "-photos.service", "../etc/passwd.service", "\$(touch pwned).service", "u".repeat(300) + ".service",
        )) {
            try {
                Systemd.cleanUnit(bad)
                fail("cleanUnit($bad) should fail")
            } catch (_: Invalid) {
            }
        }
    }

    @Test fun actOnlyRunsTheVerbsHostManOffers() {
        for (a in listOf("mask", "isolate", "kill", "poweroff", "", "start; reboot")) {
            try {
                Systemd.actionCommand("photos.service", a)
                fail("$a was allowed")
            } catch (e: Invalid) {
                if (a.isNotEmpty()) assertTrue(e.message!!.contains(a))
            }
        }
    }

    @Test fun unitErrorNamesMissingRoot() {
        val polkit = CommandResult("", "Failed to restart photos.service: Interactive authentication required.", 1)
        val e = Systemd.error(polkit, "chinmay", "pi", "could not restart")
        assertTrue(e is NeedsRoot && e.message!!.contains("sudo") && e.message!!.contains("chinmay"))
        assertEquals("Unit photos.service not found.", Systemd.error(CommandResult("", "Unit photos.service not found.", 1), "chinmay", "pi", "x").message)
    }

    @Test fun sinceSeconds() {
        val cases = mapOf("1000000" to 9999L, "9000000000" to 1000L, "0" to 0L, "" to 0L, "not a number" to 0L, "99000000000000" to 0L)
        for ((s, want) in cases) assertEquals(s, want, Systemd.sinceSeconds(s, 10_000.0))
        assertEquals(0L, Systemd.sinceSeconds("1000000", 0.0))
    }

    @Test fun memoryBytes() {
        val cases = mapOf("52428800" to 52428800L, "0" to 0L, "[not set]" to 0L, "" to 0L, "18446744073709551615" to 0L)
        for ((s, want) in cases) assertEquals(s, want, Systemd.memoryBytes(s))
    }

    @Test fun parseShowBlocksSplitOnId() {
        val units = Systemd.parseShowBlocks(
            listOf("Id=a.service", "ActiveState=active", "Id=b.service", "ActiveState=failed", "", "Id=c.service", "ActiveState=inactive"),
            Systemd.HostClock(0.0, 0),
        )
        assertEquals(listOf("active", "failed", "inactive"), units.map { it.active })
    }

    @Test fun clampLines() {
        val cases = mapOf(0 to Systemd.DEFAULT_LOG_LINES, -5 to Systemd.DEFAULT_LOG_LINES, 1 to Systemd.MIN_LOG_LINES, 200 to 200, 99999 to Systemd.MAX_LOG_LINES)
        for ((n, want) in cases) assertEquals(want, Systemd.clampLines(n))
    }

    @Test fun loadError() {
        val cases = mapOf(
            "org.freedesktop.DBus.Error.InvalidArgs \"Invalid argument\"" to "Invalid argument",
            "org.freedesktop.systemd1.NoSuchUnit \"Unit not found.\"" to "Unit not found.",
            "n/a \"n/a\"" to "n/a", "" to "", "  " to "", "no quotes" to "no quotes", "empty \"\"" to "empty \"\"",
        )
        for ((s, want) in cases) assertEquals(s, want, Systemd.loadError(s))
    }
}
