package com.aksell.codradar.widget

import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.ui.Fa
import com.aksell.codradar.ui.Places

/** Pure widget data binding: which servers, in what order, with which ping colour and badge. */
object WidgetLogic {
    /** Colours of the approved design (glass.css tokens). */
    enum class PingColor(val argb: Int, val widgetArgb: Int) {
        // argb: app (glass.css tokens); widgetArgb: NetWatch widget dark palette (WidgetTheme.DARK_P)
        GREEN(0xFF3EE6A8.toInt(), 0xFF5DE2AE.toInt()),   // --mint   / NetWatch ok
        YELLOW(0xFFFFB84D.toInt(), 0xFFF4C76A.toInt()),  // --amber  / NetWatch fair
        RED(0xFFFF6B81.toInt(), 0xFFFB8B84.toInt()),     // --rose   / NetWatch bad
        GREY(0xFF6B7280.toInt(), 0x8CEAF5EF.toInt())     // --grey   / NetWatch txt2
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
        val playsText: String,    // "۹ بار"
        // v0.1.5: current ping minus this server's ping in its most recent match (Health.serverReference)
        val delta: Int? = null,
        val deltaText: String = "—",
        val deltaColor: PingColor = PingColor.GREY
    )

    /** Fresh last ping of a server, or null (never pinged, lost, or older than [STALE_PING_MS]). */
    fun freshPing(s: ServerRow, nowMs: Long): Double? =
        if (s.lastPingAtMs != null && nowMs - s.lastPingAtMs <= STALE_PING_MS) s.lastPingMs else null

    /**
     * Every match server (role "match"): the server of the match in progress first, then by
     * number of matches played on it, then most recent match, then IP. A server first seen as a
     * match server in the last 24 h gets the "جدید" badge.
     */
    fun rows(servers: List<ServerRow>, nowMs: Long, currentIp: String? = null,
             refs: Map<String, Double> = emptyMap()): List<Row> =
        servers.filter { it.role == ServerRow.ROLE_MATCH }
            .sortedWith(compareByDescending<ServerRow> { it.ip == currentIp }
                .thenByDescending { it.matchCount }
                .thenByDescending { it.lastMatchMs ?: 0L }
                .thenBy { it.ip })
            .map { s ->
                val ping = freshPing(s, nowMs)
                val d = Health.pingDelta(ping, refs[s.ip])
                Row(
                    ip = s.ip,
                    flag = Places.flag(s.country),
                    place = Places.city(s.city, s.country, s.locSource),
                    ping = ping,
                    pingText = ping?.let { Fa.ms(it) } ?: "—",
                    color = pingColor(ping),
                    isNew = s.firstMatchMs != null && nowMs - s.firstMatchMs < NEW_BADGE_MS,
                    isCurrent = s.ip == currentIp,
                    matchCount = s.matchCount,
                    playsText = "${Fa.num(s.matchCount)} بار",
                    delta = d,
                    deltaText = Health.signed(d),
                    deltaColor = Health.pingDeltaColor(d)
                )
            }

    /** Compact widget: the first [maxRows] rows and how many more ("+N", 0 = no pill). */
    fun compact(rows: List<Row>, maxRows: Int = COMPACT_ROWS): Pair<List<Row>, Int> =
        rows.take(maxRows) to (rows.size - maxRows).coerceAtLeast(0)

    // v0.1.4 compact list geometry (dp). Since v0.1.5 the 4x2 widget shows the health hero
    // instead of rows; kept (unit-tested) in case the list comes back. Old row layout geometry:
    // root padding 12+12, header 34; each row 34 + 4 top margin.
    const val COMPACT_CHROME_DP = 58
    const val COMPACT_ROW_DP = 38
    const val COMPACT_MAX_ROWS = 12

    /** How many compact rows fit in a widget [heightDp] tall (at least 1). */
    fun compactRowsFor(heightDp: Float): Int =
        ((heightDp - COMPACT_CHROME_DP) / COMPACT_ROW_DP).toInt().coerceIn(1, COMPACT_MAX_ROWS)

    /** Smallest widget height that shows [n] compact rows (the size-map breakpoints). */
    fun compactHeightFor(n: Int): Float = (COMPACT_CHROME_DP + n * COMPACT_ROW_DP).toFloat()
}
