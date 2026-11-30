package io.github.chinmay28.hostman.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The switch between the two modes: one tap, lossless, and always clear about where HostMan is. */
class ModeSwitchTest {
    private val remote = AppConfig(mode = AppMode.REMOTE, serverAddress = "http://nakedpi.local:8899")
    private val phone = AppConfig(mode = AppMode.ON_PHONE, serverAddress = "http://nakedpi.local:8899")
    private val phoneOnly = AppConfig(mode = AppMode.ON_PHONE)

    @Test
    fun oneTapGoesToTheOtherMode() {
        assertEquals(ModeChange.Apply(phone), ModeSwitch.toggle(remote))
        assertEquals(ModeChange.Apply(remote), ModeSwitch.toggle(phone))
    }

    /** Switching keeps the other mode's state: the address survives a stay on the phone. */
    @Test
    fun switchingIsLossless() {
        val there = (ModeSwitch.toggle(remote) as ModeChange.Apply).config
        val back = (ModeSwitch.toggle(there) as ModeChange.Apply).config
        assertEquals(remote, back)
    }

    /** No server yet: nothing is saved, the address screen comes next, and Back changes nothing. */
    @Test
    fun aServerWithNoAddressAsksForOne() {
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.toggle(phoneOnly))
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.to(AppMode.REMOTE, AppConfig(mode = AppMode.ON_PHONE, serverAddress = "http://")))
        val chosen = ModeSwitch.withAddress(phoneOnly, "nakedpi.local").getOrThrow()
        assertEquals(AppConfig(mode = AppMode.REMOTE, serverAddress = "http://nakedpi.local:8899"), chosen)
        assertTrue(ModeSwitch.withAddress(phoneOnly, "").isFailure)
    }

    @Test
    fun thePhoneNeedsNothing() {
        assertEquals(ModeChange.Apply(AppConfig(mode = AppMode.ON_PHONE)), ModeSwitch.to(AppMode.ON_PHONE, AppConfig()))
    }

    @Test
    fun whereHostManIsIsAlwaysSaid() {
        assertEquals("On this phone", ModeSwitch.where(phone))
        assertEquals("nakedpi.local:8899", ModeSwitch.where(remote))
        assertEquals("hostman.example.com", ModeSwitch.where(AppConfig(mode = AppMode.REMOTE, serverAddress = "https://hostman.example.com")))
    }

    @Test
    fun theSwitchSaysWhereItGoes() {
        assertEquals("Run on this phone", ModeSwitch.switchLabel(remote))
        assertEquals("Use a server (http://nakedpi.local:8899)", ModeSwitch.switchLabel(phone))
        assertEquals("Use a server…", ModeSwitch.switchLabel(phoneOnly))
        assertEquals("Switch to phone", ModeSwitch.shortcutLabel(remote))
        assertEquals("Switch to server", ModeSwitch.shortcutLabel(phone))
    }
}
