package com.aksell.codradar.ping

import android.content.Context
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * One game-style UDP probe: sends the payload the game itself sent to [ip]:7500 (captured in the
 * tunnel) from CodRadar's own socket on the real network and times the first reply from that
 * address. CodRadar is not in its VPN's allowed apps, so this never enters the tunnel.
 */
class UdpProber(private val context: Context) {
    fun probe(ip: String, payload: ByteArray, port: Int = 7500, timeoutMs: Int = 1000): Double? {
        var sock: DatagramSocket? = null
        return try {
            val addr = InetAddress.getByName(ip)   // literal address: no DNS lookup
            sock = DatagramSocket()
            IcmpPinger(context).underlyingNetwork()?.let { n -> try { n.bindSocket(sock) } catch (e: Exception) { } }
            sock.soTimeout = timeoutMs
            val t0 = System.nanoTime()
            sock.send(DatagramPacket(payload, payload.size, addr, port))
            val buf = ByteArray(1500)
            val deadline = t0 + timeoutMs * 1_000_000L
            while (true) {
                val left = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
                if (left <= 0) return null
                sock.soTimeout = left
                val p = DatagramPacket(buf, buf.size)
                sock.receive(p)
                if (p.address == addr && p.port == port && p.length > 0) return (System.nanoTime() - t0) / 1_000_000.0
            }
            @Suppress("UNREACHABLE_CODE") null
        } catch (e: SocketTimeoutException) { null } catch (e: Exception) { null } finally { try { sock?.close() } catch (e: Exception) { } }
    }
}
