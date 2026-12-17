package com.aksell.codradar.widget

import com.aksell.codradar.db.ServerRow

/** Pure widget data binding: which servers, in what order, with which ping colour and badge. */
object WidgetLogic {
    enum class PingColor(val argb: Int) {
        GREEN(0xFF2ECC71.toInt()),
        YELLOW(0xFFF1C40F.toInt()),
        RED(0xFFE74C3C.toInt()),
        GREY(0xFF8E8E93.toInt())
    }

    const val NEW_BADGE_MS = 24L * 3600 * 1000
    /** A ping older than this is shown grey (stale). */
    const val STALE_PING_MS = 6L * 3600 * 1000

    /** green < 80 ms, yellow 80-120 ms, red > 120 ms, grey when there is no value. */
    fun pingColor(ms: Double?): PingColor = when {
        ms == null || ms.isNaN() || ms < 0 -> PingColor.GREY
        ms < 80.0 -> PingColor.GREEN
        ms <= 120.0 -> PingColor.YELLOW
        else -> PingColor.RED
    }

    data class Row(
        val ip: String,
        val place: String,
        val pingText: String,
        val color: PingColor,
        val isNew: Boolean,
        val matchCount: Int
    )

    /**
     * Every match server (role "match"), newest match first; servers never matched (seeded)
     * after them by IP. A server detected as a match server in the last 24 h gets the "new" badge.
     */
    fun rows(servers: List<ServerRow>, nowMs: Long): List<Row> =
        servers.filter { it.role == ServerRow.ROLE_MATCH }
            .sortedWith(compareByDescending<ServerRow> { it.lastMatchMs ?: 0L }.thenBy { it.ip })
            .map { s ->
                val fresh = s.lastPingAtMs != null && nowMs - s.lastPingAtMs <= STALE_PING_MS
                val ping = if (fresh) s.lastPingMs else null
                Row(
                    ip = s.ip,
                    place = listOfNotNull(s.city?.takeIf { it.isNotEmpty() }, s.country?.takeIf { it.isNotEmpty() })
                        .firstOrNull() ?: "?",
                    pingText = ping?.let { "${Math.round(it)} ms" } ?: "—",
                    color = pingColor(ping),
                    isNew = s.firstMatchMs != null && nowMs - s.firstMatchMs < NEW_BADGE_MS,
                    matchCount = s.matchCount
                )
            }
}
