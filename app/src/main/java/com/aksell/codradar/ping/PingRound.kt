package com.aksell.codradar.ping

import com.aksell.codradar.engine.CodSig
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * One round of out-of-match pings (pure, unit-tested; the senders are injected).
 *
 * Rules (Ali, 2026-12-19):
 *  - NO packet of any kind while a match session is open: [matchActive] is checked before the
 *    round and again right before every single packet; once it is true the round stops.
 *  - servers whose own game probe was answered, and that [limiter] allows right now, get one
 *    UDP 7500 packet (the game's captured probe payload, [templateFor]); all the others ICMP.
 *  - a UDP probe that is not answered falls back to ICMP for that server in this round.
 *  - v0.1.3: a stored template that does not match the nDPI CoD probe signature is never sent
 *    (that server gets ICMP).
 * Every result is passed to [record] with its method ("udp" | "icmp"); context is always
 * out-of-match because nothing is sent during a match.
 */
class PingRound(
    private val matchActive: () -> Boolean,
    private val icmp: (String) -> Double?,
    private val udp: (String, ByteArray) -> Double?,
    private val templateFor: (String) -> ByteArray?,
    private val limiter: UdpProbeLimiter,
    private val clock: () -> Long,
    private val record: (ip: String, rttMs: Double?, kind: String) -> Unit,
    private val onUdpResult: (ip: String, answered: Boolean) -> Unit = { _, _ -> },
    private val parallel: Int = 4
) {
    data class Result(val sent: Int, val udpSent: Int, val answered: Int, val stoppedForMatch: Boolean)

    fun run(ips: List<String>): Result {
        if (matchActive()) return Result(0, 0, 0, true)
        var sent = 0; var udpSent = 0; var answered = 0
        val icmpList = ArrayList<String>()
        for (ip in ips) {
            // v0.1.3: only the game's real QoS probe (nDPI signature: 12 bytes, "ping" at 8) is replayed
            val tpl = templateFor(ip)?.takeIf { CodSig.isReplayableProbe(it) }
            if (tpl != null && limiter.allow(ip, clock())) {
                if (matchActive()) return Result(sent, udpSent, answered, true)
                val rtt = udp(ip, tpl)
                sent++; udpSent++
                limiter.sent(ip, clock(), rtt != null)
                onUdpResult(ip, rtt != null)
                if (rtt != null) { answered++; record(ip, rtt, KIND_UDP); continue }
            }
            icmpList += ip
        }
        if (icmpList.isEmpty()) return Result(sent, udpSent, answered, false)
        val pool = Executors.newFixedThreadPool(parallel.coerceAtLeast(1))
        var stopped = false
        try {
            val futures = icmpList.map { ip ->
                pool.submit(Callable {
                    if (matchActive()) return@Callable -1
                    val rtt = icmp(ip)
                    record(ip, rtt, KIND_ICMP)
                    if (rtt != null) 1 else 0
                })
            }
            for (f in futures) {
                val r = try { f.get(30, TimeUnit.SECONDS) } catch (e: Exception) { 0 }
                when (r) { -1 -> stopped = true; 1 -> { sent++; answered++ }; else -> sent++ }
            }
        } finally { pool.shutdownNow() }
        return Result(sent, udpSent, answered, stopped)
    }

    companion object {
        const val KIND_UDP = "udp"
        const val KIND_ICMP = "icmp"
        const val KIND_PROBE = "probe"   // the game's own probe, observed passively
        const val CTX_OUT = "out_of_match"
        const val CTX_PASSIVE = "in_match_passive"
        const val CTX_LEGACY = "in_match_legacy"   // v0.1.1 active in-match pings (migrated rows)
    }
}
