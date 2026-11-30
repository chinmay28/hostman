package io.github.chinmay28.hostman.core.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Deployments as deploy.Runner records them: the log, the verdict, and the installation it leaves. */
class DeployerTest {
    private val key = SshKey.fromSeed(ByteArray(32))
    private var now = 1_000_000L

    private class Env(val store: MemoryStore, val ssh: FakeSsh, val deployer: Deployer, val app: App, val host: Host)

    private fun env(code: Int = 0): Env {
        val store = MemoryStore()
        val ssh = FakeSsh(answer = { _, _ -> CommandResult("", "", code) })
        ssh.streamed = listOf("Installing…\n", "done\n")
        val hosts = HostService(store, ssh, { key }) { now }
        val app = store.createApp(
            App(name = "CountRoster", installCommand = "install --port {{port}}", uninstallCommand = "remove --port {{port}}", params = listOf(Param("port", "Port", "8787"))),
        )
        val host = store.createHost(Host(name = "nakedpi", address = "192.168.2.123", username = "chinmay"))
        return Env(store, ssh, Deployer(store, hosts) { now }, app, host)
    }

    @Test fun aSuccessfulDeployRecordsAnInstallation() {
        val e = env()
        val dep = e.deployer.start(Deploy.INSTALL, e.app.id, e.host.id, mapOf("port" to "9000"))
        assertEquals("install --port 9000", dep.command)
        assertTrue(e.deployer.isRunning(e.app.id, e.host.id))
        now += 12_000
        val done = e.deployer.execute(dep, Cancel())
        assertEquals(Deploy.SUCCEEDED, done.status)
        assertEquals(0, done.exitCode)
        assertEquals(
            "==> Deploying CountRoster to nakedpi (chinmay@192.168.2.123)\n$ install --port 9000\n\nInstalling…\ndone\n\n==> Succeeded in 12s\n",
            done.log,
        )
        assertTrue("the command goes over with the prelude", e.ssh.commands.last().startsWith("set -o pipefail"))
        val inst = e.store.findInstallation(e.app.id, e.host.id)!!
        assertEquals(mapOf("port" to "9000"), inst.params)
        assertEquals(dep.id, inst.lastDeploymentId)
        assertTrue(!e.deployer.isRunning(e.app.id, e.host.id))
    }

    @Test fun aFailingCommandFailsTheDeploy() {
        val e = env(code = 3)
        val done = e.deployer.execute(e.deployer.start(Deploy.INSTALL, e.app.id, e.host.id, emptyMap()), Cancel())
        assertEquals(Deploy.FAILED, done.status)
        assertEquals(3, done.exitCode)
        assertEquals("install command exited with status 3", done.error)
        assertTrue(done.log.endsWith("\n==> Failed: install command exited with status 3\n"))
        assertNull(e.store.findInstallation(e.app.id, e.host.id))
    }

    @Test fun anUnreachableHostSaysSo() {
        val e = env()
        e.ssh.refuse = { _, _ -> java.io.IOException("connect to 192.168.2.123:22: timed out") }
        val done = e.deployer.execute(e.deployer.start(Deploy.INSTALL, e.app.id, e.host.id, emptyMap()), Cancel())
        assertEquals(Deploy.FAILED, done.status)
        assertTrue(done.log.contains("!! Could not connect: connect to 192.168.2.123:22: timed out\n"))
    }

    @Test fun cancelStopsIt() {
        val e = env()
        val cancel = Cancel()
        e.ssh.duringStream = { cancel.cancel() }
        val done = e.deployer.execute(e.deployer.start(Deploy.INSTALL, e.app.id, e.host.id, emptyMap()), cancel)
        assertEquals(Deploy.CANCELED, done.status)
        assertTrue(done.log.endsWith("\n==> Canceled\n"))
    }

    @Test fun aSecondDeployOfTheSamePairIsRefused() {
        val e = env()
        e.deployer.start(Deploy.INSTALL, e.app.id, e.host.id, emptyMap())
        try {
            e.deployer.start(Deploy.INSTALL, e.app.id, e.host.id, emptyMap())
            fail("expected AlreadyRunning")
        } catch (_: AlreadyRunning) {
        }
    }

    @Test fun uninstallForgetsTheInstallationAndUsesItsParams() {
        val e = env()
        e.deployer.execute(e.deployer.start(Deploy.INSTALL, e.app.id, e.host.id, mapOf("port" to "9000")), Cancel())
        val dep = e.deployer.startUninstall(e.store.findInstallation(e.app.id, e.host.id)!!)
        assertEquals("remove --port 9000", dep.command)
        val done = e.deployer.execute(dep, Cancel())
        assertTrue(done.log.startsWith("==> Uninstalling CountRoster from nakedpi"))
        assertTrue(done.log.contains("==> Removed from nakedpi in 0s"))
        assertNull(e.store.findInstallation(e.app.id, e.host.id))
    }

    @Test fun aFailedUninstallKeepsTheInstallation() {
        val e = env()
        e.deployer.execute(e.deployer.start(Deploy.INSTALL, e.app.id, e.host.id, emptyMap()), Cancel())
        e.ssh.answer = { _, _ -> CommandResult("", "", 1) }
        e.deployer.execute(e.deployer.startUninstall(e.store.findInstallation(e.app.id, e.host.id)!!), Cancel())
        assertTrue(e.store.findInstallation(e.app.id, e.host.id) != null)
    }

    @Test fun anAppWithNoUninstallCommandCannotBeUninstalled() {
        val e = env()
        e.store.updateApp(e.app.copy(uninstallCommand = ""))
        try {
            e.deployer.start(Deploy.UNINSTALL, e.app.id, e.host.id, emptyMap())
            fail("expected a refusal")
        } catch (ex: Invalid) {
            assertEquals("this app has no uninstall command", ex.message)
        }
    }

    @Test fun theLogIsCapped() {
        val log = DeployLog(max = 10)
        log.append("12345")
        log.append("678901234")
        log.append("more")
        assertEquals("1234567890\n[output truncated]\n", log.text())
    }

    @Test fun durationsReadAsGoPrintsThem() {
        assertEquals("0s", Deployer.goDuration(0))
        assertEquals("45s", Deployer.goDuration(45))
        assertEquals("1m0s", Deployer.goDuration(60))
        assertEquals("2m5s", Deployer.goDuration(125))
        assertEquals("1h0m3s", Deployer.goDuration(3603))
    }
}
