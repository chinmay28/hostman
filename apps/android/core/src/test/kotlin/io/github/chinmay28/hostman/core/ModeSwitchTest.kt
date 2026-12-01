package io.github.chinmay28.hostman.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeSwitchTest {
    @Test
    fun onPhoneNeedsAServerInTheBuild() {
        assertEquals(ModeChange.Apply, ModeSwitch.check(AppMode.ON_PHONE, AppConfig(), canRunHere = true))
        assertEquals(ModeChange.Unavailable, ModeSwitch.check(AppMode.ON_PHONE, AppConfig(), canRunHere = false))
    }

    @Test
    fun remoteAsksForAnAddressItCannotRead() {
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.check(AppMode.REMOTE, AppConfig(), canRunHere = true))
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.check(AppMode.REMOTE, AppConfig(serverAddress = "ftp://x"), canRunHere = true))
        assertEquals(ModeChange.Apply, ModeSwitch.check(AppMode.REMOTE, AppConfig(serverAddress = "nakedpi.local"), canRunHere = false))
    }

    @Test
    fun sharingNeedsAPin() {
        assertFalse(ModeSwitch.canShare(AppConfig()))
        assertFalse(ModeSwitch.canShare(AppConfig(pin = "12")))
        assertFalse(ModeSwitch.canShare(AppConfig(pin = "    ")))
        assertTrue(ModeSwitch.canShare(AppConfig(pin = "1234")))
    }

    private val phone = AppConfig(mode = AppMode.ON_PHONE, serverAddress = "http://nakedpi.local:8899")
    private val remote = AppConfig(mode = AppMode.REMOTE, serverAddress = "http://nakedpi.local:8899")

    @Test
    fun aSwitchGoesToTheOtherMode() {
        assertEquals(AppMode.REMOTE, ModeSwitch.other(AppMode.ON_PHONE))
        assertEquals(AppMode.ON_PHONE, ModeSwitch.other(AppMode.REMOTE))
        assertEquals(SwitchAction.Go(AppMode.REMOTE), ModeSwitch.switchTo(AppMode.REMOTE, phone, canRunHere = true))
        assertEquals(SwitchAction.Go(AppMode.ON_PHONE), ModeSwitch.switchTo(AppMode.ON_PHONE, remote, canRunHere = true))
    }

    @Test
    fun aStaleShortcutToTheCurrentModeJustOpensTheApp() {
        assertEquals(SwitchAction.Stay, ModeSwitch.switchTo(AppMode.ON_PHONE, phone, canRunHere = true))
        assertEquals(SwitchAction.Stay, ModeSwitch.switchTo(AppMode.REMOTE, remote, canRunHere = false))
    }

    @Test
    fun toAServerWithNoAddressAsksForOneAndSavesNothing() {
        val noAddress = AppConfig(mode = AppMode.ON_PHONE)
        assertEquals(SwitchAction.AskAddress, ModeSwitch.switchTo(AppMode.REMOTE, noAddress, canRunHere = true))
        assertEquals(SwitchAction.AskAddress, ModeSwitch.switchTo(AppMode.REMOTE, noAddress.copy(serverAddress = "ftp://x"), canRunHere = true))
    }

    @Test
    fun toThePhoneWithoutAServerInTheBuildIsRefused() {
        assertEquals(SwitchAction.Unavailable, ModeSwitch.switchTo(AppMode.ON_PHONE, remote, canRunHere = false))
    }

    @Test
    fun theSwitchIsOfferedOnlyWhereTheOtherModeCanRun() {
        assertTrue(ModeSwitch.offered(phone, canRunHere = true))
        assertTrue(ModeSwitch.offered(remote, canRunHere = true))
        assertFalse(ModeSwitch.offered(remote, canRunHere = false))
        // Leaving the phone needs nothing from the phone.
        assertTrue(ModeSwitch.offered(phone, canRunHere = false))
        assertFalse(ModeSwitch.offered(AppConfig(), canRunHere = true))
    }

    @Test
    fun theStripNamesWhereThePageComesFromAndTheSwitchWhereItGoes() {
        assertEquals(Place.Phone, ModeSwitch.here(phone))
        assertEquals(Place.Server("nakedpi.local"), ModeSwitch.there(phone))
        assertEquals(Place.Server("nakedpi.local"), ModeSwitch.here(remote))
        assertEquals(Place.Phone, ModeSwitch.there(remote))
        assertEquals(Place.NoServer, ModeSwitch.there(AppConfig(mode = AppMode.ON_PHONE)))
        assertEquals(null, ModeSwitch.here(AppConfig()))
    }

    @Test
    fun aServerIsNamedByItsHostAndAnUnusualPort() {
        fun label(s: String) = ModeSwitch.label(Origin.parse(s).getOrThrow())
        assertEquals("nakedpi.local", label("nakedpi.local"))
        assertEquals("nakedpi.local", label("http://nakedpi.local"))
        assertEquals("192.168.2.123:9000", label("192.168.2.123:9000"))
        assertEquals("hostman.example.com", label("https://hostman.example.com"))
        assertEquals("hostman.example.com:8443", label("https://hostman.example.com:8443"))
        assertEquals("[fd00::1]", label("http://[fd00::1]:8899"))
    }
}
