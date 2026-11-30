package io.github.chinmay28.hostman.core.phone

import org.junit.Assert.assertEquals
import org.junit.Test

/** deploy.Checker's verdicts. */
class HealthCheckerTest {
    private val key = SshKey.fromSeed(ByteArray(32))

    private fun setup(type: String, target: String, http: (String) -> Int = { 200 }, ssh: FakeSsh = FakeSsh()): Triple<MemoryStore, HealthChecker, Installation> {
        val store = MemoryStore()
        val app = store.createApp(App(name = "a", installCommand = "x", healthType = type, healthTarget = target))
        val host = store.createHost(Host(name = "pi5", address = "pi5.local", username = "u", status = HostStatus.ONLINE))
        store.upsertInstallation(app.id, host.id, mapOf("port" to "8123"), null, 0)
        val checker = HealthChecker(store, HostService(store, ssh, { key }), http)
        return Triple(store, checker, store.findInstallation(app.id, host.id)!!)
    }

    @Test fun httpPassesOnTwoAndThreeHundreds() {
        var asked = ""
        val (store, c, inst) = setup(Health.HTTP, "http://{HOST}:{PORT}/", { asked = it; 302 })
        assertEquals(Health.PASSING to "HTTP 302 from http://pi5.local:8123/", c.checkAndRecord(inst))
        assertEquals("http://pi5.local:8123/", asked)
        assertEquals(Health.PASSING, store.installation(inst.id)!!.healthStatus)
    }

    @Test fun httpFailsOnErrorsAndRefusals() {
        assertEquals(Health.FAILING to "HTTP 500 from http://pi5.local:8123/", setup(Health.HTTP, "http://{HOST}:{PORT}/", { 500 }).let { it.second.check(it.third, it.first.host(it.third.hostId)) })
        val (s, c, i) = setup(Health.HTTP, "http://{HOST}:{PORT}/", { throw java.net.ConnectException("Connection refused") })
        assertEquals(Health.FAILING to "Connection refused", c.check(i, s.host(i.hostId)))
    }

    @Test fun systemdAsksIsActive() {
        val ssh = FakeSsh(answer = { _, _ -> CommandResult("active\n", "", 0) })
        val (s, c, i) = setup(Health.SYSTEMD, "countroster.service", ssh = ssh)
        assertEquals(Health.PASSING to "countroster.service is active", c.check(i, s.host(i.hostId)))
        assertEquals("systemctl is-active -- countroster.service", ssh.commands.single())
        ssh.answer = { _, _ -> CommandResult("failed\n", "", 3) }
        assertEquals(Health.FAILING to "countroster.service is failed", c.check(i, s.host(i.hostId)))
    }

    @Test fun nothingToCheckAndNobodyToAsk() {
        val (s, c, i) = setup(Health.NONE, "")
        assertEquals(Health.UNCHECKED to "no health check configured", c.check(i, s.host(i.hostId)))
        val (s2, c2, i2) = setup(Health.HTTP, "http://{HOST}/")
        assertEquals(Health.UNKNOWN to "host is offline", c2.check(i2, s2.host(i2.hostId)!!.copy(status = HostStatus.OFFLINE)))
    }

    @Test fun anAppMidDeployKeepsItsLastAnswer() {
        val store = MemoryStore()
        val (_, _, inst) = setup(Health.HTTP, "http://{HOST}/")
        val c = HealthChecker(store, HostService(store, FakeSsh(), { key }), { 500 }, running = { _, _ -> true })
        assertEquals(Health.UNKNOWN to "a deployment is running", c.checkAndRecord(inst))
    }
}
