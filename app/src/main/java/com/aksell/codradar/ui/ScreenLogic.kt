package com.aksell.codradar.ui

import com.aksell.codradar.db.DisconnectRow
import com.aksell.codradar.db.MatchRow
import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.widget.WidgetLogic
import java.time.Instant
import java.time.ZoneId

/** Data shaping for the three screens (pure Kotlin, unit-tested). */
object ScreenLogic {

    // ------------------------------------------------------------------ servers tab

    data class Summary(val servers: Int, val cities: Int, val matches: Int)

    data class CityGroup(
        val country: String?,
        val city: String?,
        val flag: String,
        val name: String,             // Persian
        val servers: List<ServerRow>,
        val matchCount: Int,
        val bestPing: Double?,        // best fresh ping among its servers
        val avgPing: Double?,         // 24 h average of its servers' pings
        val isNew: Boolean
    ) {
        val played get() = matchCount > 0 || servers.any { it.role == ServerRow.ROLE_MATCH }
    }

    private fun key(s: ServerRow) = (s.country ?: "") + "|" + (s.city ?: "")

    fun summary(servers: List<ServerRow>, matches: Int) =
        Summary(servers.size, servers.filter { it.country != null || it.city != null }.map { key(it) }.distinct().size, matches)

    /**
     * Groups servers by city. Returns (played, others): played = cities with a match server or a
     * recorded match, most matches first; others by server count.
     */
    fun cityGroups(servers: List<ServerRow>, avg24hByIp: Map<String, Double>, nowMs: Long): Pair<List<CityGroup>, List<CityGroup>> {
        val groups = servers.groupBy { key(it) }.map { (_, list) ->
            val f = list.first()
            val fresh = list.mapNotNull { WidgetLogic.freshPing(it, nowMs) }
            val avgs = list.mapNotNull { avg24hByIp[it.ip] }
            CityGroup(
                country = f.country, city = f.city, flag = Places.flag(f.country), name = Places.city(f.city, f.country),
                servers = list.sortedWith(compareByDescending<ServerRow> { it.matchCount }.thenBy { it.ip }),
                matchCount = list.sumOf { it.matchCount },
                bestPing = fresh.minOrNull(),
                avgPing = if (avgs.isEmpty()) null else avgs.average(),
                isNew = list.any { it.firstMatchMs != null && nowMs - it.firstMatchMs < WidgetLogic.NEW_BADGE_MS }
            )
        }
        val played = groups.filter { it.played }
            .sortedWith(compareByDescending<CityGroup> { it.matchCount }.thenBy { it.bestPing ?: Double.MAX_VALUE }.thenBy { it.name })
        val others = groups.filter { !it.played }
            .sortedWith(compareByDescending<CityGroup> { it.servers.size }.thenBy { it.name })
        return played to others
    }

    fun citySubtitle(g: CityGroup): String =
        if (g.played) "${Fa.num(g.servers.size)} سرور · ${Fa.num(g.matchCount)} بازی" else "${Fa.num(g.servers.size)} سرور"

    // ------------------------------------------------------------------ history tab

    /** Where a match was played: its server's current location, else the match's own copy (DB v2). */
    fun matchPlace(m: MatchRow, s: ServerRow?) = com.aksell.codradar.geo.Backfill.place(m, s)

    enum class Tone { OK, WARN, BAD, NEUTRAL }

    data class Tag(val text: String, val tone: Tone)

    /** Disconnects of a match = reconnects + long gaps (>= 3 s); lag spikes are counted separately. */
    fun drops(d: List<DisconnectRow>) = d.filter { it.kind == "reconnect" || it.kind == "gap" }

    /**
     * سالم: no drop. قطع شد: the match ended within 15 s of a long gap (the game never came back).
     * قطعی N · برگشت: 1-2 drops and it reconnected. قطعی N: 3-4 (warn) or 5+ (bad).
     */
    fun tag(m: MatchRow, d: List<DisconnectRow>): Tag {
        if (m.status == "active") return Tag("در حال بازی", Tone.NEUTRAL)
        val drops = drops(d)
        val lastGap = d.filter { it.kind == "gap" }.maxOfOrNull { it.tsMs }
        if (m.endMs != null && lastGap != null && m.endMs - lastGap <= 15_000 &&
            d.none { it.kind == "reconnect" && it.tsMs > lastGap }) return Tag("قطع شد", Tone.BAD)
        val n = drops.size
        return when {
            n == 0 -> Tag("سالم", Tone.OK)
            n <= 2 -> Tag("قطعی ${Fa.num(n)} · برگشت", Tone.WARN)
            n <= 4 -> Tag("قطعی ${Fa.num(n)}", Tone.WARN)
            else -> Tag("قطعی ${Fa.num(n)}", Tone.BAD)
        }
    }

    /** Ping column of a history row: average, or "p10–p90" when the spread is >= 10 ms; "—" when none. */
    fun pingSummary(rtts: List<Double>): Pair<String, WidgetLogic.PingColor> {
        if (rtts.isEmpty()) return "—" to WidgetLogic.PingColor.GREY
        val s = rtts.sorted()
        val avg = s.average()
        val p10 = s[((s.size - 1) * 0.1).toInt()]
        val p90 = s[Math.ceil((s.size - 1) * 0.9).toInt()]
        val text = if (s.size >= 5 && p90 - p10 >= 10) "${Fa.ms(p10)}–${Fa.ms(p90)}" else Fa.ms(avg)
        return text to WidgetLogic.pingColor(avg)
    }

    data class DaySection(val header: String, val matches: List<MatchRow>)

    /** Matches (any order) grouped by local day, newest day and newest match first. */
    fun byDay(matches: List<MatchRow>, nowMs: Long, zone: ZoneId): List<DaySection> =
        matches.sortedByDescending { it.startMs }
            .groupBy { Instant.ofEpochMilli(it.startMs).atZone(zone).toLocalDate() }
            .map { (_, l) -> DaySection(Fa.dayHeader(l.first().startMs, nowMs, zone), l) }

    // ------------------------------------------------------------------ live tab

    data class LiveStats(val drops: Int, val dropSeconds: Long, val lags: Int, val durationMs: Long)

    fun liveStats(m: MatchRow, d: List<DisconnectRow>, nowMs: Long): LiveStats {
        val drops = drops(d)
        val end = if (m.status == "active") nowMs else (m.endMs ?: nowMs)
        return LiveStats(drops.size, drops.sumOf { it.gapMs ?: 0L } / 1000, maxOf(m.lagSpikes, d.count { it.kind == "lag_spike" }), end - m.startMs)
    }

    /** "قطعی · ۴۰ ثانیه" or "قطعی" when no downtime was measured. */
    fun dropsLabel(s: LiveStats) = if (s.dropSeconds > 0) "قطعی · ${Fa.num(s.dropSeconds)} ثانیه" else "قطعی"
}
