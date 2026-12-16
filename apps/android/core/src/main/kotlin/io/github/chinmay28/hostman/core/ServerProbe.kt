package io.github.chinmay28.hostman.core

import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** What one look at a server's `GET /api/health` found. */
sealed interface ProbeResult {
    /** A HostMan answered healthy, as [Health.version] reads it. */
    data class Healthy(val version: String) : ProbeResult

    /** It did not, and [reason] says why in plain words ("timed out", "HTTP 503"). */
    data class Failed(val reason: String) : ProbeResult
}

/**
 * Asking a server whether it is there: `GET /api/health`, which HostMan
 * answers without a PIN, with short timeouts. Plain `java.net`, so it is
 * tested here against real sockets. Blocks; call it off the main thread.
 */
object ServerProbe {
    const val CONNECT_TIMEOUT_MS = 5_000
    const val READ_TIMEOUT_MS = 5_000

    fun probe(origin: Origin, connectTimeoutMs: Int = CONNECT_TIMEOUT_MS, readTimeoutMs: Int = READ_TIMEOUT_MS): ProbeResult {
        val conn = try {
            URL(origin.url("/api/health")).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            return ProbeResult.Failed(reason(e))
        }
        return try {
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            val code = conn.responseCode
            if (code != 200) return ProbeResult.Failed(httpReason(code))
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            Health.version(body)?.let { ProbeResult.Healthy(it) } ?: ProbeResult.Failed(NOT_HOSTMAN)
        } catch (e: Exception) {
            ProbeResult.Failed(reason(e))
        } finally {
            conn.disconnect()
        }
    }

    const val NOT_HOSTMAN = "not a HostMan server"

    fun httpReason(code: Int): String = "HTTP $code"

    /** An exception from connecting or reading, in words a person can act on. */
    fun reason(e: Throwable): String = when (e) {
        is SocketTimeoutException -> "timed out"
        is UnknownHostException -> "name not found"
        is NoRouteToHostException -> "no route to host"
        is ConnectException -> if (e.message?.contains("timed out", ignoreCase = true) == true) "timed out" else "connection refused"
        is SSLException -> "certificate not trusted"
        is IOException -> e.message?.takeIf { it.isNotBlank() }?.let { "network error: $it" } ?: "network error"
        else -> "could not connect"
    }

    /**
     * A web view's main-frame load error (`WebViewClient.ERROR_*`, written
     * out here so the policy stays testable without Android), in the same
     * words as [reason].
     */
    fun webViewReason(code: Int, description: String?): String = when (code) {
        -2 -> "name not found" // ERROR_HOST_LOOKUP
        -6 -> "connection refused" // ERROR_CONNECT
        -8 -> "timed out" // ERROR_TIMEOUT
        -11 -> "certificate not trusted" // ERROR_FAILED_SSL_HANDSHAKE
        else -> description?.takeIf { it.isNotBlank() }?.let { "network error: $it" } ?: "network error"
    }
}
