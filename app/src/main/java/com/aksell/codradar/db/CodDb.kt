package com.aksell.codradar.db

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.aksell.codradar.geo.Location

/**
 * The persistent CodRadar database (framework SQLite, file "codradar.db" in app data).
 * Nothing is ever deleted automatically; it survives restarts and app updates.
 * Schema changes must only ADD (onUpgrade never drops tables).
 */
class CodDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, NAME, null, VERSION) {

    companion object {
        const val NAME = "codradar.db"
        const val VERSION = 3   // v2 (0.1.1): matches.country/city/loc_source; v3 (0.1.2): see onUpgrade

        /** A reconnect shorter than this (v0.1.1 data) was a socket swap, not a drop. */
        const val RECONNECT_MIN_GAP_MS = 1_000L

        @Volatile private var inst: CodDb? = null
        fun get(context: Context): CodDb = inst ?: synchronized(this) {
            inst ?: CodDb(context).also { inst = it }
        }

        private val ROLE_RANK = mapOf(ServerRow.ROLE_KNOWN to 0, ServerRow.ROLE_PROBE to 1, ServerRow.ROLE_MATCH to 2)
        fun strongerRole(a: String?, b: String): String =
            if ((ROLE_RANK[a] ?: -1) >= (ROLE_RANK[b] ?: -1)) a ?: b else b
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE servers (
            ip TEXT PRIMARY KEY, role TEXT NOT NULL, country TEXT, city TEXT, loc_source TEXT, asn TEXT,
            hostname TEXT, first_seen INTEGER NOT NULL, last_seen INTEGER NOT NULL, first_match INTEGER,
            last_match INTEGER, match_count INTEGER NOT NULL DEFAULT 0, last_port INTEGER,
            last_ping_ms REAL, last_ping_at INTEGER, last_probe_rtt INTEGER, last_ping_kind TEXT)""")
        db.execSQL("""CREATE TABLE matches (
            id INTEGER PRIMARY KEY AUTOINCREMENT, session_key TEXT NOT NULL UNIQUE, server_ip TEXT NOT NULL,
            server_port INTEGER NOT NULL, start_ms INTEGER NOT NULL, end_ms INTEGER, confirmed_ms INTEGER,
            bytes_out INTEGER NOT NULL DEFAULT 0, bytes_in INTEGER NOT NULL DEFAULT 0,
            pkts_out INTEGER NOT NULL DEFAULT 0, pkts_in INTEGER NOT NULL DEFAULT 0,
            flows INTEGER NOT NULL DEFAULT 1, reconnects INTEGER NOT NULL DEFAULT 0,
            lag_spikes INTEGER NOT NULL DEFAULT 0, max_gap_ms INTEGER NOT NULL DEFAULT 0,
            confidence TEXT, status TEXT NOT NULL, hostname TEXT, country TEXT, city TEXT, loc_source TEXT)""")
        db.execSQL("""CREATE TABLE ping_samples (
            id INTEGER PRIMARY KEY AUTOINCREMENT, server_ip TEXT NOT NULL, ts INTEGER NOT NULL,
            rtt_ms REAL, kind TEXT NOT NULL, match_id INTEGER, context TEXT)""")
        db.execSQL("""CREATE TABLE disconnects (
            id INTEGER PRIMARY KEY AUTOINCREMENT, match_id INTEGER, server_ip TEXT NOT NULL, ts INTEGER NOT NULL,
            kind TEXT NOT NULL, gap_ms INTEGER, old_port INTEGER, new_port INTEGER)""")
        db.execSQL("""CREATE TABLE geo_cache (
            ip TEXT PRIMARY KEY, country TEXT, city TEXT, asn TEXT, fetched_ms INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX idx_ping_server_ts ON ping_samples(server_ip, ts)")
        db.execSQL("CREATE INDEX idx_ping_match ON ping_samples(match_id)")
        db.execSQL("CREATE INDEX idx_disc_match ON disconnects(match_id)")
        db.execSQL("CREATE INDEX idx_match_start ON matches(start_ms)")
        createV3Tables(db)
    }

    private fun createV3Tables(db: SQLiteDatabase) {
        // the game's own UDP 7500 probe payload per server, replayed (rarely) for UDP RTT
        db.execSQL("""CREATE TABLE IF NOT EXISTS probe_templates (
            ip TEXT PRIMARY KEY, payload BLOB NOT NULL, learned_ms INTEGER NOT NULL,
            ok INTEGER NOT NULL DEFAULT 0, fail INTEGER NOT NULL DEFAULT 0, last_try_ms INTEGER)""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // ALTER TABLE ... ADD COLUMN only. Never drop user history.
        if (oldVersion < 2) {
            addColumnIfMissing(db, "matches", "country", "TEXT")
            addColumnIfMissing(db, "matches", "city", "TEXT")
            addColumnIfMissing(db, "matches", "loc_source", "TEXT")
        }
        if (oldVersion < 3) {
            // v0.1.2. Data is relabelled, never deleted.
            addColumnIfMissing(db, "ping_samples", "context", "TEXT")
            addColumnIfMissing(db, "servers", "last_ping_kind", "TEXT")
            createV3Tables(db)
            // v0.1.1 pinged during matches (ICMP, match_id set): keep those rows, mark them as legacy
            db.execSQL("UPDATE ping_samples SET context=CASE WHEN match_id IS NOT NULL THEN 'in_match_legacy' ELSE 'out_of_match' END WHERE context IS NULL")
            db.execSQL("UPDATE servers SET last_ping_kind='icmp' WHERE last_ping_ms IS NOT NULL AND last_ping_kind IS NULL")
            // "reconnects" with < 1 s silence were the game swapping sockets, not drops
            db.execSQL("UPDATE disconnects SET kind='flow_switch' WHERE kind='reconnect' AND COALESCE(gap_ms,0) < $RECONNECT_MIN_GAP_MS")
            db.execSQL("UPDATE matches SET reconnects=(SELECT COUNT(*) FROM disconnects d WHERE d.match_id=matches.id AND d.kind='reconnect')")
            // a probe (UDP 7500) to a match server overwrote its match port: restore the last match port
            db.execSQL("UPDATE servers SET last_port=(SELECT m.server_port FROM matches m WHERE m.server_ip=servers.ip ORDER BY m.start_ms DESC LIMIT 1) " +
                "WHERE last_port=7500 AND EXISTS(SELECT 1 FROM matches m WHERE m.server_ip=servers.ip)")
        }
    }

    private fun addColumnIfMissing(db: SQLiteDatabase, table: String, column: String, type: String) {
        val has = db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val i = c.getColumnIndex("name")
            generateSequence { if (c.moveToNext()) c.getString(i) else null }.any { it.equals(column, ignoreCase = true) }
        }
        if (!has) db.execSQL("ALTER TABLE $table ADD COLUMN $column $type")
    }

    /** Runs [block] in one transaction (fast bulk inserts). */
    @Synchronized
    fun <T> tx(block: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try { val r = block(); db.setTransactionSuccessful(); return r } finally { db.endTransaction() }
    }

    // ------------------------------------------------------------------ servers

    /** Inserts the server or updates last_seen/role (role only ever goes up: known < probe < match). */
    @Synchronized
    fun touchServer(ip: String, role: String, nowMs: Long, port: Int? = null, hostname: String? = null): Boolean {
        val db = writableDatabase
        val cur = db.rawQuery("SELECT role FROM servers WHERE ip=?", arrayOf(ip))
        val old = cur.use { if (it.moveToFirst()) it.getString(0) else null }
        val cv = ContentValues()
        cv.put("role", strongerRole(old, role))
        cv.put("last_seen", nowMs)
        if (port != null) cv.put("last_port", port)
        if (!hostname.isNullOrEmpty()) cv.put("hostname", hostname)
        return if (old == null) {
            cv.put("ip", ip); cv.put("first_seen", nowMs)
            db.insert("servers", null, cv)
            true
        } else {
            db.update("servers", cv, "ip=?", arrayOf(ip))
            false
        }
    }

    /** Seeds a bundled server without touching existing rows. */
    @Synchronized
    fun seedServer(ip: String, role: String, loc: Location?, nowMs: Long, port: Int? = null) {
        val cv = ContentValues().apply {
            put("ip", ip); put("role", role); put("first_seen", nowMs); put("last_seen", nowMs)
            if (port != null) put("last_port", port)
            if (loc != null) { put("country", loc.country); put("city", loc.city); put("loc_source", loc.source.code); put("asn", loc.asn) }
        }
        writableDatabase.insertWithOnConflict("servers", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        if (role == ServerRow.ROLE_MATCH)
            writableDatabase.execSQL("UPDATE servers SET role='match' WHERE ip=?", arrayOf(ip))
    }

    /** Sets a server's location and copies it onto its matches that have none (or only a guess). */
    @Synchronized
    fun setLocation(ip: String, loc: Location) {
        val cv = ContentValues().apply {
            put("country", loc.country); put("city", loc.city); put("loc_source", loc.source.code)
            if (loc.asn != null) put("asn", loc.asn)
        }
        writableDatabase.update("servers", cv, "ip=?", arrayOf(ip))
        val m = ContentValues().apply { put("country", loc.country); put("city", loc.city); put("loc_source", loc.source.code) }
        val where = if (loc.isApprox) "server_ip=? AND COALESCE(country,'')='' AND COALESCE(city,'')=''"
        else "server_ip=? AND ((COALESCE(country,'')='' AND COALESCE(city,'')='') OR loc_source IN ('subnet24','inferred'))"
        writableDatabase.update("matches", m, where, arrayOf(ip))
    }

    @Synchronized
    fun setMatchLocation(id: Long, country: String, city: String, source: String?) {
        val cv = ContentValues().apply { put("country", country); put("city", city); if (source != null) put("loc_source", source) else putNull("loc_source") }
        writableDatabase.update("matches", cv, "id=?", arrayOf(id.toString()))
    }

    /** Geo-cache rows (online answers) as ip -> location, to seed neighbour inference. */
    fun allCachedGeo(): Map<String, Location> =
        readableDatabase.rawQuery("SELECT ip, country, city, asn FROM geo_cache", null).use { c ->
            val out = LinkedHashMap<String, Location>()
            while (c.moveToNext()) {
                val co = c.getString(1) ?: ""; val ci = c.getString(2) ?: ""
                if (co.isNotEmpty() || ci.isNotEmpty()) out[c.getString(0)] = Location(co, ci, Location.Source.ONLINE, c.getString(3))
            }
            out
        }

    @Synchronized
    fun setAsnIfMissing(ip: String, asn: String) {
        writableDatabase.execSQL("UPDATE servers SET asn=? WHERE ip=? AND asn IS NULL", arrayOf(asn, ip))
    }

    @Synchronized
    fun markMatchServer(ip: String, port: Int, nowMs: Long) {
        writableDatabase.execSQL(
            "UPDATE servers SET role='match', match_count=match_count+1, last_port=?, last_match=?, " +
                "first_match=COALESCE(first_match, ?) WHERE ip=?", arrayOf<Any>(port, nowMs, nowMs, ip))
    }

    fun server(ip: String): ServerRow? =
        readableDatabase.rawQuery("SELECT * FROM servers WHERE ip=?", arrayOf(ip)).use { if (it.moveToFirst()) serverOf(it) else null }

    fun servers(role: String? = null): List<ServerRow> {
        val c = if (role == null) readableDatabase.rawQuery("SELECT * FROM servers ORDER BY first_seen, ip", null)
        else readableDatabase.rawQuery("SELECT * FROM servers WHERE role=? ORDER BY first_seen, ip", arrayOf(role))
        return c.use { cur -> generateSequence { if (cur.moveToNext()) serverOf(cur) else null }.toList() }
    }

    // ------------------------------------------------------------------ matches

    @Synchronized
    fun insertMatch(sessionKey: String, ip: String, port: Int, startMs: Long, confirmedMs: Long, confidence: String, hostname: String?): Long {
        val cv = ContentValues().apply {
            put("session_key", sessionKey); put("server_ip", ip); put("server_port", port); put("start_ms", startMs)
            put("confirmed_ms", confirmedMs); put("confidence", confidence); put("status", "active"); put("hostname", hostname)
        }
        val id = writableDatabase.insertWithOnConflict("matches", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        if (id > 0) writableDatabase.execSQL(
            "UPDATE matches SET country=(SELECT country FROM servers WHERE ip=?), city=(SELECT city FROM servers WHERE ip=?), " +
                "loc_source=(SELECT loc_source FROM servers WHERE ip=?) WHERE id=?", arrayOf<Any>(ip, ip, ip, id))
        return if (id > 0) id else matchIdForKey(sessionKey) ?: -1
    }

    fun matchIdForKey(key: String): Long? =
        readableDatabase.rawQuery("SELECT id FROM matches WHERE session_key=?", arrayOf(key)).use { if (it.moveToFirst()) it.getLong(0) else null }

    @Synchronized
    fun updateMatchProgress(id: Long, port: Int, bytesOut: Long, bytesIn: Long, pktsOut: Long, pktsIn: Long, flows: Int, reconnects: Int, maxGapMs: Long) {
        val cv = ContentValues().apply {
            put("server_port", port); put("bytes_out", bytesOut); put("bytes_in", bytesIn); put("pkts_out", pktsOut); put("pkts_in", pktsIn)
            put("flows", flows); put("reconnects", reconnects); put("max_gap_ms", maxGapMs)
        }
        writableDatabase.update("matches", cv, "id=?", arrayOf(id.toString()))
    }

    @Synchronized
    fun incLagSpikes(id: Long) = writableDatabase.execSQL("UPDATE matches SET lag_spikes=lag_spikes+1 WHERE id=?", arrayOf(id))

    @Synchronized
    fun endMatch(id: Long, endMs: Long) {
        writableDatabase.execSQL("UPDATE matches SET status='ended', end_ms=? WHERE id=?", arrayOf<Any>(endMs, id))
    }

    /** Matches left "active" by a crash/kill are closed at their last known activity. */
    @Synchronized
    fun closeStaleMatches() {
        writableDatabase.execSQL("UPDATE matches SET status='ended', end_ms=COALESCE(end_ms, (SELECT MAX(ts) FROM ping_samples p WHERE p.match_id=matches.id), confirmed_ms) WHERE status='active'")
    }

    fun match(id: Long): MatchRow? =
        readableDatabase.rawQuery("SELECT * FROM matches WHERE id=?", arrayOf(id.toString())).use { if (it.moveToFirst()) matchOf(it) else null }

    fun matches(): List<MatchRow> =
        readableDatabase.rawQuery("SELECT * FROM matches ORDER BY start_ms DESC", null).use { c -> generateSequence { if (c.moveToNext()) matchOf(c) else null }.toList() }

    // ------------------------------------------------------------------ pings / disconnects

    /**
     * kind: "icmp" | "udp" (CodRadar's own out-of-match pings) | "probe" (the game's own probe,
     * seen passively). context: out_of_match | in_match_passive | in_match_legacy.
     */
    @Synchronized
    fun insertPing(ip: String, tsMs: Long, rttMs: Double?, kind: String, matchId: Long?, context: String = "out_of_match") {
        val cv = ContentValues().apply {
            put("server_ip", ip); put("ts", tsMs); if (rttMs != null) put("rtt_ms", rttMs) else putNull("rtt_ms")
            put("kind", kind); if (matchId != null) put("match_id", matchId); put("context", context)
        }
        writableDatabase.insert("ping_samples", null, cv)
        if (kind == "icmp" || kind == "udp") {
            val s = ContentValues().apply {
                if (rttMs != null) put("last_ping_ms", rttMs) else putNull("last_ping_ms"); put("last_ping_at", tsMs); put("last_ping_kind", kind)
            }
            writableDatabase.update("servers", s, "ip=?", arrayOf(ip))
        } else if (kind == "probe" && rttMs != null) {
            writableDatabase.execSQL("UPDATE servers SET last_probe_rtt=? WHERE ip=?", arrayOf<Any>(rttMs.toLong(), ip))
        }
    }

    // ------------------------------------------------------------------ probe templates (v3)

    /** Stores the game's probe payload for [ip]. Returns true when it is new or changed. */
    @Synchronized
    fun putProbeTemplate(ip: String, payload: ByteArray, tsMs: Long): Boolean {
        val old = probeTemplate(ip)
        if (old != null && old.contentEquals(payload)) return false
        val cv = ContentValues().apply { put("ip", ip); put("payload", payload); put("learned_ms", tsMs); put("ok", 0); put("fail", 0) }
        writableDatabase.insertWithOnConflict("probe_templates", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    fun probeTemplate(ip: String): ByteArray? =
        readableDatabase.rawQuery("SELECT payload FROM probe_templates WHERE ip=?", arrayOf(ip)).use { if (it.moveToFirst()) it.getBlob(0) else null }

    @Synchronized
    fun probeTemplateResult(ip: String, answered: Boolean, tsMs: Long) {
        val sql = if (answered) "UPDATE probe_templates SET ok=ok+1, fail=0, last_try_ms=? WHERE ip=?"
        else "UPDATE probe_templates SET fail=fail+1, last_try_ms=? WHERE ip=?"
        writableDatabase.execSQL(sql, arrayOf<Any>(tsMs, ip))
    }

    /** Consecutive unanswered replays per server (restores the rate limiter after a restart). */
    fun probeTemplateFailures(): Map<String, Int> =
        readableDatabase.rawQuery("SELECT ip, fail FROM probe_templates WHERE fail>0", null).use { c ->
            generateSequence { if (c.moveToNext()) c.getString(0) to c.getInt(1) else null }.toMap()
        }

    fun pings(matchId: Long? = null): List<PingRow> {
        val c = if (matchId == null) readableDatabase.rawQuery("SELECT * FROM ping_samples ORDER BY ts", null)
        else readableDatabase.rawQuery("SELECT * FROM ping_samples WHERE match_id=? ORDER BY ts", arrayOf(matchId.toString()))
        return c.use { cur -> generateSequence { if (cur.moveToNext()) pingOf(cur) else null }.toList() }
    }

    @Synchronized
    fun insertDisconnect(matchId: Long?, ip: String, tsMs: Long, kind: String, gapMs: Long?, oldPort: Int?, newPort: Int?) {
        val cv = ContentValues().apply {
            if (matchId != null) put("match_id", matchId); put("server_ip", ip); put("ts", tsMs); put("kind", kind)
            if (gapMs != null) put("gap_ms", gapMs); if (oldPort != null) put("old_port", oldPort); if (newPort != null) put("new_port", newPort)
        }
        writableDatabase.insert("disconnects", null, cv)
    }

    fun disconnects(matchId: Long? = null): List<DisconnectRow> {
        val c = if (matchId == null) readableDatabase.rawQuery("SELECT * FROM disconnects ORDER BY ts", null)
        else readableDatabase.rawQuery("SELECT * FROM disconnects WHERE match_id=? ORDER BY ts", arrayOf(matchId.toString()))
        return c.use { cur -> generateSequence { if (cur.moveToNext()) discOf(cur) else null }.toList() }
    }

    // ------------------------------------------------------------------ screen queries

    fun activeMatch(): MatchRow? =
        readableDatabase.rawQuery("SELECT * FROM matches WHERE status='active' ORDER BY start_ms DESC LIMIT 1", null).use { if (it.moveToFirst()) matchOf(it) else null }

    fun latestMatch(): MatchRow? =
        readableDatabase.rawQuery("SELECT * FROM matches ORDER BY start_ms DESC LIMIT 1", null).use { if (it.moveToFirst()) matchOf(it) else null }

    fun matchCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM matches", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** Newest-first out-of-match samples (ICMP or UDP) of one server; lost ones included (rtt null). */
    fun recentPings(ip: String, limit: Int): List<PingRow> =
        readableDatabase.rawQuery("SELECT * FROM ping_samples WHERE server_ip=? AND kind IN ('icmp','udp') AND COALESCE(context,'out_of_match')='out_of_match' ORDER BY ts DESC LIMIT $limit", arrayOf(ip))
            .use { c -> generateSequence { if (c.moveToNext()) pingOf(c) else null }.toList() }

    /** Newest answered passive in-match sample (the game's own probe RTT) of [ip] since [sinceMs]. */
    fun passivePing(ip: String, sinceMs: Long): PingRow? =
        readableDatabase.rawQuery("SELECT * FROM ping_samples WHERE server_ip=? AND context='in_match_passive' AND rtt_ms IS NOT NULL AND ts>=? ORDER BY ts DESC LIMIT 1", arrayOf(ip, sinceMs.toString()))
            .use { if (it.moveToFirst()) pingOf(it) else null }

    /** Answered out-of-match RTTs per server since [sinceMs] (Servers tab medians). */
    fun rttsSince(sinceMs: Long): Map<String, List<Double>> {
        val out = HashMap<String, MutableList<Double>>()
        readableDatabase.rawQuery("SELECT server_ip, rtt_ms FROM ping_samples WHERE kind IN ('icmp','udp') AND rtt_ms IS NOT NULL AND COALESCE(context,'out_of_match')='out_of_match' AND ts>=?", arrayOf(sinceMs.toString())).use { c ->
            while (c.moveToNext()) out.getOrPut(c.getString(0)) { ArrayList() }.add(c.getDouble(1))
        }
        return out
    }

    /** Answered in-match RTTs of the given matches (passive game probes, and v0.1.1 legacy ICMP). */
    fun rttsByMatch(ids: Collection<Long>): Map<Long, List<Double>> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<Long, MutableList<Double>>()
        readableDatabase.rawQuery("SELECT match_id, rtt_ms FROM ping_samples WHERE rtt_ms IS NOT NULL AND match_id IN (${ids.joinToString(",")}) " +
            "AND ((kind='icmp' AND COALESCE(context,'in_match_legacy')='in_match_legacy') OR context='in_match_passive')", null).use { c ->
            while (c.moveToNext()) out.getOrPut(c.getLong(0)) { ArrayList() }.add(c.getDouble(1))
        }
        return out
    }

    /** Answered out-of-match RTTs of [ip] between [fromMs] and [toMs] (pre-match ping of a history row). */
    fun outOfMatchRtts(ip: String, fromMs: Long, toMs: Long): List<Double> =
        readableDatabase.rawQuery("SELECT rtt_ms FROM ping_samples WHERE server_ip=? AND kind IN ('icmp','udp') AND rtt_ms IS NOT NULL AND COALESCE(context,'out_of_match')='out_of_match' AND ts>=? AND ts<=?",
            arrayOf(ip, fromMs.toString(), toMs.toString())).use { c -> generateSequence { if (c.moveToNext()) c.getDouble(0) else null }.toList() }

    /** Out-of-match pings of [ip] with a reply (own ICMP/UDP and the game's own probe), newest first (v0.1.4). */
    fun outOfMatchSamples(ip: String, fromMs: Long, limit: Int = 20): List<com.aksell.codradar.ui.LivePing.Sample> =
        readableDatabase.rawQuery("SELECT ts, rtt_ms FROM ping_samples WHERE server_ip=? AND kind IN ('icmp','udp','probe') AND rtt_ms IS NOT NULL " +
            "AND COALESCE(context,'out_of_match')='out_of_match' AND ts>=? ORDER BY ts DESC LIMIT $limit", arrayOf(ip, fromMs.toString())).use { c ->
            generateSequence { if (c.moveToNext()) com.aksell.codradar.ui.LivePing.Sample(ip, c.getLong(0), c.getDouble(1)) else null }.toList()
        }

    // ------------------------------------------------------------------ v0.1.5 widget health (reads only)

    /** Newest answered own out-of-match ping (ICMP/UDP) of [ip] at or before [beforeMs]: its "last pre-match ping". */
    fun lastOwnPingBefore(ip: String, beforeMs: Long): Double? =
        readableDatabase.rawQuery("SELECT rtt_ms FROM ping_samples WHERE server_ip=? AND kind IN ('icmp','udp') AND rtt_ms IS NOT NULL " +
            "AND COALESCE(context,'out_of_match')='out_of_match' AND ts<=? ORDER BY ts DESC LIMIT 1", arrayOf(ip, beforeMs.toString()))
            .use { if (it.moveToFirst()) it.getDouble(0) else null }

    /** Own out-of-match pings of [ip] between [fromMs] and [toMs], oldest first, lost ones as null (one refresh round). */
    fun ownPingsBetween(ip: String, fromMs: Long, toMs: Long): List<Double?> =
        readableDatabase.rawQuery("SELECT rtt_ms FROM ping_samples WHERE server_ip=? AND kind IN ('icmp','udp') " +
            "AND COALESCE(context,'out_of_match')='out_of_match' AND ts>=? AND ts<=? ORDER BY ts", arrayOf(ip, fromMs.toString(), toMs.toString()))
            .use { c -> generateSequence { if (c.moveToNext()) (if (c.isNull(0)) null else c.getDouble(0)) else null }.toList() }

    /** Answered in-match RTTs of one match in time order (game probes; v0.1.1 legacy in-match ICMP). */
    fun matchRtts(matchId: Long): List<Double> =
        readableDatabase.rawQuery("SELECT rtt_ms FROM ping_samples WHERE rtt_ms IS NOT NULL AND match_id=? " +
            "AND ((kind='icmp' AND COALESCE(context,'in_match_legacy')='in_match_legacy') OR context='in_match_passive') ORDER BY ts", arrayOf(matchId.toString()))
            .use { c -> generateSequence { if (c.moveToNext()) c.getDouble(0) else null }.toList() }

    /** Silence of one match: gap, lag spike and reconnect lengths (ms). */
    fun matchGapsMs(matchId: Long): List<Long> =
        readableDatabase.rawQuery("SELECT gap_ms FROM disconnects WHERE match_id=? AND gap_ms IS NOT NULL AND kind IN ('gap','lag_spike','reconnect')", arrayOf(matchId.toString()))
            .use { c -> generateSequence { if (c.moveToNext()) c.getLong(0) else null }.toList() }

    fun matchesPage(limit: Int): List<MatchRow> =
        readableDatabase.rawQuery("SELECT * FROM matches ORDER BY start_ms DESC LIMIT $limit", null).use { c -> generateSequence { if (c.moveToNext()) matchOf(c) else null }.toList() }

    fun disconnectsFor(ids: Collection<Long>): Map<Long, List<DisconnectRow>> {
        if (ids.isEmpty()) return emptyMap()
        return readableDatabase.rawQuery("SELECT * FROM disconnects WHERE match_id IN (${ids.joinToString(",")}) ORDER BY ts", null)
            .use { c -> generateSequence { if (c.moveToNext()) discOf(c) else null }.toList() }.groupBy { it.matchId!! }
    }

    // ------------------------------------------------------------------ geo cache

    fun cachedGeo(ip: String): Location? =
        readableDatabase.rawQuery("SELECT country, city, asn FROM geo_cache WHERE ip=?", arrayOf(ip)).use {
            if (it.moveToFirst()) Location(it.getString(0) ?: "", it.getString(1) ?: "", Location.Source.ONLINE, it.getString(2)) else null
        }

    @Synchronized
    fun putGeo(ip: String, loc: Location, nowMs: Long) {
        val cv = ContentValues().apply { put("ip", ip); put("country", loc.country); put("city", loc.city); put("asn", loc.asn); put("fetched_ms", nowMs) }
        writableDatabase.insertWithOnConflict("geo_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    // ------------------------------------------------------------------ cursor mapping

    private fun Cursor.str(n: String): String? = getColumnIndex(n).let { if (it < 0 || isNull(it)) null else getString(it) }
    private fun Cursor.lng(n: String): Long? = getColumnIndex(n).let { if (it < 0 || isNull(it)) null else getLong(it) }
    private fun Cursor.dbl(n: String): Double? = getColumnIndex(n).let { if (it < 0 || isNull(it)) null else getDouble(it) }

    private fun serverOf(c: Cursor) = ServerRow(
        ip = c.str("ip")!!, role = c.str("role") ?: ServerRow.ROLE_KNOWN, country = c.str("country"), city = c.str("city"),
        locSource = c.str("loc_source"), asn = c.str("asn"), hostname = c.str("hostname"),
        firstSeenMs = c.lng("first_seen") ?: 0, lastSeenMs = c.lng("last_seen") ?: 0,
        firstMatchMs = c.lng("first_match"), lastMatchMs = c.lng("last_match"), matchCount = (c.lng("match_count") ?: 0).toInt(),
        lastPort = c.lng("last_port")?.toInt(), lastPingMs = c.dbl("last_ping_ms"), lastPingAtMs = c.lng("last_ping_at"),
        lastProbeRttMs = c.lng("last_probe_rtt"), lastPingKind = c.str("last_ping_kind"))

    private fun matchOf(c: Cursor) = MatchRow(
        id = c.lng("id")!!, serverIp = c.str("server_ip")!!, serverPort = (c.lng("server_port") ?: 0).toInt(),
        startMs = c.lng("start_ms") ?: 0, endMs = c.lng("end_ms"), confirmedMs = c.lng("confirmed_ms"),
        bytesOut = c.lng("bytes_out") ?: 0, bytesIn = c.lng("bytes_in") ?: 0, pktsOut = c.lng("pkts_out") ?: 0, pktsIn = c.lng("pkts_in") ?: 0,
        flows = (c.lng("flows") ?: 1).toInt(), reconnects = (c.lng("reconnects") ?: 0).toInt(), lagSpikes = (c.lng("lag_spikes") ?: 0).toInt(),
        maxGapMs = c.lng("max_gap_ms") ?: 0, confidence = c.str("confidence") ?: "", status = c.str("status") ?: "",
        hostname = c.str("hostname"), sessionKey = c.str("session_key") ?: "",
        country = c.str("country"), city = c.str("city"), locSource = c.str("loc_source"))

    private fun pingOf(c: Cursor) = PingRow(c.lng("id")!!, c.str("server_ip")!!, c.lng("ts") ?: 0, c.dbl("rtt_ms"), c.str("kind") ?: "", c.lng("match_id"),
        c.str("context") ?: if (c.lng("match_id") != null) "in_match_legacy" else "out_of_match")

    private fun discOf(c: Cursor) = DisconnectRow(c.lng("id")!!, c.lng("match_id"), c.str("server_ip")!!, c.lng("ts") ?: 0,
        c.str("kind") ?: "", c.lng("gap_ms"), c.lng("old_port")?.toInt(), c.lng("new_port")?.toInt())
}
