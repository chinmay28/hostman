package io.github.chinmay28.hostman.core

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The probe against real sockets on this machine: the one place the network half runs. */
class ServerProbeTest {
    private val servers = mutableListOf<HttpServer>()
    private val release = CountDownLatch(1)

    @After
    fun stop() {
        release.countDown()
        servers.forEach { it.stop(0) }
    }

    private fun serve(status: Int, body: String): Origin {
        val s = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        s.createContext("/api/health") { ex ->
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        s.start()
        servers += s
        return Origin("http", "127.0.0.1", s.address.port)
    }

    @Test
    fun aHealthyHostManAnswersWithItsVersion() {
        val o = serve(200, """{"status":"ok","version":"v2026.12.5"}""")
        assertEquals(ProbeResult.Healthy("v2026.12.5"), ServerProbe.probe(o))
    }

    @Test
    fun anotherAppOnThePortIsNotHostMan() {
        assertEquals(ProbeResult.Failed("not a HostMan server"), ServerProbe.probe(serve(200, "<html>router</html>")))
        assertEquals(ProbeResult.Failed("not a HostMan server"), ServerProbe.probe(serve(200, """{"status":"down"}""")))
    }

    @Test
    fun anErrorStatusIsNamed() {
        assertEquals(ProbeResult.Failed("HTTP 503"), ServerProbe.probe(serve(503, "busy")))
        assertEquals(ProbeResult.Failed("HTTP 404"), ServerProbe.probe(serve(404, "")))
    }

    @Test
    fun aClosedPortIsConnectionRefused() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertEquals(ProbeResult.Failed("connection refused"), ServerProbe.probe(Origin("http", "127.0.0.1", port)))
    }

    @Test
    fun aServerThatNeverAnswersTimesOut() {
        val s = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        s.createContext("/api/health") { ex ->
            release.await(10, TimeUnit.SECONDS)
            ex.close()
        }
        s.executor = java.util.concurrent.Executors.newCachedThreadPool()
        s.start()
        servers += s
        val started = System.nanoTime()
        val r = ServerProbe.probe(Origin("http", "127.0.0.1", s.address.port), connectTimeoutMs = 500, readTimeoutMs = 500)
        assertEquals(ProbeResult.Failed("timed out"), r)
        assert(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 5_000)
    }

    @Test
    fun exceptionsAreNamedInPlainWords() {
        assertEquals("timed out", ServerProbe.reason(SocketTimeoutException("Read timed out")))
        assertEquals("name not found", ServerProbe.reason(UnknownHostException("nope.local")))
        assertEquals("connection refused", ServerProbe.reason(ConnectException("Connection refused")))
        assertEquals("timed out", ServerProbe.reason(ConnectException("connect timed out")))
        assertEquals("certificate not trusted", ServerProbe.reason(javax.net.ssl.SSLHandshakeException("bad")))
    }

    @Test
    fun webViewErrorsUseTheSameWords() {
        assertEquals("name not found", ServerProbe.webViewReason(-2, "net::ERR_NAME_NOT_RESOLVED"))
        assertEquals("connection refused", ServerProbe.webViewReason(-6, null))
        assertEquals("timed out", ServerProbe.webViewReason(-8, null))
        assertEquals("network error: net::ERR_ADDRESS_UNREACHABLE", ServerProbe.webViewReason(-1, "net::ERR_ADDRESS_UNREACHABLE"))
    }
}
