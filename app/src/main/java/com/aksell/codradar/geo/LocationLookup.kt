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
        SUBNET("subnet24"),    // another IP of the same /24 is in the bundled list (inferred)
        ONLINE("online"),      // ip-api.com lookup, cached
        UNKNOWN("unknown");

        companion object { fun of(code: String?) = values().firstOrNull { it.code == code } ?: UNKNOWN }
    }

    val label get() = if (city.isNotEmpty()) "$city, $country" else country
}

/**
 * Offline-first location lookup:
 *  1. exact IP in the bundled list,
 *  2. same /24 as a bundled IP (marked inferred),
 *  3. a cached online answer (the cache is the app database; see [cached]).
 * Online lookups themselves are done by [OnlineGeo] when [needsOnline] is true.
 */
class LocationLookup(
    private val known: Map<String, Pair<String, String>>,   // ip -> (country, city)
    private val cached: (String) -> Location? = { null }
) {
    private val bySlash24: Map<String, Pair<String, String>> = HashMap<String, Pair<String, String>>().also { m ->
        // first entry wins; if one /24 has two different cities the prefix is ambiguous -> dropped
        val ambiguous = HashSet<String>()
        for ((ip, loc) in known) {
            val p = Ipv4.slash24(ip) ?: continue
            val prev = m[p]
            if (prev == null) m[p] = loc else if (prev != loc) ambiguous += p
        }
        ambiguous.forEach { m.remove(it) }
    }

    val knownCount get() = known.size

    fun lookup(ip: String): Location? {
        known[ip]?.let { return Location(it.first, it.second, Location.Source.EXACT) }
        Ipv4.slash24(ip)?.let { p -> bySlash24[p]?.let { return Location(it.first, it.second, Location.Source.SUBNET) } }
        return cached(ip)
    }

    fun needsOnline(ip: String) = Ipv4.isValid(ip) && !Ipv4.isPrivate(ip) && lookup(ip) == null

    companion object {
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
