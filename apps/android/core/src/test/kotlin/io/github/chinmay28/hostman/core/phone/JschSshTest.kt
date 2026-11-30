package io.github.chinmay28.hostman.core.phone

import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.net.Socket

/**
 * The phone's SSH against a real OpenSSH server, where the build machine has
 * one (/usr/sbin/sshd, run as the current user on a loopback port with a
 * config of its own). Skipped elsewhere; everything else in the suite uses
 * FakeSsh. This is the one place the JSch side, the key format and the probe
 * script meet a real host.
 */
class JschSshTest {
    companion object {
        private val key = SshKey.generate()
        private var sshd: Process? = null
        private var port = 0
        private lateinit var dir: File
        private lateinit var ed25519HostKey: String
        private lateinit var ecdsaHostKey: String
        private val user = System.getProperty("user.name")

        @BeforeClass @JvmStatic fun start() {
            if (!File("/usr/sbin/sshd").canExecute() || !File("/usr/bin/ssh-keygen").canExecute()) return
            dir = ScriptRunner.tempDir()
            for (t in listOf("ed25519", "ecdsa")) {
                ProcessBuilder("ssh-keygen", "-q", "-t", t, "-N", "", "-f", File(dir, "host_$t").path).start().waitFor()
            }
            ed25519HostKey = File(dir, "host_ed25519.pub").readText().trim().split(' ').take(2).joinToString(" ")
            ecdsaHostKey = File(dir, "host_ecdsa.pub").readText().trim().split(' ').take(2).joinToString(" ")
            File(dir, "authorized_keys").writeText(key.authorizedKey + "\n")
            port = ServerSocket(0).use { it.localPort }
            File(dir, "sshd_config").writeText(
                """
                Port $port
                ListenAddress 127.0.0.1
                HostKey ${dir.path}/host_ed25519
                HostKey ${dir.path}/host_ecdsa
                AuthorizedKeysFile ${dir.path}/authorized_keys
                PasswordAuthentication no
                KbdInteractiveAuthentication no
                PermitRootLogin yes
                StrictModes no
                UsePAM no
                PidFile ${dir.path}/sshd.pid
                """.trimIndent() + "\n",
            )
            File("/run/sshd").mkdirs()
            sshd = ProcessBuilder("/usr/sbin/sshd", "-D", "-e", "-f", File(dir, "sshd_config").path)
                .redirectErrorStream(true).redirectOutput(File(dir, "sshd.log")).start()
            repeat(100) {
                if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) {
                    // An sshd that starts but cannot sign this user in (no
                    // privilege to, on some CI runners) is no sshd for these tests.
                    if (runCatching { JschSsh().connect(SshTarget("127.0.0.1", port, user, ""), SshAuth.Key(key)).close() }.isFailure) {
                        System.err.println("sshd would not sign us in; skipping: " + File(dir, "sshd.log").readText().takeLast(500))
                        stop()
                        sshd = null
                    }
                    return
                }
                Thread.sleep(50)
            }
        }

        @AfterClass @JvmStatic fun stop() {
            sshd?.destroy()
        }
    }

    private fun up() = assumeTrue("no sshd on this machine", sshd?.isAlive == true)

    private fun connect(hostKey: String = "", k: SshKey = key) = JschSsh().connect(SshTarget("127.0.0.1", port, user, hostKey), SshAuth.Key(k))

    @Test fun runsCommandsAndReportsTheirStatus() {
        up()
        connect().use { s ->
            assertEquals(CommandResult("out\n", "err\n", 3), s.run("echo out; echo err >&2; exit 3"))
            assertEquals("hunter2", s.run("cat", "hunter2").stdout)
            assertEquals("a command reading stdin is not left waiting", CommandResult("", "", 0), s.run("cat"))
        }
    }

    @Test fun streamsAsItGoes() {
        up()
        val seen = StringBuilder()
        val code = connect().use { it.stream("echo one; sleep 0.2; echo two >&2; exit 4", { c -> seen.append(c) }, Cancel()) }
        assertEquals(4, code)
        assertEquals("one\ntwo\n", seen.toString())
    }

    @Test fun cancelEndsTheCommand() {
        up()
        val cancel = Cancel()
        val started = System.currentTimeMillis()
        val code = connect().use { it.stream("echo go; sleep 30", { cancel.cancel() }, cancel) }
        assertEquals(-1, code)
        assertTrue(System.currentTimeMillis() - started < 10_000)
    }

    @Test fun trustsOnFirstUseThenOnlyThatKey() {
        up()
        val first = connect().use { it.hostKey }
        assertTrue(first.startsWith("ssh-ed25519 "))
        assertTrue(JschSsh.sameKey(first, ed25519HostKey))
        connect(hostKey = "$first hostman").close()
        try {
            connect(hostKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOmc3H5Z2jWlRhbRrTGa4whlVZqjQw8sxQYCMeI4Wd3q").close()
            fail("a different key was accepted")
        } catch (_: HostKeyChanged) {
        }
    }

    /** A host the Go server pinned with its ECDSA key is still the same host to the phone. */
    @Test fun aPinnedEcdsaKeyIsAskedForByName() {
        up()
        assertTrue(JschSsh.sameKey(connect(hostKey = ecdsaHostKey).use { it.hostKey }, ecdsaHostKey))
    }

    @Test fun anUnauthorizedKeyIsAnAuthFailure() {
        up()
        try {
            connect(k = SshKey.generate()).close()
            fail("an unknown key signed in")
        } catch (_: AuthFailed) {
        }
    }

    @Test fun nobodyListeningIsAnIoError() {
        val closed = ServerSocket(0).use { it.localPort }
        try {
            JschSsh(2_000).connect(SshTarget("127.0.0.1", closed, "x", ""), SshAuth.Key(key)).close()
            fail("connected to nothing")
        } catch (e: java.io.IOException) {
            assertTrue(e.message!!.startsWith("connect to 127.0.0.1:$closed"))
        }
    }

    /** The server's probe script, run on a real Linux machine and read back. */
    @Test fun probesARealHost() {
        up()
        val store = MemoryStore()
        val h = store.createHost(Host(name = "here", address = "127.0.0.1", port = port, username = user))
        val p = HostService(store, JschSsh(), { key }).probe(h)
        assertTrue(p.facts.hostname.isNotEmpty())
        assertTrue(p.sample.memTotal > 0)
        assertTrue(p.sample.disks.isNotEmpty())
        val saved = store.host(h.id)!!
        assertEquals(HostStatus.ONLINE, saved.status)
        assertTrue("the host key is pinned", saved.hostKey.isNotEmpty())
    }

    /** A deployment end to end: the prelude, the stream, the verdict, the installation. */
    @Test fun deploysOverRealSsh() {
        up()
        val store = MemoryStore()
        val h = store.createHost(Host(name = "here", address = "127.0.0.1", port = port, username = user))
        val app = store.createApp(App(name = "echo", installCommand = "printf 'installing %s\\n' {{what}} | cat", params = listOf(Param("what", default = "a b"))))
        val d = Deployer(store, HostService(store, JschSsh(), { key }))
        val done = d.execute(d.start(Deploy.INSTALL, app.id, h.id, emptyMap()), Cancel())
        assertEquals(done.log, Deploy.SUCCEEDED, done.status)
        assertTrue(done.log.contains("\ninstalling a b\n"))
        assertTrue(store.findInstallation(app.id, h.id) != null)

        val failing = store.createApp(App(name = "pipefail", installCommand = "false | cat"))
        assertEquals("pipefail fails the deploy", Deploy.FAILED, d.execute(d.start(Deploy.INSTALL, failing.id, h.id, emptyMap()), Cancel()).status)
    }
}
