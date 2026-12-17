package io.github.chinmay28.hostman.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsButtonTest {
    @Test
    fun anOlderPageWithNoButtonGetsTheAppsOwn() {
        assertTrue(SettingsButton.fallback(pageLoaded = true, pageHasButton = false))
    }

    @Test
    fun aPageThatAnnouncedItsButtonGetsNothingOverIt() {
        assertFalse(SettingsButton.fallback(pageLoaded = true, pageHasButton = true))
    }

    @Test
    fun nothingIsDrawnBeforeThePageIsUp() {
        // The starting or error panel has its own Settings button.
        assertFalse(SettingsButton.fallback(pageLoaded = false, pageHasButton = false))
        assertFalse(SettingsButton.fallback(pageLoaded = false, pageHasButton = true))
    }
}
