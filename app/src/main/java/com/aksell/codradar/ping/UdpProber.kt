package com.aksell.codradar.ping

import android.content.Context
import com.aksell.codradar.engine.CodSig
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * One game-style UDP probe: sends the payload the game itself sent to [ip]:7500 (captured in the
 * tunnel) from CodRadar's own socket on the real network and times the first reply from that
 * address. CodRadar is not in its VPN's allowed apps, so this never enters the tunnel.
 * v0.1.3: sends only a payload with the nDPI CoD probe signature and times only a reply that has it
 * too (12 bytes, "ping" at offset 8, from port 7500); anything else counts as no answer.
 */
class UdpProber(private val context: Context) {
    fun probe(ip: String, payload: ByteArray, port: Int = 7500, timeoutMs: Int = 1000): Double? {
        if (port != CodSig.PROBE_PORT || !CodSig.isReplayableProbe(payload)) return null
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
                if (p.address == addr && p.port == port && CodSig.isProbeReply(buf, p.length)) return (System.nanoTime() - t0) / 1_000_000.0
            }
            @Suppress("UNREACHABLE_CODE") null
        } catch (e: SocketTimeoutException) { null } catch (e: Exception) { null } finally { try { sock?.close() } catch (e: Exception) { } }
    }
}
