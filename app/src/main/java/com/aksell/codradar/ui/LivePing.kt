package com.aksell.codradar.ui

import com.aksell.codradar.db.PingRow
import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.engine.Ipv4

/**
 * Which ping the Live card / notification shows (v0.1.2, pure). No ping is sent during a match,
 * so in a match it is the game's own probe RTT seen passively, else the server's last
 * out-of-match ping, each clearly marked. v0.1.4: when the match server has neither (a server
 * never seen before), the recent out-of-match pings of its neighbours: first servers in the same
 * range (/24, else the bundled offline geo range), then servers in the same city. Nothing is sent.
 */
object LivePing {
    enum class Source(val label: String) {
        OUT_OF_MATCH("پینگ بیرون از بازی"),
        PASSIVE("پینگ خود بازی"),
        LAST_BEFORE_MATCH("آخرین پینگ قبل از بازی"),
        SAME_RANGE("پینگ بازهٔ همین سرور"),
        SAME_CITY("پینگ شهر"),
        NONE("")
    }

    data class Shown(val ms: Double?, val source: Source)

    /**
     * In a match the order is: 1) the game's own probe to this server in the match, 2) this
     * server's last out-of-match ping, 3) [sameRange] median, 4) [sameCity] median, else none.
     */
    fun choose(inMatch: Boolean, passive: PingRow?, lastOut: PingRow?,
               sameRange: Double? = null, sameCity: Double? = null): Shown = when {
        inMatch && passive?.rttMs != null -> Shown(passive.rttMs, Source.PASSIVE)
        inMatch && lastOut?.rttMs != null -> Shown(lastOut.rttMs, Source.LAST_BEFORE_MATCH)
        inMatch && sameRange != null -> Shown(sameRange, Source.SAME_RANGE)
        inMatch && sameCity != null -> Shown(sameCity, Source.SAME_CITY)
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

    // ------------------------------------------------------------------ v0.1.4 neighbour fallback

    /** One out-of-match ping (ICMP, UDP replay or the game's own probe) of some server. */
    data class Sample(val ip: String, val tsMs: Long, val rttMs: Double)

    const val RECENT_MS = 30 * 60_000L          // preferred: pings from the 30 min before the match
    const val WIDE_MS = 3 * 3600_000L           // else up to 3 h before it
    const val LAST_N = 5                        // median of the latest few

    /**
     * Median of the latest [LAST_N] samples taken from [anchorMs] - 30 min to [nowMs]; if there are
     * none, from [anchorMs] - 3 h. [anchorMs] is the start of the match session.
     */
    fun recentMedian(samples: List<Sample>, anchorMs: Long, nowMs: Long): Double? {
        for (w in longArrayOf(RECENT_MS, WIDE_MS)) {
            val s = samples.filter { it.tsMs >= anchorMs - w && it.tsMs <= nowMs }
            if (s.isNotEmpty()) return median(s.sortedByDescending { it.tsMs }.take(LAST_N).map { it.rttMs })
        }
        return null
    }

    /** Other servers in the same /24 as [ip]. */
    fun slash24Peers(ip: String, servers: List<ServerRow>): List<String> =
        servers.map { it.ip }.filter { it != ip && Ipv4.sameSlash24(it, ip) }

    /** Other servers inside the offline geo range of [ip] ([range] = GeoRanges.rangeOf(ip)). */
    fun geoRangePeers(ip: String, range: LongRange?, servers: List<ServerRow>): List<String> {
        if (range == null) return emptyList()
        return servers.map { it.ip }.filter { it != ip && Ipv4.toLong(it)?.let { v -> v in range } == true }
    }

    /** Other servers with the same country and city as [target] (none when its city is unknown). */
    fun cityPeers(target: ServerRow?, servers: List<ServerRow>): List<String> {
        val country = target?.country?.trim().orEmpty(); val city = target?.city?.trim().orEmpty()
        if (country.isEmpty() || city.isEmpty()) return emptyList()
        return servers.filter {
            it.ip != target!!.ip && it.country?.trim().equals(country, true) && it.city?.trim().equals(city, true)
        }.map { it.ip }
    }

    /**
     * Steps 3 and 4 of [choose]: (range median, city median). [samplesOf] returns the out-of-match
     * samples of one IP since a time. The /24 is tried before the geo range; the city is only
     * looked at when the range has nothing.
     */
    fun neighbours(ip: String, target: ServerRow?, servers: List<ServerRow>, geoRange: LongRange?,
                   anchorMs: Long, nowMs: Long, samplesOf: (String, Long) -> List<Sample>): Pair<Double?, Double?> {
        val since = anchorMs - WIDE_MS
        fun med(ips: List<String>) = if (ips.isEmpty()) null else recentMedian(ips.flatMap { samplesOf(it, since) }, anchorMs, nowMs)
        val range = med(slash24Peers(ip, servers)) ?: med(geoRangePeers(ip, geoRange, servers))
        if (range != null) return range to null
        return null to med(cityPeers(target, servers))
    }
}
