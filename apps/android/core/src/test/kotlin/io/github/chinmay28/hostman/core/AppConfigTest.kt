package io.github.chinmay28.hostman.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppConfigTest {
    @Test
    fun unconfiguredHasNoOrigin() {
        assertFalse(AppConfig().configured)
        assertTrue(AppConfig().origin().isFailure)
    }

    @Test
    fun remoteOpensTheTypedServer() {
        val c = AppConfig(mode = AppMode.REMOTE, serverAddress = "nakedpi.local")
        assertEquals("http://nakedpi.local:8899", c.origin().getOrThrow().toString())
    }

    /** The phone mode has no server to open — but keeps the address it had, for the way back. */
    @Test
    fun onPhoneHasNoOriginButKeepsTheAddress() {
        val c = AppConfig(mode = AppMode.ON_PHONE, serverAddress = "nakedpi.local")
        assertTrue(c.origin().isFailure)
        assertEquals("http://nakedpi.local:8899", c.server.toString())
        assertNull(AppConfig(mode = AppMode.ON_PHONE).server)
    }
}
