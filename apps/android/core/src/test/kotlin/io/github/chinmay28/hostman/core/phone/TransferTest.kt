package io.github.chinmay28.hostman.core.phone

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TransferTest {
    private fun sample(): MemoryStore {
        val s = MemoryStore()
        val h = s.createHost(Host(name = "nakedpi", address = "nakedpi.local", username = "chinmay", hostKey = "ssh-ed25519 AAAAkey", wakeMac = "a8:a1:59:0c:1f:2e"))
        val a = s.createApp(
            App(
                name = "CountRoster", description = "tracker",
                installCommand = "curl -fsSL https://example.com/q.sh | sudo bash -s -- --port {{port}}",
                uninstallCommand = "curl -fsSL https://example.com/q.sh | sudo bash -s -- --uninstall",
                params = listOf(Param("port", "Port", "8787", "where it listens", true)),
                healthType = Health.HTTP, healthTarget = "http://{HOST}:{PORT}/",
            ),
        )
        s.upsertInstallation(a.id, h.id, mapOf("port" to "8787"), null, 0)
        return s
    }

    @Test fun anExportImportsWhole() {
        val text = Transfer.write(Transfer.bundleOf(sample()), 0)
        val j = JSONObject(text)
        assertEquals("hostman-export", j.getString("format"))
        assertEquals(1, j.getInt("version"))
        val into = MemoryStore()
        val report = Transfer.importInto(into, Transfer.read(text), 0)
        assertEquals(ImportReport(1, 0, 1, 0, 1, emptyList()), report)
        val h = into.hosts().single()
        assertEquals("ssh-ed25519 AAAAkey", h.hostKey)
        assertEquals("a8:a1:59:0c:1f:2e", h.wakeMac)
        val a = into.apps().single()
        assertEquals(Param("port", "Port", "8787", "where it listens", true), a.params.single())
        assertEquals("http://{HOST}:{PORT}/", a.healthTarget)
        assertEquals(mapOf("port" to "8787"), into.installations().single().params)
    }

    /** What three GET requests to a server return imports as it is: the file is the server's API shapes. */
    @Test fun aServersOwnListsImport() {
        val hosts = JSONArray("""[{"id":4,"name":"nakedpi","address":"192.168.2.123","port":22,"username":"pi","status":"online","isSelf":true,"wakeMac":""}]""")
        val apps = JSONArray("""[{"id":2,"name":"HomeAPI","description":"","installCommand":"curl -fsSL https://x/q.sh | sudo bash","uninstallCommand":"","params":[],"healthType":"systemd","healthTarget":"homeapi.service","selfUpdate":false,"forwardPort":0}]""")
        val installs = JSONArray("""[{"id":9,"appId":2,"hostId":4,"params":{},"appName":"HomeAPI","hostName":"nakedpi"}]""")
        val into = MemoryStore()
        val report = Transfer.importInto(into, Transfer.fromLists(hosts, apps, installs), 0)
        assertEquals(1, report.hostsAdded)
        assertEquals(1, report.installationsAdded)
        assertEquals("", into.hosts().single().hostKey)
    }

    @Test fun anImportNeverOverwrites() {
        val into = sample()
        into.updateHost(into.hosts().single().copy(address = "10.0.0.9", hostKey = ""))
        val report = Transfer.importInto(into, Transfer.bundleOf(sample()), 0)
        assertEquals(1, report.hostsKept)
        assertEquals(1, report.appsKept)
        assertEquals("10.0.0.9", into.hosts().single().address)
        assertEquals("a key is only taken for the same address", "", into.hosts().single().hostKey)
        assertTrue(report.summary.contains("already here"))
    }

    @Test fun badAppsAreReportedNotSaved() {
        val b = Bundle(emptyList(), listOf(App(name = "bad", installCommand = "echo \"{{port}}\"")), emptyList())
        val report = Transfer.importInto(MemoryStore(), b, 0)
        assertEquals(0, report.appsAdded)
        assertTrue(report.problems.single().contains("remove the quotes"))
    }

    @Test fun refusesWhatItCannotRead() {
        for (bad in listOf("nope", """{"format":"something-else","hosts":[]}""", """{"format":"hostman-export","version":99,"hosts":[]}""", "{}")) {
            try {
                Transfer.read(bad)
                fail("read($bad) should fail")
            } catch (_: Invalid) {
            }
        }
    }
}
