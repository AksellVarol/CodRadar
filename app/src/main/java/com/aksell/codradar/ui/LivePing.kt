package com.aksell.codradar.ui

import com.aksell.codradar.db.PingRow

/**
 * Which ping the Live card / notification shows (v0.1.2, pure). No ping is sent during a match,
 * so in a match it is the game's own probe RTT seen passively, else the server's last
 * out-of-match ping, each clearly marked.
 */
object LivePing {
    enum class Source(val label: String) {
        OUT_OF_MATCH("پینگ بیرون از بازی"),
        PASSIVE("پینگ خود بازی"),
        LAST_BEFORE_MATCH("آخرین پینگ قبل از بازی"),
        NONE("")
    }

    data class Shown(val ms: Double?, val source: Source)

    fun choose(inMatch: Boolean, passive: PingRow?, lastOut: PingRow?): Shown = when {
        inMatch && passive?.rttMs != null -> Shown(passive.rttMs, Source.PASSIVE)
        inMatch && lastOut?.rttMs != null -> Shown(lastOut.rttMs, Source.LAST_BEFORE_MATCH)
        inMatch -> Shown(null, Source.NONE)
        lastOut != null -> Shown(lastOut.rttMs, if (lastOut.rttMs != null) Source.OUT_OF_MATCH else Source.NONE)
        else -> Shown(null, Source.NONE)
    }

    /** Median of a list (null when empty). Used everywhere an "average" ping is shown (v0.1.2). */
    fun median(v: List<Double>): Double? {
        if (v.isEmpty()) return null
        val s = v.sorted()
        val n = s.size
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2.0
    }
}
