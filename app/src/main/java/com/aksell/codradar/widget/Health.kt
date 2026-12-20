package com.aksell.codradar.widget

import com.aksell.codradar.ui.Fa
import com.aksell.codradar.ui.LivePing
import com.aksell.codradar.widget.WidgetLogic.PingColor
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * v0.1.5 widget "connection health for CoD" (Ali, 2026-12-20), pure and unit-tested.
 *
 *   score = clamp(100 - pingPenalty - jitterPenalty - lossPenalty, 0, 100)
 *   pingPenalty   0 at <= 60 ms, rising linearly to 50 at >= 200 ms
 *   jitterPenalty 0 at 0 ms,     rising linearly to 30 at >= 50 ms
 *   lossPenalty   0 at 0 %,      rising linearly to 20 at >= 5 %
 *   level: >= 75 خوب (mint), 50..74 متوسط (amber), < 50 ضعیف (rose)
 *
 * "Now" = the measurement of the latest refresh-arrow tap to the last match's server;
 * "last match" = that match's own in-match data. Delta = now - last match, in points.
 */
object Health {
    enum class Level(val label: String, val color: PingColor) {
        GOOD("خوب", PingColor.GREEN),
        MEDIUM("متوسط", PingColor.YELLOW),
        BAD("ضعیف", PingColor.RED)
    }

    /** One connection measurement: median ping, jitter (ms) and loss (%). */
    data class Measure(val pingMs: Double, val jitterMs: Double = 0.0, val lossPct: Double = 0.0)

    private fun ramp(v: Double, from: Double, to: Double, max: Double): Double = when {
        v.isNaN() || v <= from -> 0.0
        v >= to -> max
        else -> max * (v - from) / (to - from)
    }

    fun pingPenalty(ms: Double) = ramp(ms, 60.0, 200.0, 50.0)
    fun jitterPenalty(ms: Double) = ramp(ms, 0.0, 50.0, 30.0)
    fun lossPenalty(pct: Double) = ramp(pct, 0.0, 5.0, 20.0)

    fun score(pingMs: Double, jitterMs: Double = 0.0, lossPct: Double = 0.0): Int =
        (100.0 - pingPenalty(pingMs) - jitterPenalty(jitterMs) - lossPenalty(lossPct)).coerceIn(0.0, 100.0).roundToInt()

    fun score(m: Measure): Int = score(m.pingMs, m.jitterMs, m.lossPct)

    fun level(score: Int): Level = when {
        score >= 75 -> Level.GOOD
        score >= 50 -> Level.MEDIUM
        else -> Level.BAD
    }

    /** Mean absolute difference of consecutive samples (time order); 0 with fewer than two. */
    fun jitter(samples: List<Double>): Double {
        if (samples.size < 2) return 0.0
        var s = 0.0
        for (i in 1 until samples.size) s += abs(samples[i] - samples[i - 1])
        return s / (samples.size - 1)
    }

    /**
     * "Now" from the samples of one refresh round to one server, in time order (null = no reply).
     * Null when nothing was answered. One sample -> jitter 0.
     */
    fun measureOf(samples: List<Double?>): Measure? {
        val ok = samples.filterNotNull()
        if (ok.isEmpty()) return null
        val loss = 100.0 * (samples.size - ok.size) / samples.size
        return Measure(LivePing.median(ok)!!, jitter(ok), loss)
    }

    /** Share of a match spent in gaps (silence, lag spikes, reconnects), in %; 0 when unknown. */
    fun gapLossPct(gapsMs: List<Long>, durationMs: Long): Double {
        if (durationMs <= 0 || gapsMs.isEmpty()) return 0.0
        return (100.0 * gapsMs.sumOf { it.coerceAtLeast(0) } / durationMs).coerceIn(0.0, 100.0)
    }

    /**
     * A finished match: ping = median of the game's own in-match probes, else the last pre-match
     * ping of its server, else the v0.1.4 neighbour fallback ([neighbour], asked only when needed).
     * Jitter from the probes' variation, loss from the match's gaps.
     */
    fun matchMeasure(probes: List<Double>, preMatchMs: Double?, lossPct: Double = 0.0, neighbour: () -> Double? = { null }): Measure? {
        val ping = LivePing.median(probes) ?: preMatchMs ?: neighbour() ?: return null
        return Measure(ping, jitter(probes), lossPct)
    }

    /** Health delta: null (no previous match or no "now") or now - last. */
    fun delta(now: Int?, last: Int?): Int? = if (now == null || last == null) null else now - last

    /** Health delta colour: better (+) green, worse (-) red, equal or unknown grey. */
    fun healthDeltaColor(d: Int?): PingColor = when {
        d == null || d == 0 -> PingColor.GREY
        d > 0 -> PingColor.GREEN
        else -> PingColor.RED
    }

    // ------------------------------------------------------------------ per-server ping delta

    /**
     * Reference ping of a server: its most recent match's in-match probe median, else its last
     * ping before that match; null when it has neither (or never had a match).
     */
    fun serverReference(lastMatchProbes: List<Double>, preMatchMs: Double?): Double? =
        LivePing.median(lastMatchProbes) ?: preMatchMs

    /** Ping delta in whole ms (current - reference), null when either is missing. */
    fun pingDelta(nowMs: Double?, refMs: Double?): Int? =
        if (nowMs == null || refMs == null || nowMs.isNaN() || refMs.isNaN()) null
        else Math.round(nowMs).toInt() - Math.round(refMs).toInt()

    /** Ping delta colour: lower ping (-) green, higher (+) red, equal or unknown grey. */
    fun pingDeltaColor(d: Int?): PingColor = when {
        d == null || d == 0 -> PingColor.GREY
        d < 0 -> PingColor.GREEN
        else -> PingColor.RED
    }

    const val MINUS = "\u2212"

    /** "+۱۱", "−۱۹" (true minus), "۰", or "—" for unknown. */
    fun signed(d: Int?): String = when {
        d == null -> "—"
        d > 0 -> "+" + Fa.num(d)
        d < 0 -> MINUS + Fa.num(-d)
        else -> Fa.num(0)
    }

    // ------------------------------------------------------------------ hero (top of both widgets)

    data class Hero(
        val score: Int?,              // null = no "now" measurement
        val scoreText: String,        // "۸۲" or "—"
        val level: Level?,
        val color: PingColor,         // score colour (level), grey when unknown
        val delta: Int?,
        val deltaText: String,        // "+۱۱" / "−۱۳" / "۰" / "—"
        val deltaColor: PingColor,
        val hasMatch: Boolean,        // a finished match exists
        // small widget line: "پینگ ۱۱۱ms (−۱۹) · فرانکفورت" for the last match's server
        val serverPingText: String,   // "۱۱۱" or "—"
        val serverDeltaText: String,
        val serverColor: PingColor,
        val serverPlace: String
    )

    /**
     * [now] = latest refresh tap to the last match's server; [lastMatchScore] = that match's
     * stored score; [serverPingMs] = current ping of that server; [serverRefMs] = its reference.
     */
    fun hero(now: Measure?, lastMatchScore: Int?, hasMatch: Boolean,
             serverPingMs: Double?, serverRefMs: Double?, serverPlace: String?): Hero {
        val s = now?.let { score(it) }
        val lv = s?.let { level(it) }
        val d = delta(s, if (hasMatch) lastMatchScore else null)
        val pd = pingDelta(serverPingMs, serverRefMs)
        return Hero(
            score = s,
            scoreText = s?.let { Fa.num(it) } ?: "—",
            level = lv,
            color = lv?.color ?: PingColor.GREY,
            delta = d,
            deltaText = signed(d),
            deltaColor = healthDeltaColor(d),
            hasMatch = hasMatch,
            serverPingText = serverPingMs?.let { Fa.ms(it) } ?: "—",
            serverDeltaText = signed(pd),
            serverColor = if (pd == null) WidgetLogic.pingColor(serverPingMs) else pingDeltaColor(pd),
            serverPlace = serverPlace.orEmpty()
        )
    }
}
