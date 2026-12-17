package com.aksell.codradar.engine

/**
 * Offline prefix -> ASN table (assets/asn_prefixes.txt, lines "cidr<TAB>ASxxxx<TAB>name").
 * Built from ip-api lookups of the known CoD server IPs (2026-12-17): it covers the /16s
 * those servers live in, so it is a heuristic hint, not BGP truth. Online lookups add exact ASNs.
 */
class AsnTable(private val entries: List<Entry>) {
    data class Entry(val cidr: String, val asn: String, val name: String)

    fun lookup(ip: String): Entry? = entries.firstOrNull { Ipv4.inCidr(ip, it.cidr) }

    companion object {
        const val TENCENT = "AS132203"
        const val ZENLAYER = "AS21859"
        val GAME_ASNS = setOf(TENCENT, ZENLAYER)

        fun parse(text: String): AsnTable = AsnTable(text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                val p = line.split('\t', ' ').filter { it.isNotEmpty() }
                if (p.size >= 2) Entry(p[0], p[1], p.drop(2).joinToString(" ")) else null
            }.toList())

        /** "AS132203 Tencent Building..." -> "AS132203" */
        fun asnOf(asField: String?): String? =
            asField?.trim()?.split(' ')?.firstOrNull()?.takeIf { it.startsWith("AS") }
    }
}
