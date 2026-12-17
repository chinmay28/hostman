package io.github.chinmay28.hostman

import android.webkit.CookieManager
import io.github.chinmay28.hostman.core.Origin
import io.github.chinmay28.hostman.core.SessionLogin
import io.github.chinmay28.hostman.core.SessionShelf
import java.net.HttpURLConnection
import java.net.URL

/**
 * The web view's session with HostMan: signing it in to HostMan on the
 * phone, which always runs behind a PIN the app knows (see [SessionLogin]),
 * and keeping each server's session to that server as the app moves
 * between them.
 */
object WebSession {
    private val shelf = SessionShelf()
    private var lastOrigin: Origin? = null

    /**
     * The web view is about to open [origin]. A cookie is the host's, not
     * the port's, so when the last origin opened was another HostMan on the
     * same host its session is put aside and [origin]'s own put back (or
     * none, and its sign-in shows) — a server never sees another's token.
     * Call on the main thread, before the first load.
     */
    fun enter(origin: Origin) {
        val from = lastOrigin
        lastOrigin = origin
        if (from == null || from == origin) return
        val cookies = CookieManager.getInstance()
        val set = shelf.move(from, origin, SessionLogin.valueIn(cookies.getCookie(from.url("/")))) ?: return
        cookies.setCookie(origin.url("/"), set)
        cookies.flush()
    }

    /** True once the web view's cookies carry a session [origin] accepts. Blocks; call it off the main thread. */
    fun ensure(origin: Origin, pin: String): Boolean {
        val cookies = CookieManager.getInstance()
        if (signedIn(origin, cookies.getCookie(origin.url("/")))) return true
        val conn = URL(origin.url("/api/session")).openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 5_000
            conn.readTimeout = 10_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(SessionLogin.body(pin).toByteArray()) }
            if (conn.responseCode != 200) return false
            val cookie = SessionLogin.sessionCookie(conn.headerFields["Set-Cookie"] ?: conn.headerFields["set-cookie"])
                ?: return false
            cookies.setCookie(origin.url("/"), cookie)
            cookies.flush()
            true
        } catch (_: Exception) {
            false
        } finally {
            conn.disconnect()
        }
    }

    private fun signedIn(origin: Origin, cookie: String?): Boolean {
        if (cookie.isNullOrBlank()) return false
        val conn = URL(origin.url("/api/session")).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 5_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("Cookie", cookie)
            conn.responseCode == 200 && SessionLogin.authenticated(conn.inputStream.bufferedReader().readText())
        } catch (_: Exception) {
            false
        } finally {
            conn.disconnect()
        }
    }
}
