package io.github.chinmay28.hostman.phone

import io.github.chinmay28.hostman.core.phone.Invalid
import io.github.chinmay28.hostman.core.phone.WakeOnLan
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import kotlin.concurrent.thread

/**
 * Wake-on-LAN from the phone itself: the magic packet (core/WakeOnLan) as a
 * UDP broadcast on every network the phone is on, then again on the server's
 * schedule in case the machine was still going down. It only reaches a host
 * on the same network as the phone, which is where the server sends from too.
 */
object Wake {
    fun send(mac: String) {
        val bytes = WakeOnLan.parseMac(mac) ?: throw Invalid("$mac is not a hardware address")
        val packet = WakeOnLan.magicPacket(bytes)
        once(packet)
        thread(name = "hostman-wake", isDaemon = true) {
            var last = 0L
            for (at in WakeOnLan.repeatsMs) {
                Thread.sleep(at - last)
                last = at
                runCatching { once(packet) }
            }
        }
    }

    private fun once(packet: ByteArray) {
        val targets = buildSet {
            add(InetAddress.getByName("255.255.255.255"))
            for (nic in NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()) {
                if (!nic.isUp || nic.isLoopback) continue
                nic.interfaceAddresses.mapNotNullTo(this) { it.broadcast }
            }
        }
        DatagramSocket().use { s ->
            s.broadcast = true
            for (t in targets) runCatching { s.send(DatagramPacket(packet, packet.size, t, WakeOnLan.PORT)) }
        }
    }
}
