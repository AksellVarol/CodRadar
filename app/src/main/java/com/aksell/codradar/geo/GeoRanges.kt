package com.aksell.codradar.geo

import com.aksell.codradar.engine.Ipv4

/**
 * Bundled IPv4 range -> location table (assets/geo_ranges.txt, v0.1.2): the announced prefixes of
 * the CoD hosting ASNs around every place a CoD server was seen, placed per /24 at build time and
 * merged. Lines "cidr<TAB>country<TAB>city<TAB>asn". Binary search, no network.
 */
class GeoRanges(entries: List<Range>) {
    data class Range(val start: Long, val end: Long, val country: String, val city: String, val asn: String?)

    private val sorted = entries.sortedBy { it.start }
    val size get() = sorted.size

    fun lookup(ip: String): Location? = narrowest(ip)?.let { Location(it.country, it.city, Location.Source.RANGE, it.asn) }

    /** The bundled range [ip] falls in (the narrowest one), as start..end, or null (v0.1.4). */
    fun rangeOf(ip: String): LongRange? = narrowest(ip)?.let { it.start..it.end }

    private fun narrowest(ip: String): Range? {
        val v = Ipv4.toLong(ip) ?: return null
        var lo = 0; var hi = sorted.size - 1; var best = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid].start <= v) { best = mid; lo = mid + 1 } else hi = mid - 1
        }
        // ranges may nest (a /24 inside a /20 of another city): the narrowest one that contains v wins
        var hit: Range? = null
        var i = best
        while (i >= 0 && i >= best - 64) {
            val r = sorted[i]
            if (v in r.start..r.end && (hit == null || r.end - r.start < hit.end - hit.start)) hit = r
            i--
        }
        return hit
    }

    companion object {
        val EMPTY = GeoRanges(emptyList())

        fun parse(text: String): GeoRanges = GeoRanges(text.lineSequence().mapNotNull { line ->
            if (line.isBlank() || line.startsWith("#")) return@mapNotNull null
            val p = line.split('\t')
            if (p.size < 3) return@mapNotNull null
            val cidr = p[0].trim(); val slash = cidr.indexOf('/')
            val base = Ipv4.toLong(if (slash < 0) cidr else cidr.substring(0, slash)) ?: return@mapNotNull null
            val bits = if (slash < 0) 32 else cidr.substring(slash + 1).toIntOrNull() ?: return@mapNotNull null
            if (bits !in 1..32) return@mapNotNull null
            val size = 1L shl (32 - bits)
            val start = base and (0xFFFFFFFFL xor (size - 1))
            Range(start, start + size - 1, p[1].trim(), p[2].trim(), p.getOrNull(3)?.trim()?.takeIf { it.startsWith("AS") })
        }.toList())
    }
}
