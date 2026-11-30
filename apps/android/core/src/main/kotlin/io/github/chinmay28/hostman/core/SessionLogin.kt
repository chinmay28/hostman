package io.github.chinmay28.hostman.core

import org.json.JSONObject

/**
 * Signing in to a HostMan server that has a PIN, the way the page's own PIN
 * screen does (`POST /api/session`). The thin client leaves that to the page;
 * the phone app needs it to read a server's hosts and apps for "Import from
 * the server" and to add its own to one with "Copy to the server".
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
}
