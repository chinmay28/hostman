package io.github.chinmay28.hostman.core.phone

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * The scripts the phone runs are the server's, byte for byte: each resource is
 * compared with the Go constant it was copied from. A change to either side
 * fails here until the other side has it too (copy the constant's value into
 * the resource; `+` joins and named constants are resolved as Go would).
 */
class ScriptsTest {
    private val repo = File(System.getProperty("hostman.repo") ?: "../..")

    private fun go(file: String, name: String): String = GoConst(File(repo, "server/internal/$file").readText()).value(name)

    @Test fun probe() = assertEquals(go("metrics/collect.go", "probeScript"), Scripts.probe)
    @Test fun units() = assertEquals(go("hostops/systemd.go", "unitListScript"), Scripts.units)
    @Test fun unit() = assertEquals(go("hostops/systemd.go", "showScript"), Scripts.unit)
    @Test fun unitAction() = assertEquals(go("hostops/systemd.go", "actionScript"), Scripts.unitAction)
    @Test fun unitLog() = assertEquals(go("hostops/systemd.go", "logScript"), Scripts.unitLog)
    @Test fun power() = assertEquals(go("hostops/power.go", "powerScript"), Scripts.power)
    @Test fun armWake() = assertEquals(go("hostops/power.go", "armWakeScript"), Scripts.armWake)
    @Test fun authorize() = assertEquals(go("hosts/provision.go", "authorizeScript"), Scripts.authorize)
    @Test fun sudoers() = assertEquals(go("hosts/provision.go", "sudoersScript"), Scripts.sudoers)

    /** The paths and limits the scripts are handed are the server's too. */
    @Test fun arguments() {
        val systemd = File(repo, "server/internal/hostops/systemd.go").readText()
        assertEquals(true, systemd.contains("var unitDirs = []string{\"/etc/systemd/system\", \"/usr/local/lib/systemd/system\"}"))
        assertEquals(true, systemd.contains("MaxUnits = ${Systemd.MAX_UNITS}\n"))
        assertEquals(true, systemd.contains("MaxLogBytes = 256 << 10"))
        val power = File(repo, "server/internal/hostops/power.go").readText()
        assertEquals(true, power.contains("const PowerStateFile = \"${Power.STATE_FILE}\""))
        assertEquals(true, power.contains("routeFile = \"${Power.ROUTE_FILE}\""))
        assertEquals(true, power.contains("netSysDir = \"${Power.NET_SYS_DIR}\""))
    }

    @Test fun goFormat() {
        assertEquals("a 'x' b % c 'x'", Scripts.goFormat("a %[1]s b %% c %[1]s", "'x'"))
    }
}

/** Just enough of Go to read a string constant: raw and interpreted literals, `+`, and other constants. */
class GoConst(private val src: String) {
    fun value(name: String): String {
        val m = Regex("(?m)^(?:const\\s+|\\t)" + Regex.escape(name) + "\\s*=\\s*").find(src) ?: error("no constant $name")
        var i = m.range.last + 1
        val out = StringBuilder()
        while (true) {
            while (src[i] == ' ' || src[i] == '\t' || src[i] == '\n') i++
            when {
                src[i] == '`' -> {
                    val end = src.indexOf('`', i + 1)
                    out.append(src, i + 1, end)
                    i = end + 1
                }
                src[i] == '"' -> {
                    var j = i + 1
                    while (src[j] != '"') {
                        if (src[j] == '\\') {
                            out.append(
                                when (src[j + 1]) {
                                    'n' -> '\n'
                                    't' -> '\t'
                                    else -> src[j + 1]
                                },
                            )
                            j += 2
                        } else {
                            out.append(src[j++])
                        }
                    }
                    i = j + 1
                }
                src[i].isLetter() || src[i] == '_' -> {
                    val id = Regex("[A-Za-z_][A-Za-z0-9_]*").find(src, i)!!.value
                    out.append(value(id))
                    i += id.length
                }
                else -> error("cannot read $name")
            }
            while (src[i] == ' ' || src[i] == '\t') i++
            if (src[i] == '+') {
                i++
                continue
            }
            return out.toString()
        }
    }
}

class WakeConstantsTest {
    @Test fun matchTheServer() {
        val repo = File(System.getProperty("hostman.repo") ?: "../..")
        val wol = File(repo, "server/internal/wol/wol.go").readText()
        val repeat = File(repo, "server/internal/wol/repeat.go").readText()
        assertEquals(true, wol.contains("const Port = ${WakeOnLan.PORT}\n"))
        val want = WakeOnLan.repeatsMs.joinToString(", ") { "${it / 1000} * time.Second" }
        assertEquals(true, repeat.contains("var Repeats = []time.Duration{$want}"))
    }
}
