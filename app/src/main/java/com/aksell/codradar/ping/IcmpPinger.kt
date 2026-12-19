package com.aksell.codradar.ping

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.FileDescriptor
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

/**
 * ICMP echo over the real (non-VPN) network without root: an unprivileged
 * SOCK_DGRAM/IPPROTO_ICMP socket (allowed by net.ipv4.ping_group_range on Android),
 * bound to the underlying non-VPN network. CodRadar itself is not in its VPN's
 * allowed-apps list, so even unbound the packets would not enter the tunnel.
 */
class IcmpPinger(private val context: Context) {
    private val seq = AtomicInteger((SystemClock.elapsedRealtime() and 0x7FFF).toInt())

    /** Returns RTT in ms, or null on timeout/error. Blocking; call off the main thread. */
    fun ping(ip: String, timeoutMs: Int = 1500): Double? {
        var fd: FileDescriptor? = null
        try {
            if (!com.aksell.codradar.engine.IpAddr.isValid(ip)) return null   // literals only, never DNS
            val v6 = com.aksell.codradar.engine.IpAddr.isV6(ip)
            val addr = InetAddress.getByName(ip)
            fd = if (v6) Os.socket(OsConstants.AF_INET6, OsConstants.SOCK_DGRAM, OsConstants.IPPROTO_ICMPV6)
            else Os.socket(OsConstants.AF_INET, OsConstants.SOCK_DGRAM, OsConstants.IPPROTO_ICMP)
            underlyingNetwork()?.let { net -> try { net.bindSocket(fd) } catch (e: Exception) { /* fall back to default route */ } }

            val s = seq.incrementAndGet() and 0xFFFF
            val req = IcmpPacket.echoRequest(s, v6 = v6)
            val t0 = SystemClock.elapsedRealtimeNanos()
            Os.sendto(fd, req, 0, req.size, 0, addr, 0)

            val buf = ByteArray(1500)
            val deadline = t0 + timeoutMs * 1_000_000L
            while (true) {
                val left = ((deadline - SystemClock.elapsedRealtimeNanos()) / 1_000_000L).toInt()
                if (left <= 0) return null
                val pfd = StructPollfd().apply { this.fd = fd; events = OsConstants.POLLIN.toShort() }
                if (Os.poll(arrayOf(pfd), left) <= 0) return null
                val n = Os.recvfrom(fd, buf, 0, buf.size, 0, null)
                if (IcmpPacket.isReplyTo(buf, n, s, v6)) {
                    return (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0
                }
            }
        } catch (e: ErrnoException) {
            return null
        } catch (e: java.io.IOException) {
            return null
        } catch (e: SecurityException) {
            return null
        } finally {
            if (fd != null) try { Os.close(fd) } catch (e: ErrnoException) { }
        }
    }

    /** The first network with internet that is not a VPN (the "real" network). */
    fun underlyingNetwork(): Network? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { n ->
            val c = cm.getNetworkCapabilities(n) ?: return@firstOrNull false
            c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
    }
}
