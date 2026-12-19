package com.aksell.codradar.export

import com.aksell.codradar.db.DisconnectRow
import com.aksell.codradar.db.MatchRow
import com.aksell.codradar.db.PingRow
import com.aksell.codradar.db.ServerRow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** RFC 4180 CSV writing (comma, CRLF, quotes doubled). Starts with a UTF-8 BOM so Excel reads Persian/accents. */
class CsvWriter(private val sb: StringBuilder = StringBuilder()) {
    fun row(vararg cells: Any?): CsvWriter = row(cells.toList())

    fun row(cells: List<Any?>): CsvWriter {
        cells.forEachIndexed { i, c ->
            if (i > 0) sb.append(',')
            sb.append(escape(c))
        }
        sb.append("\r\n")
        return this
    }

    fun blank(): CsvWriter { sb.append("\r\n"); return this }

    override fun toString() = sb.toString()

    companion object {

        const val BOM = "\uFEFF"

        fun escape(v: Any?): String {
            val s = when (v) {
                null -> ""
                is Double -> if (v == Math.floor(v) && !v.isInfinite() && Math.abs(v) < 1e15) v.toLong().toString() else String.format(java.util.Locale.US, "%.1f", v)
                else -> v.toString()
            }
            val needs = s.any { it == ',' || it == '"' || it == '\n' || it == '\r' } || s.startsWith(" ") || s.endsWith(" ")
            return if (needs) "\"" + s.replace("\"", "\"\"") + "\"" else s
        }
    }
}

/**
 * Builds the two CSV exports:
 *  - whole database: four sections (servers, matches, pings, disconnects) in one file,
 *    each introduced by a "# section" row and its header row, separated by a blank line;
 *  - single match: a summary section plus that match's pings and disconnect events.
 * Times are written twice: local "yyyy-MM-dd HH:mm:ss" in [zone] and epoch milliseconds.
 */
class CsvExport(private val zone: ZoneId) {
    private val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(zone)

    fun time(ms: Long?): String? = ms?.let { fmt.format(Instant.ofEpochMilli(it)) }

    val serverHeader = listOf("ip", "role", "country", "city", "location_source", "asn", "hostname",
        "first_seen", "last_seen", "first_match", "last_match", "match_count", "last_port",
        "last_ping_ms", "last_ping_at", "last_probe_rtt_ms", "location_origin", "last_ping_kind")
    val matchHeader = listOf("match_id", "server_ip", "server_port", "country", "city", "start", "end",
        "duration_s", "bytes_out", "bytes_in", "pkts_out", "pkts_in", "flows", "reconnects", "lag_spikes",
        "max_gap_ms", "confidence", "status", "hostname", "start_epoch_ms", "end_epoch_ms", "location_source", "location_origin")
    val pingHeader = listOf("ping_id", "server_ip", "time", "rtt_ms", "kind", "match_id", "epoch_ms", "context")

    val disconnectHeader = listOf("event_id", "match_id", "server_ip", "time", "kind", "gap_ms", "old_port", "new_port", "epoch_ms")

    private fun serverCells(s: ServerRow) = listOf(s.ip, s.role, s.country, s.city, s.locSource, s.asn, s.hostname,
        time(s.firstSeenMs), time(s.lastSeenMs), time(s.firstMatchMs), time(s.lastMatchMs), s.matchCount, s.lastPort,
        s.lastPingMs, time(s.lastPingAtMs), s.lastProbeRttMs, locationOrigin(s.locSource), s.lastPingKind)

    private fun matchCells(m: MatchRow, server: ServerRow?) = com.aksell.codradar.geo.Backfill.place(m, server).let { p -> listOf(m.id, m.serverIp, m.serverPort,
        p.country, p.city,
        time(m.startMs), time(m.endMs), m.endMs?.let { (it - m.startMs) / 1000 }, m.bytesOut, m.bytesIn, m.pktsOut, m.pktsIn,
        m.flows, m.reconnects, m.lagSpikes, m.maxGapMs, m.confidence, m.status, m.hostname, m.startMs, m.endMs, p.locSource, locationOrigin(p.locSource)) }

    private fun pingCells(p: PingRow) = listOf(p.id, p.serverIp, time(p.tsMs), p.rttMs ?: "lost", p.kind, p.matchId, p.tsMs, p.context)

    private fun discCells(d: DisconnectRow) = listOf(d.id, d.matchId, d.serverIp, time(d.tsMs), d.kind, d.gapMs, d.oldPort, d.newPort, d.tsMs)

    fun wholeDatabase(servers: List<ServerRow>, matches: List<MatchRow>, pings: List<PingRow>, disconnects: List<DisconnectRow>): String {
        val byIp = servers.associateBy { it.ip }
        val w = CsvWriter()
        w.row("# servers").row(serverHeader)
        servers.forEach { w.row(serverCells(it)) }
        w.blank().row("# matches").row(matchHeader)
        matches.forEach { w.row(matchCells(it, byIp[it.serverIp])) }
        w.blank().row("# pings").row(pingHeader)
        pings.forEach { w.row(pingCells(it)) }
        w.blank().row("# disconnects").row(disconnectHeader)
        disconnects.forEach { w.row(discCells(it)) }
        return CsvWriter.BOM + w.toString()
    }

    fun singleMatch(match: MatchRow, server: ServerRow?, pings: List<PingRow>, disconnects: List<DisconnectRow>): String {
        val w = CsvWriter()
        w.row("# match").row(matchHeader).row(matchCells(match, server))
        val rtts = pings.mapNotNull { it.rttMs }
        w.blank().row("# ping summary").row("samples", "lost", "min_ms", "avg_ms", "max_ms", "median_ms")
        w.row(pings.size, pings.count { it.rttMs == null }, rtts.minOrNull(), if (rtts.isEmpty()) null else rtts.average(), rtts.maxOrNull(),
            com.aksell.codradar.ui.LivePing.median(rtts))
        w.blank().row("# pings").row(pingHeader)
        pings.forEach { w.row(pingCells(it)) }
        w.blank().row("# disconnects").row(disconnectHeader)
        disconnects.forEach { w.row(discCells(it)) }
        return CsvWriter.BOM + w.toString()
    }

    companion object {
        /** v0.1.2 (L4): offline (bundled list / ranges / inference) or online (looked up, cached). */
        fun locationOrigin(source: String?): String = when (source) {
            "exact", "range", "subnet24", "inferred" -> "offline"
            "online" -> "online"
            else -> ""
        }

        fun matchFileName(m: MatchRow, zone: ZoneId): String =
            "codradar-match-${m.id}-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").withZone(zone).format(Instant.ofEpochMilli(m.startMs)) + ".csv"

        fun databaseFileName(nowMs: Long, zone: ZoneId): String =
            "codradar-database-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").withZone(zone).format(Instant.ofEpochMilli(nowMs)) + ".csv"
    }
}
