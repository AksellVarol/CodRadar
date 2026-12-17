package com.aksell.codradar.ping

import android.content.Context
import com.aksell.codradar.db.CodDb
import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.widget.Widgets
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Periodic ICMP pings on the real network:
 *  - every [roundSec] s: every known match server (role "match");
 *  - every [fastSec] s: the server of the match in progress (set by the engine).
 * Every sample is stored in ping_samples; servers.last_ping_ms feeds the widget.
 */
class PingScheduler(
    private val ctx: Context,
    private val roundSec: Long = 60,
    private val fastSec: Long = 2,
    private val matchIdFor: (String) -> Long? = { null }
) {
    private val db = CodDb.get(ctx)
    private val pinger = IcmpPinger(ctx)
    private var sched: ScheduledExecutorService? = null
    private val pool = Executors.newFixedThreadPool(4)
    @Volatile private var fastTarget: String? = null

    fun setFastTarget(ip: String) { fastTarget = ip }
    fun clearFastTarget(ip: String) { if (fastTarget == ip) fastTarget = null }
    fun fastTarget() = fastTarget

    @Synchronized
    fun start() {
        if (sched != null) return
        sched = Executors.newScheduledThreadPool(2).also { s ->
            s.scheduleWithFixedDelay({ safe { pingRound() } }, 2, roundSec, TimeUnit.SECONDS)
            s.scheduleWithFixedDelay({ safe { fastTarget?.let { pingOne(it) } } }, fastSec, fastSec, TimeUnit.SECONDS)
        }
    }

    @Synchronized
    fun stop() {
        sched?.shutdownNow()
        sched = null
        pool.shutdownNow()
    }

    /** Pings every match server once (in parallel, 4 at a time). Blocking. */
    fun pingRound(): Int {
        val ips = db.servers(ServerRow.ROLE_MATCH).map { it.ip }
        val futures = ips.map { ip -> pool.submit(Callable { pingOne(ip) }) }
        val n = futures.count { try { it.get(10, TimeUnit.SECONDS) != null } catch (e: Exception) { false } }
        Widgets.refresh(ctx)
        return n
    }

    fun pingOne(ip: String): Double? {
        val rtt = pinger.ping(ip)
        db.insertPing(ip, System.currentTimeMillis(), rtt, "icmp", matchIdFor(ip))
        return rtt
    }

    private inline fun safe(f: () -> Unit) {
        try { f() } catch (e: Throwable) { android.util.Log.w("CodRadar", "ping task failed", e) }
    }

    companion object {
        /** One-off round outside a capture session (widget refresh, debug button). */
        fun pingAllOnce(ctx: Context): Int {
            val p = PingScheduler(ctx.applicationContext)
            return try { p.pingRound() } finally { p.stop() }
        }
    }
}
