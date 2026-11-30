package io.github.chinmay28.hostman.phone

import io.github.chinmay28.hostman.core.Origin
import io.github.chinmay28.hostman.core.SessionLogin
import io.github.chinmay28.hostman.core.phone.Bundle
import io.github.chinmay28.hostman.core.phone.Transfer
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Moving hosts and apps between the phone and a HostMan server over the
 * server's own API: `GET /api/hosts`, `/api/apps` and `/api/installations` to
 * bring them here, `POST /api/hosts` and `/api/apps` to send them there. A
 * server with a PIN is signed in to first, as its PIN screen does.
 */
class ServerTransfer(private val origin: Origin, pin: String) {
    private val cookie: String? = if (pin.isBlank()) null else signIn(pin)

    fun fetch(): Bundle = Transfer.fromLists(
        JSONArray(request("GET", "/api/hosts").second),
        JSONArray(request("GET", "/api/apps").second),
        JSONArray(request("GET", "/api/installations").second),
    )

    /** Adds the phone's hosts and apps that the server does not have; returns what was added and what was refused. */
    fun send(b: Bundle): Pair<Int, List<String>> {
        var added = 0
        val skipped = ArrayList<String>()
        val have = fetch()
        val hostNames = have.hosts.map { it.name }.toSet()
        val appNames = have.apps.map { it.name }.toSet()
        for (h in b.hosts) {
            if (h.name in hostNames) continue
            val (code, body) = request("POST", "/api/hosts", Transfer.hostInputJson(h).toString())
            if (code == 201) added++ else skipped += "Host ${h.name}: ${error(body, code)}"
        }
        for (a in b.apps) {
            if (a.name in appNames) continue
            val (code, body) = request("POST", "/api/apps", Transfer.appJson(a).toString())
            if (code == 201) added++ else skipped += "App ${a.name}: ${error(body, code)}"
        }
        return added to skipped
    }

    private fun error(body: String, code: Int) = runCatching { JSONObject(body).optString("error") }.getOrNull()?.ifEmpty { null } ?: "HTTP $code"

    private fun signIn(pin: String): String {
        val c = open("POST", "/api/session")
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(SessionLogin.body(pin).toByteArray()) }
        if (c.responseCode != 200) throw IOException("The server did not accept that PIN.")
        return SessionLogin.sessionCookie(c.headerFields["Set-Cookie"])?.substringBefore(';')
            ?: throw IOException("The server signed nobody in.")
    }

    private fun open(method: String, path: String): HttpURLConnection =
        (URL(origin.url(path)).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 20_000
            instanceFollowRedirects = false
            cookie?.let { setRequestProperty("Cookie", it) }
        }

    private fun request(method: String, path: String, body: String? = null): Pair<Int, String> {
        val c = open(method, path)
        try {
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            if (code == 401) throw IOException("This server has a PIN: enter it to sign in.")
            val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (method == "GET" && code != 200) throw IOException("$path answered ${error(text, code)}")
            return code to text
        } finally {
            c.disconnect()
        }
    }
}
