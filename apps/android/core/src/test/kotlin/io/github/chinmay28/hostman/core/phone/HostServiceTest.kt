package io.github.chinmay28.hostman.core.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Hosts: server/internal/hosts provision_test.go and the service's behaviour
 * around the key — pinning on first contact, refusing a changed one.
 */
class HostServiceTest {
    private val testKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExampleKeyForTests000000000000000000 hostman"
    private val key = SshKey.fromSeed(ByteArray(32) { it.toByte() })

    private fun runAuthorize(home: File, key: String): String {
        val cmd = "HOME=" + Shell.quote(home.path) + "\nexport HOME\n" + Scripts.goFormat(Scripts.authorize, Shell.quote(key))
        val res = ScriptRunner.run(cmd)
        assertEquals(res.stderr, 0, res.exitCode)
        return res.stdout.trim()
    }

    @Test fun authorizeScriptAddsTheKeyExactlyOnce() {
        val home = ScriptRunner.tempDir()
        val authorized = File(home, ".ssh/authorized_keys")
        assertEquals("added", runAuthorize(home, testKey))
        assertEquals(testKey + "\n", authorized.readText())
        assertEquals("already", runAuthorize(home, testKey))
        assertEquals(testKey + "\n", authorized.readText())
        val perms = java.nio.file.Files.getPosixFilePermissions(authorized.toPath())
        assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(perms))
        assertEquals("rwx------", java.nio.file.attribute.PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(File(home, ".ssh").toPath())))
    }

    @Test fun authorizeScriptKeepsExistingKeysIntact() {
        val home = ScriptRunner.tempDir()
        File(home, ".ssh").mkdirs()
        val existing = "ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAABgQCexisting someone@elsewhere"
        File(home, ".ssh/authorized_keys").writeText(existing)
        runAuthorize(home, testKey)
        assertEquals(listOf(existing, testKey), File(home, ".ssh/authorized_keys").readText().trimEnd('\n').split('\n'))
    }

    @Test fun provisionRefusesAnEmptyPassword() {
        val ssh = FakeSsh()
        val res = HostService(MemoryStore(), ssh, { key }).provision(Host(name = "pi", address = "10.0.0.1", username = "pi"), "  ")
        assertFalse(res.ok)
        assertTrue(res.error.isNotEmpty())
        assertEquals(1, res.steps.size)
        assertFalse(res.steps[0].ok)
        assertTrue("no connection is attempted", ssh.auths.isEmpty())
    }

    @Test fun signInHintsExplainARefusedPassword() {
        val h = Host(name = "pi", address = "nakedpi.local", username = "pi")
        var hints = HostService.signInHints(h, AuthFailed("pi", "nakedpi.local:22")).joinToString(" ")
        assertTrue(hints.contains("password for pi"))
        assertTrue(hints.contains("Settings"))
        hints = HostService.signInHints(h, HostKeyChanged("x")).joinToString(" ")
        assertTrue(hints.contains("host's SSH key changed"))
        hints = HostService.signInHints(h, java.io.IOException("no route to host")).joinToString(" ")
        assertTrue(hints.contains("nakedpi.local"))
    }

    @Test fun commandErrorPrefersTheLastStderrLine() {
        assertEquals("sudo: a password is required", HostService.commandError(CommandResult("working\n", "first\nsudo: a password is required\n", 1)))
        assertEquals("chmod: no such file", HostService.commandError(CommandResult("chmod: no such file\n", "", 2)))
        assertEquals("the command failed with exit code 7", HostService.commandError(CommandResult("", "", 7)))
    }

    @Test fun sudoErrors() {
        assertEquals("sudo did not accept that password", HostService.sudoError("Sorry, try again.", "pi"))
        assertEquals("pi is not a sudoer on this host", HostService.sudoError("pi is not in the sudoers file.", "pi"))
        assertEquals("sudo is not installed on this host", HostService.sudoError("sh: sudo: command not found", "pi"))
        assertEquals("something else", HostService.sudoError("something else", "pi"))
    }

    private val probeOut = "@@facts\nnakedpi\n6.6\naarch64\nDebian\n@@sudo\nyes\n@@cpu1\ncpu 1 0 0 1 0\n@@cpu2\ncpu 2 0 0 2 0\n"

    @Test fun provisionAuthorizesTheKeyThenProvesIt() {
        val store = MemoryStore()
        val h = store.createHost(Host(name = "pi", address = "10.0.0.1", username = "pi"))
        val ssh = FakeSsh(answer = { cmd, _ ->
            when {
                cmd.contains("authorized_keys") -> CommandResult("added\n", "", 0)
                cmd.contains("@@facts") -> CommandResult(probeOut, "", 0)
                else -> CommandResult("", "", 0)
            }
        })
        val res = HostService(store, ssh, { key }).provision(h, "hunter2")
        assertTrue(res.error, res.ok)
        assertTrue(res.sudoOk)
        assertEquals(
            listOf("Signed in as pi", "Authorized HostMan's key", "Enabled passwordless sudo", "Connected with HostMan's key"),
            res.steps.map { it.name },
        )
        assertEquals(SshAuth.Password("hunter2"), ssh.auths[0])
        assertTrue("the second connection is the key's", ssh.auths[1] is SshAuth.Key)
        assertTrue("the phone's own key is the one authorized", ssh.commands[0].contains(key.authorizedKey))
        assertEquals("the password reaches sudo on stdin, never a command line", "hunter2\n", ssh.stdins[1])
        assertFalse(ssh.commands.any { it.contains("hunter2") })
        assertEquals("the host key is pinned at first contact", ssh.presentedKey, store.host(h.id)!!.hostKey)
        assertEquals(HostStatus.ONLINE, store.host(h.id)!!.status)
    }

    @Test fun aChangedHostKeyIsAnErrorNotAnOutage() {
        val store = MemoryStore()
        val h = store.createHost(Host(name = "pi", address = "10.0.0.1", username = "pi", hostKey = "ssh-ed25519 AAAAold"))
        val res = HostService(store, FakeSsh(), { key }).test(h)
        assertFalse(res.ok)
        assertEquals(listOf(HostService.KEY_CHANGED_HINT), res.hints)
        assertEquals(HostStatus.ERROR, store.host(h.id)!!.status)
    }

    @Test fun testReportsMissingSudo() {
        val store = MemoryStore()
        val h = store.createHost(Host(name = "pi", address = "10.0.0.1", username = "pi"))
        val ssh = FakeSsh(answer = { _, _ -> CommandResult(probeOut.replace("@@sudo\nyes", "@@sudo\nno"), "", 0) })
        val res = HostService(store, ssh, { key }).test(h)
        assertTrue(res.ok)
        assertFalse(res.sudoOk)
        assertTrue(res.hints.single().contains("Passwordless sudo is not enabled for pi"))
        assertEquals("nakedpi", store.host(h.id)!!.hostname)
        assertTrue(store.latestSample(h.id) != null)
    }

    /** store.MarkHostOnline/Failed/SentDown: a host the phone sent down says so through the failures that follow. */
    @Test fun aHostSentDownKeepsItsNotice() {
        val h = Host(name = "pi", address = "a", username = "u")
        val down = h.sentDown("pi is going to sleep.", at = 1_000)
        assertEquals(HostStatus.OFFLINE, down.status)
        val failed = down.failed(HostStatus.OFFLINE, "dial tcp: timeout")
        assertEquals("pi is going to sleep.", failed.lastError)
        assertEquals("a changed key is news whatever came before", "host key changed", down.failed(HostStatus.ERROR, "host key changed").lastError)
        // Answering inside the grace period, before any failure, is a host still on its way down.
        assertEquals("pi is going to sleep.", down.online(HostFacts(), at = 1_000 + 60_000).downNotice)
        assertEquals("", down.online(HostFacts(), at = 1_000 + Host.DOWN_NOTICE_GRACE_MS + 1).downNotice)
        // Once a failure has been seen, the next answer ends it however soon it comes.
        assertEquals("", failed.online(HostFacts(), at = 1_001).downNotice)
    }
}
