package com.aksell.codradar.ping

import java.util.Random

/**
 * Rate limit for game-style UDP 7500 probes (Ali, 2026-12-19: "very few and spaced out, never in
 * bursts, only to servers that answer"). Pure Kotlin, unit-tested.
 *  - one probe per server at most every [perServerMs] plus a random 0..[jitterMs];
 *  - globally at most one probe per [minGapMs] (so a round sends one UDP packet at most);
 *  - a server that does not answer is retried only after [retryMs] (+ jitter) and dropped after
 *    [maxFailures] misses in a row (it gets ICMP from then on).
 * Anything not allowed here is pinged with ICMP instead.
 */
class UdpProbeLimiter(
    val perServerMs: Long = 5 * 60_000L,
    val jitterMs: Long = 60_000L,
    val minGapMs: Long = 20_000L,
    val retryMs: Long = 30 * 60_000L,
    val maxFailures: Int = 3,
    private val rnd: Random = Random()
) {
    private val next = HashMap<String, Long>()
    private val fails = HashMap<String, Int>()
    private var lastSendMs: Long? = null

    @Synchronized
    fun allow(ip: String, nowMs: Long): Boolean {
        if ((fails[ip] ?: 0) >= maxFailures) return false
        if (nowMs < (next[ip] ?: Long.MIN_VALUE)) return false
        val last = lastSendMs
        return last == null || nowMs - last >= minGapMs
    }

    /** Records a probe sent at [nowMs] and whether it was answered. */
    @Synchronized
    fun sent(ip: String, nowMs: Long, answered: Boolean) {
        lastSendMs = nowMs
        val j = if (jitterMs > 0) (rnd.nextDouble() * jitterMs).toLong() else 0L
        if (answered) { fails[ip] = 0; next[ip] = nowMs + perServerMs + j }
        else { fails[ip] = (fails[ip] ?: 0) + 1; next[ip] = nowMs + retryMs + j }
    }

    /** A new probe packet was learned for [ip] (the game changed it): give it a fresh chance. */
    @Synchronized
    fun reset(ip: String) { fails.remove(ip); next.remove(ip) }

    @Synchronized
    fun failures(ip: String) = fails[ip] ?: 0

    @Synchronized
    fun setFailures(ip: String, n: Int) { fails[ip] = n }
}
