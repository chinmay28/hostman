package io.github.chinmay28.hostman.core.phone

import org.junit.Assert.assertEquals
import org.junit.Test

/** server/internal/deploy/ports_test.go, version_test.go and url_test.go. */
class InstallFactsTest {
    private fun inst(type: String = Health.NONE, target: String = "", address: String = "", params: Map<String, String> = emptyMap()) =
        Installation(appId = 1, hostId = 1, healthType = type, healthTarget = target, hostAddress = address, params = params)

    @Test fun ports() {
        val cases = listOf(
            inst(Health.HTTP, "http://{{host}}:8899/api/health", "nakedpi.local") to listOf(8899),
            inst(Health.HTTP, "http://{HOST}.local:8123/", "pi5.local") to listOf(8123),
            inst(Health.HTTP, "http://{{host}}:{{port}}/", "192.168.2.123", mapOf("port" to "8787")) to listOf(8787),
            inst(Health.SYSTEMD, "countroster.service", params = mapOf("port" to "3000")) to listOf(3000),
            inst(Health.HTTP, "http://{{host}}:{{http_port}}/healthz", "pi", mapOf("http_port" to "8080", "httpsPort" to "8443", "PORT" to "8080")) to listOf(8080, 8443),
            inst(Health.HTTP, "https://{{host}}/", "pi.local") to listOf(443),
            inst(Health.HTTP, "http://{{host}}:{{port}}/", "pi.local") to emptyList(),
            inst(params = mapOf("port" to "not-a-number", "support" to "yes", "backport" to "99999", "timeout" to "30")) to emptyList(),
            inst(params = mapOf("ref" to "main")) to emptyList(),
            inst(Health.HTTP, "http://{{host}}:8899/api/health", "127.0.0.1", mapOf("ref" to "main")) to listOf(8899),
        )
        for ((i, want) in cases) assertEquals(i.toString(), want, InstallFacts.ports(i))
    }

    @Test fun version() {
        val cases = listOf(
            mapOf("version" to "1.4.0") to "1.4.0",
            mapOf("ref" to "v1.2.3") to "v1.2.3",
            mapOf("port" to "8080", "imageTag" to "2026.08.1") to "2026.08.1",
            mapOf("ref" to "main", "app_version" to "3.1", "commit" to "b0f4c1a") to "3.1",
            mapOf("version" to "2.0", "chart_version" to "0.9") to "2.0",
            mapOf("ref" to "main") to "main",
            mapOf("ref" to "9f2b1c4d5e6a7b8c9d0e1f2a3b4c5d6e7f8a9b0c") to "9f2b1c4",
            mapOf("commit" to "b0f4c1a") to "b0f4c1a",
            mapOf("version" to "  ") to "",
            mapOf("release_notes" to "the one where deploys got faster") to "",
            mapOf("conversion" to "yes", "reftype" to "git", "port" to "8899") to "",
            mapOf("port" to "8787") to "",
            mapOf("ref" to "v1.0.42") to "v1.0.42",
        )
        for ((params, want) in cases) assertEquals(params.toString(), want, InstallFacts.version(inst(params = params)))
    }

    @Test fun url() {
        val cases = listOf(
            inst(Health.HTTP, "http://{{host}}:8899/api/health", "nakedpi.local") to "http://nakedpi.local:8899/",
            inst(Health.HTTP, "http://{{host}}:{{port}}/", "192.168.2.123", mapOf("port" to "8787")) to "http://192.168.2.123:8787/",
            inst(Health.HTTP, "https://{{host}}/healthz", "photos.example.com") to "https://photos.example.com/",
            inst(Health.HTTP, "https://{{host}}:443/", "photos.example.com") to "https://photos.example.com/",
            inst(Health.HTTP, "http://{HOST}.local:8123/", "nakedpi.local") to "http://nakedpi.local:8123/",
            inst(Health.SYSTEMD, "countroster.service", "nakedpi.local", mapOf("port" to "3000")) to "http://nakedpi.local:3000/",
            inst(address = "pi", params = mapOf("http_port" to "8080", "httpsPort" to "8443")) to "http://pi:8080/",
            inst(address = "pi", params = mapOf("port" to "443")) to "https://pi/",
            inst(address = "fd00::1", params = mapOf("port" to "8080")) to "http://[fd00::1]:8080/",
            inst(Health.HTTP, "http://{{host}}:{{port}}/", "pi.local") to "",
            inst(Health.SYSTEMD, "backup.service", "pi.local", mapOf("ref" to "main")) to "",
            inst(Health.HTTP, "ftp://{{host}}:21/", "pi.local") to "",
            inst(params = mapOf("port" to "8080")) to "",
            inst(Health.HTTP, "http://{{host}}:8899/api/health", "127.0.0.1", mapOf("ref" to "main")) to "http://127.0.0.1:8899/",
        )
        for ((i, want) in cases) assertEquals(i.toString(), want, InstallFacts.url(i))
    }
}
