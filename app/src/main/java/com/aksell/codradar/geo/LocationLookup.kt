package com.aksell.codradar.geo

import com.aksell.codradar.engine.Ipv4

/** Where a server is and how sure we are. */
data class Location(
    val country: String,
    val city: String,
    val source: Source,
    val asn: String? = null
) {
    enum class Source(val code: String) {
        EXACT("exact"),        // IP is in the bundled codm_servers.json
        RANGE("range"),        // bundled per-/24 range table of the CoD hosting ASNs (v0.1.2, offline)
        SUBNET("subnet24"),    // another known IP of the same /24 (inferred)
        INFERRED("inferred"),  // known IPs of the same ASN in the narrowest /23../16 block around it agree on one city
        ONLINE("online"),      // online lookup over HTTPS (ipwho.is / ipinfo.io), cached
        UNKNOWN("unknown");

        companion object { fun of(code: String?) = values().firstOrNull { it.code == code } ?: UNKNOWN }
    }

    val label get() = if (city.isNotEmpty()) "$city, $country" else country

    /** A guess from neighbouring IPs, not a lookup of this exact IP (shown with a subtle "~"). */
    val isApprox get() = source == Source.SUBNET || source == Source.INFERRED

    companion object {
        fun isApproxCode(code: String?) = code == Source.SUBNET.code || code == Source.INFERRED.code
        /** True for sources that describe this exact IP. */
        fun isExactCode(code: String?) = code == Source.EXACT.code || code == Source.ONLINE.code
        /** Good enough to replace a neighbour guess: exact, online, or the bundled range table. */
        fun beatsGuess(code: String?) = isExactCode(code) || code == Source.RANGE.code
    }
}

/**
 * Offline-first location lookup:
 *  1. exact IP in the bundled list -> EXACT,
 *  2. a cached online answer for this IP -> ONLINE (see [cached]),
 *  2b. the bundled range table (v0.1.2) -> RANGE,
 *  3. inference from neighbours (bundled IPs plus IPs placed online, see [learn]):
 *     - another known IP in the same /24 (any ASN) -> SUBNET ("subnet24"),
 *     - else the narrowest /23, /22 ... /16 block that holds known IPs of the SAME ASN -> INFERRED.
 *     The first block that holds any candidate decides: if its IPs disagree on the city the
 *     IP stays unknown (a wider block would only be more mixed).
 * Online lookups themselves are done by [OnlineGeo] when [needsOnline] is true.
 */
class LocationLookup(
    private val known: Map<String, Pair<String, String>>,   // ip -> (country, city)
    private val cached: (String) -> Location? = { null },
    private val asnOf: (String) -> String? = { null },
    private val ranges: GeoRanges = GeoRanges.EMPTY
) {
    private class Entry(val ip: String, val v: Long, val loc: Pair<String, String>, val asn: String?)

    private val pool = LinkedHashMap<String, Entry>()

    init {
        for ((ip, loc) in known) Ipv4.toLong(ip)?.let { pool[ip] = Entry(ip, it, loc, asnOf(ip)) }
    }

    val knownCount get() = known.size

    /** Adds an IP whose location is known exactly (an online answer) to the neighbour pool. */
    @Synchronized
    fun learn(ip: String, loc: Location) {
        if (loc.source != Location.Source.ONLINE && loc.source != Location.Source.EXACT) return
        if (loc.country.isEmpty() && loc.city.isEmpty()) return
        if (ip in known) return
        val v = Ipv4.toLong(ip) ?: return
        pool[ip] = Entry(ip, v, loc.country to loc.city, loc.asn ?: asnOf(ip))
    }

    fun lookup(ip: String): Location? {
        known[ip]?.let { return Location(it.first, it.second, Location.Source.EXACT) }
        cached(ip)?.let { if (it.country.isNotEmpty() || it.city.isNotEmpty()) return it }
        ranges.lookup(ip)?.let { return it }
        return infer(ip)
    }

    /** Neighbour inference only (exact and cached answers are not consulted). */
    fun infer(ip: String): Location? {
        val v = Ipv4.toLong(ip) ?: return null
        if (Ipv4.isPrivate(ip)) return null
        val entries = synchronized(this) { pool.values.filter { it.ip != ip } }
        val asn = asnOf(ip)

        val s24 = entries.filter { sameBlock(it.v, v, 24) }
        if (s24.isNotEmpty()) return agree(s24)?.let { Location(it.first, it.second, Location.Source.SUBNET, asn) }

        if (asn == null) return null
        for (bits in 23 downTo 16) {
            val c = entries.filter { it.asn == asn && sameBlock(it.v, v, bits) }
            if (c.isNotEmpty()) return agree(c)?.let { Location(it.first, it.second, Location.Source.INFERRED, asn) }
        }
        return null
    }

    /**
     * True when an online lookup is worth trying: nothing places the IP, or only a wide-block
     * inference does (an online answer then replaces the guess). /24 neighbours are trusted.
     */
    fun needsOnline(ip: String): Boolean {
        if (!com.aksell.codradar.engine.IpAddr.isValid(ip) || com.aksell.codradar.engine.IpAddr.isPrivate(ip)) return false
        val l = lookup(ip) ?: return true
        return l.source == Location.Source.INFERRED
    }

    private fun agree(c: List<Entry>): Pair<String, String>? {
        val first = c.first().loc
        return if (c.all { it.loc == first }) first else null
    }

    companion object {
        fun sameBlock(a: Long, b: Long, bits: Int): Boolean {
            val mask = (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL
            return (a and mask) == (b and mask)
        }

        /** Parses codm_servers.json: {"Country|City": ["ip", ...], ...} */
        fun parseKnown(json: String): Map<String, Pair<String, String>> {
            val root = MiniJson.parse(json) as? Map<*, *> ?: return emptyMap()
            val out = LinkedHashMap<String, Pair<String, String>>()
            for ((k, v) in root) {
                val key = k as? String ?: continue
                val country = key.substringBefore('|').trim()
                val city = if ('|' in key) key.substringAfter('|').trim() else ""
                (v as? List<*>)?.forEach { ip -> (ip as? String)?.trim()?.takeIf { Ipv4.isValid(it) }?.let { out[it] = country to city } }
            }
            return out
        }
    }
}
