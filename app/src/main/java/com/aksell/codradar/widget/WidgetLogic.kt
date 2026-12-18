package com.aksell.codradar.widget

import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.ui.Fa
import com.aksell.codradar.ui.Places

/** Pure widget data binding: which servers, in what order, with which ping colour and badge. */
object WidgetLogic {
    /** Colours of the approved design (glass.css tokens). */
    enum class PingColor(val argb: Int) {
        GREEN(0xFF3EE6A8.toInt()),   // --mint
        YELLOW(0xFFFFB84D.toInt()),  // --amber
        RED(0xFFFF6B81.toInt()),     // --rose
        GREY(0xFF6B7280.toInt())     // --grey
    }

    const val NEW_BADGE_MS = 24L * 3600 * 1000
    /** A ping older than this is shown grey (stale). */
    const val STALE_PING_MS = 6L * 3600 * 1000
    const val COMPACT_ROWS = 3

    /** green < 80 ms, yellow 80-120 ms, red > 120 ms, grey when there is no value. */
    fun pingColor(ms: Double?): PingColor = when {
        ms == null || ms.isNaN() || ms < 0 -> PingColor.GREY
        ms < 80.0 -> PingColor.GREEN
        ms <= 120.0 -> PingColor.YELLOW
        else -> PingColor.RED
    }

    data class Row(
        val ip: String,
        val flag: String,
        val place: String,        // Persian city
        val ping: Double?,        // fresh ping or null
        val pingText: String,     // "۶۸" or "—"
        val color: PingColor,
        val isNew: Boolean,
        val isCurrent: Boolean,
        val matchCount: Int,
        val playsText: String     // "۹ بار"
    )

    /** Fresh last ping of a server, or null (never pinged, lost, or older than [STALE_PING_MS]). */
    fun freshPing(s: ServerRow, nowMs: Long): Double? =
        if (s.lastPingAtMs != null && nowMs - s.lastPingAtMs <= STALE_PING_MS) s.lastPingMs else null

    /**
     * Every match server (role "match"): the server of the match in progress first, then by
     * number of matches played on it, then most recent match, then IP. A server first seen as a
     * match server in the last 24 h gets the "جدید" badge.
     */
    fun rows(servers: List<ServerRow>, nowMs: Long, currentIp: String? = null): List<Row> =
        servers.filter { it.role == ServerRow.ROLE_MATCH }
            .sortedWith(compareByDescending<ServerRow> { it.ip == currentIp }
                .thenByDescending { it.matchCount }
                .thenByDescending { it.lastMatchMs ?: 0L }
                .thenBy { it.ip })
            .map { s ->
                val ping = freshPing(s, nowMs)
                Row(
                    ip = s.ip,
                    flag = Places.flag(s.country),
                    place = Places.city(s.city, s.country),
                    ping = ping,
                    pingText = ping?.let { Fa.ms(it) } ?: "—",
                    color = pingColor(ping),
                    isNew = s.firstMatchMs != null && nowMs - s.firstMatchMs < NEW_BADGE_MS,
                    isCurrent = s.ip == currentIp,
                    matchCount = s.matchCount,
                    playsText = "${Fa.num(s.matchCount)} بار"
                )
            }

    /** Compact 4x2: the first [COMPACT_ROWS] rows and how many more ("+N", 0 = no pill). */
    fun compact(rows: List<Row>): Pair<List<Row>, Int> =
        rows.take(COMPACT_ROWS) to (rows.size - COMPACT_ROWS).coerceAtLeast(0)
}
