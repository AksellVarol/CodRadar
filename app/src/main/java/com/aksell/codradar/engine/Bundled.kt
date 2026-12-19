package com.aksell.codradar.engine

import android.content.Context
import com.aksell.codradar.db.CodDb
import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.geo.LocationLookup
import com.aksell.codradar.geo.MiniJson

/** Bundled offline data (assets/) and the one-time seeding of the database from it. */
object Bundled {
    @Volatile private var known: Map<String, Pair<String, String>>? = null
    @Volatile private var asn: AsnTable? = null
    @Volatile private var ranges: com.aksell.codradar.geo.GeoRanges? = null

    fun geoRanges(ctx: Context): com.aksell.codradar.geo.GeoRanges = ranges ?: synchronized(this) {
        ranges ?: com.aksell.codradar.geo.GeoRanges.parse(read(ctx, "geo_ranges.txt")).also { ranges = it }
    }

    fun knownServers(ctx: Context): Map<String, Pair<String, String>> = known ?: synchronized(this) {
        known ?: LocationLookup.parseKnown(read(ctx, "codm_servers.json")).also { known = it }
    }

    fun asnTable(ctx: Context): AsnTable = asn ?: synchronized(this) {
        asn ?: AsnTable.parse(read(ctx, "asn_prefixes.txt")).also { asn = it }
    }

    fun lookup(ctx: Context): LocationLookup = GeoResolver.lookup(ctx)

    /** Ali's own past match servers: [{"ip":..,"port":..}] */
    fun knownMatchServers(ctx: Context): List<Pair<String, Int?>> {
        val arr = MiniJson.parse(read(ctx, "known_match_servers.json")) as? List<*> ?: return emptyList()
        return arr.mapNotNull { o ->
            val m = o as? Map<*, *> ?: return@mapNotNull null
            val ip = m["ip"] as? String ?: return@mapNotNull null
            ip to (m["port"] as? Double)?.toInt()
        }
    }

    /** Idempotent: inserts bundled servers that are not in the DB yet; never overwrites. */
    fun seed(ctx: Context, nowMs: Long = System.currentTimeMillis()) {
        val db = CodDb.get(ctx)
        val lookup = lookup(ctx)
        val asns = asnTable(ctx)
        db.tx { seedAll(ctx, db, lookup, asns, nowMs) }
    }

    private fun seedAll(ctx: Context, db: CodDb, lookup: LocationLookup, asns: AsnTable, nowMs: Long) {
        for (ip in knownServers(ctx).keys) {
            db.seedServer(ip, ServerRow.ROLE_KNOWN, lookup.lookup(ip)?.copy(asn = asns.lookup(ip)?.asn), nowMs)
        }
        for ((ip, port) in knownMatchServers(ctx)) {
            db.seedServer(ip, ServerRow.ROLE_MATCH, lookup.lookup(ip)?.copy(asn = asns.lookup(ip)?.asn), nowMs, port)
        }
    }

    private fun read(ctx: Context, name: String) = ctx.assets.open(name).bufferedReader().use { it.readText() }
}
