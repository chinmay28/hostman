package io.github.chinmay28.hostman.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionShelfTest {
    private fun o(s: String) = Origin.parse(s).getOrThrow()

    @Test
    fun readsTheSessionOutOfACookieHeader() {
        assertEquals("abc", SessionLogin.valueIn("theme=dark; hostman_session=abc; x=1"))
        assertEquals("abc", SessionLogin.valueIn("hostman_session=abc"))
        assertNull(SessionLogin.valueIn("hostman_session=; x=1"))
        assertNull(SessionLogin.valueIn("not_hostman_session=abc"))
        assertNull(SessionLogin.valueIn(null))
    }

    @Test
    fun onlyOriginsOnOneHostShareCookies() {
        assertTrue(SessionLogin.sharesCookies(o("pi.local:8899"), o("pi.local:8900")))
        assertTrue(SessionLogin.sharesCookies(o("http://pi.local"), o("https://pi.local")))
        assertFalse(SessionLogin.sharesCookies(o("pi.local"), o("pi.local")))
        assertFalse(SessionLogin.sharesCookies(o("pi.local"), o("nas.local")))
    }

    @Test
    fun differentHostsAreLeftToTheCookieStore() {
        assertNull(SessionShelf().move(o("pi.local"), o("nas.local"), "abc"))
        assertNull(SessionShelf().move(null, o("nas.local"), "abc"))
    }

    @Test
    fun aServerOnTheSameHostNeverSeesTheOthersSession() {
        val a = o("pi.local:8899")
        val b = o("pi.local:8900")
        val shelf = SessionShelf()
        // To b for the first time: a's session is put aside and b gets none.
        assertEquals(SessionLogin.CLEAR_COOKIE, shelf.move(a, b, "token-a"))
        // Back to a with b signed in meanwhile: each gets its own back.
        assertEquals(SessionLogin.restoreCookie("token-a"), shelf.move(b, a, "token-b"))
        assertEquals(SessionLogin.restoreCookie("token-b"), shelf.move(a, b, "token-a"))
        // Signed out of b before leaving: nothing of b's is kept.
        shelf.move(b, a, null)
        assertEquals(SessionLogin.CLEAR_COOKIE, shelf.move(a, b, "token-a"))
    }

    @Test
    fun theRestoredCookieIsTheOneHostManSets() {
        val c = SessionLogin.restoreCookie("xyz")
        assertEquals(c, SessionLogin.sessionCookie(listOf(c)))
        assertTrue(c.contains("Path=/") && c.contains("HttpOnly"))
        assertTrue(SessionLogin.CLEAR_COOKIE.contains("Max-Age=0"))
    }
}
