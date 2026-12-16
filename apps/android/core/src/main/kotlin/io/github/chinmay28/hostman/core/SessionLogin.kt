package io.github.chinmay28.hostman.core

import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64

/**
 * Signing the app's own web view in to HostMan on the phone.
 *
 * HostMan on the phone always runs behind a PIN (see [ServerLaunch.pin]):
 * every app on a phone can reach 127.0.0.1, and this server holds a key that
 * runs commands as root on every host. Unless the person chose a PIN for
 * other devices, nobody knows it but the app, so the app signs in itself —
 * `POST /api/session`, as the page's own PIN screen does — and hands the
 * session cookie to the web view before it opens the page.
 */
object SessionLogin {
    /** The cookie server/internal/api sets on a good PIN. */
    const val COOKIE = "hostman_session"

    /** The body of `POST /api/session`. */
    fun body(pin: String): String = JSONObject().put("pin", pin).toString()

    /** Whether `GET /api/session`'s answer says this client is already signed in. */
    fun authenticated(body: String): Boolean = try {
        JSONObject(body).optBoolean("authenticated", false)
    } catch (_: Exception) {
        false
    }

    /** The one of a response's Set-Cookie headers that carries the session, as sent. */
    fun sessionCookie(setCookies: List<String>?): String? =
        setCookies.orEmpty().firstOrNull { it.trimStart().startsWith("$COOKIE=") && it.substringAfter('=').substringBefore(';').isNotBlank() }

    /** The session's value in a `Cookie:` header as the web view's cookie store spells it ("a=1; hostman_session=x"). */
    fun valueIn(cookieHeader: String?): String? =
        cookieHeader.orEmpty().split(';').map { it.trim() }
            .firstOrNull { it.startsWith("$COOKIE=") }
            ?.substringAfter('=')?.takeIf { it.isNotBlank() }

    /**
     * Whether [a] and [b] see one another's session cookie. A cookie belongs
     * to a host, not a port or a scheme, so two HostMans on one machine
     * (`pi:8899` and `pi:8900`) would each be handed the other's session —
     * and one sign-in would sign the other out. Between such origins the app
     * puts each one's session aside while the other is open.
     */
    fun sharesCookies(a: Origin, b: Origin): Boolean = a != b && a.host == b.host

    /** A Set-Cookie value that puts [value] back as the session HostMan would have set. */
    fun restoreCookie(value: String): String = "$COOKIE=$value; Path=/; HttpOnly; SameSite=Lax"

    /** A Set-Cookie value that removes the session from the host. */
    const val CLEAR_COOKIE = "$COOKIE=; Path=/; Max-Age=0"

    /** A secret for the app to guard the server with: 32 random bytes, URL-safe. */
    fun newSecret(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(32).also(random::nextBytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}

/**
 * Keeps each origin's session to itself when the web view moves between two
 * that share a cookie jar ([SessionLogin.sharesCookies]): the one left has
 * its session put aside, the one arrived at gets back its own — or none, so
 * it shows its own sign-in rather than being handed the other's token.
 * Between different hosts the cookie store already keeps them apart, and
 * this does nothing.
 */
class SessionShelf {
    private val kept = mutableMapOf<Origin, String>()

    /**
     * The web view goes from [from] (null: nothing open yet) to [to], and
     * the jar holds [current] as the session for [from]'s host. Answers the
     * Set-Cookie to apply on [to] first, or null to leave the jar alone.
     */
    fun move(from: Origin?, to: Origin, current: String?): String? {
        if (from == null || !SessionLogin.sharesCookies(from, to)) return null
        if (current != null) kept[from] = current else kept.remove(from)
        return kept[to]?.let(SessionLogin::restoreCookie) ?: SessionLogin.CLEAR_COOKIE
    }
}
