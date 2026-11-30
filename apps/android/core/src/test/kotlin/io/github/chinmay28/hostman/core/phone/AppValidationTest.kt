package io.github.chinmay28.hostman.core.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** api.appInput.normalize: what an app form may save, in the server's words. */
class AppValidationTest {
    private val base = App(name = " CountRoster ", installCommand = " curl -fsSL https://x/q.sh | sudo bash -s -- --port {{port}} ", params = listOf(Param(" port ", "", " 8787 ")))

    private fun refused(app: App, says: String) {
        try {
            AppValidation.normalize(app)
            fail("expected a refusal saying $says")
        } catch (e: Invalid) {
            assertTrue("${e.message} should say $says", e.message!!.contains(says))
        }
    }

    @Test fun trimsAndDefaults() {
        val a = AppValidation.normalize(base)
        assertEquals("CountRoster", a.name)
        assertEquals("curl -fsSL https://x/q.sh | sudo bash -s -- --port {{port}}", a.installCommand)
        assertEquals(Param("port", "port", "8787"), a.params.single())
        assertEquals(Health.NONE, a.healthType)
    }

    @Test fun refusals() {
        refused(base.copy(name = " "), "name is required")
        refused(base.copy(installCommand = ""), "an install command is required")
        refused(base.copy(params = listOf(Param("1port"))), "parameter names must start with a letter")
        refused(base.copy(params = listOf(Param("port"), Param("port"))), "duplicate parameter: port")
        refused(base.copy(healthType = Health.HTTP), "an HTTP health check needs a URL")
        refused(base.copy(healthType = Health.HTTP, healthTarget = "pi:8787"), "must start with http:// or https://")
        refused(base.copy(healthType = Health.SYSTEMD), "a systemd health check needs a unit name")
        refused(base.copy(healthType = "ping"), "health check type must be none, http or systemd")
        refused(base.copy(installCommand = "install --port \"{{port}}\""), "install command: remove the quotes around {{port}}")
        refused(base.copy(uninstallCommand = "remove {{dir}}"), "uninstall command has unknown placeholder(s): dir — declare it as a parameter first")
        refused(base.copy(healthType = Health.HTTP, healthTarget = "http://{HOST}:{TOKEN}/"), "health check target has unknown placeholder(s): TOKEN")
    }

    @Test fun aHealthTargetOfNoneIsCleared() {
        assertEquals("", AppValidation.normalize(base.copy(healthTarget = "x")).healthTarget)
    }
}
