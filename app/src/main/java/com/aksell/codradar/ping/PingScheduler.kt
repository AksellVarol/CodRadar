package com.aksell.codradar.ping

import android.content.Context
import com.aksell.codradar.db.CodDb
import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.widget.Widgets
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Out-of-match pings (v0.1.2): every [roundSec] s, one ping to every server shown in the Servers
 * tab (match servers + servers from the bundled list; probe-only targets are not pinged).
 * Nothing at all is sent while a match session is open ([matchActive]); see [PingRound].
 * Runs while capture is on (CaptureService) or while the app is on screen (MainActivity).
 */
class PingScheduler(
    private val ctx: Context,
    private val roundSec: Long = 60,
    private val matchActive: () -> Boolean = { false }
) {
    private val db = CodDb.get(ctx)
    private val pinger = IcmpPinger(ctx)
    private val prober = UdpProber(ctx)
    private var sched: ScheduledExecutorService? = null

    @Synchronized
    fun start(initialDelaySec: Long = 2) {
        if (sched != null) return
        sched = Executors.newSingleThreadScheduledExecutor().also { s ->
            s.scheduleWithFixedDelay({ safe { pingRound() } }, initialDelaySec, roundSec, TimeUnit.SECONDS)
        }
    }

    @Synchronized
    fun stop() {
        sched?.shutdownNow()
        sched = null
    }

    /** One round over every shown server. Blocking. */
    fun pingRound(force: Boolean = false): PingRound.Result {
        val now = System.currentTimeMillis()
        // app resumes / service starts never stack rounds: at most one round per ~minute in the process
        if (!force && now - lastRoundMs < MIN_ROUND_GAP_MS) return PingRound.Result(0, 0, 0, false)
        lastRoundMs = now
        val servers = db.servers().filter { shown(it) }
        val byIp = servers.associateBy { it.ip }
        loadFailures()
        val round = PingRound(
            matchActive = matchActive,
            icmp = { ip -> pinger.ping(ip) },
            udp = { ip, payload -> prober.probe(ip, payload) },
            templateFor = { ip -> if (byIp[ip]?.lastProbeRttMs != null) db.probeTemplate(ip) else null },
            limiter = limiter,
            clock = { System.currentTimeMillis() },
            record = { ip, rtt, kind -> db.insertPing(ip, System.currentTimeMillis(), rtt, kind, null, PingRound.CTX_OUT) },
            onUdpResult = { ip, ok -> db.probeTemplateResult(ip, ok, System.currentTimeMillis()) }
        )
        val r = round.run(servers.map { it.ip })
        if (r.sent > 0) Widgets.refresh(ctx)
        return r
    }

    private fun loadFailures() {
        if (failuresLoaded) return
        failuresLoaded = true
        try { db.probeTemplateFailures().forEach { (ip, n) -> limiter.setFailures(ip, n) } } catch (e: Exception) { }
    }

    private inline fun safe(f: () -> Unit) {
        try { f() } catch (e: Throwable) { android.util.Log.w("CodRadar", "ping task failed", e) }
    }

    companion object {
        /** Shared by every scheduler in the process, so UDP probes stay rare across screens/services. */
        val limiter = UdpProbeLimiter()
        @Volatile private var failuresLoaded = false
        @Volatile private var lastRoundMs = 0L
        const val MIN_ROUND_GAP_MS = 50_000L

        /** Servers the Servers tab shows (and pings): everything except probe-only targets. */
        fun shown(s: ServerRow) = s.role != ServerRow.ROLE_PROBE

        /** One-off round outside a capture session (widget refresh). */
        fun pingAllOnce(ctx: Context, matchActive: () -> Boolean = { false }): PingRound.Result =
            PingScheduler(ctx.applicationContext, matchActive = matchActive).pingRound(force = true)
    }
}
