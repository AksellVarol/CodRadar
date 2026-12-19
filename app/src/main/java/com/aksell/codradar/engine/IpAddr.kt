package com.aksell.codradar.engine

/**
 * IPv4 + IPv6 address helpers (pure Kotlin, never resolves names). v0.1.2: the tunnel also
 * carries IPv6, so the classifier, pinger and geo lookups accept both families.
 */
object IpAddr {
    fun isV4(ip: String) = Ipv4.isValid(ip)

    fun isV6(ip: String) = parseV6(ip) != null

    fun isValid(ip: String) = isV4(ip) || isV6(ip)

    /** 16 bytes of a textual IPv6 address ("2001:db8::1", "::ffff:1.2.3.4"), or null. */
    fun parseV6(text: String): ByteArray? {
        var s = text.trim()
        if (s.isEmpty() || ':' !in s) return null
        val pct = s.indexOf('%'); if (pct >= 0) s = s.substring(0, pct)   // zone id
        if (s.startsWith("[") && s.endsWith("]")) s = s.substring(1, s.length - 1)
        val dbl = s.indexOf("::")
        if (dbl >= 0 && s.indexOf("::", dbl + 1) >= 0) return null
        fun groups(part: String): List<String>? = if (part.isEmpty()) emptyList() else part.split(':').takeIf { l -> l.none { it.isEmpty() } }
        val head = groups(if (dbl >= 0) s.substring(0, dbl) else s) ?: return null
        val tail = if (dbl >= 0) groups(s.substring(dbl + 2)) ?: return null else emptyList()
        fun words(l: List<String>, v4Last: Boolean): List<Int>? {
            val out = ArrayList<Int>()
            l.forEachIndexed { i, g ->
                if (v4Last && i == l.size - 1 && '.' in g) {
                    val v4 = Ipv4.toLong(g) ?: return null
                    out += ((v4 shr 16) and 0xFFFF).toInt(); out += (v4 and 0xFFFF).toInt()
                } else {
                    if (g.length > 4 || !g.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) return null
                    out += g.toInt(16)
                }
            }
            return out
        }
        val headWords = words(head, dbl < 0) ?: return null
        val tailWords = words(tail, true) ?: return null
        val total = headWords.size + tailWords.size
        if (dbl < 0 && total != 8) return null
        if (dbl >= 0 && total > 7) return null
        val all = headWords + List(8 - total) { 0 } + tailWords
        val out = ByteArray(16)
        all.forEachIndexed { i, w -> out[2 * i] = (w shr 8).toByte(); out[2 * i + 1] = w.toByte() }
        return out
    }

    /** The IPv4 address embedded in an IPv4-mapped IPv6 address (::ffff:a.b.c.d), else null. */
    fun mappedV4(ip: String): String? {
        val b = parseV6(ip) ?: return null
        for (i in 0 until 10) if (b[i].toInt() != 0) return null
        if (b[10].toInt() and 0xFF != 0xFF || b[11].toInt() and 0xFF != 0xFF) return null
        return "${b[12].toInt() and 0xFF}.${b[13].toInt() and 0xFF}.${b[14].toInt() and 0xFF}.${b[15].toInt() and 0xFF}"
    }

    /** Private, loopback, link-local, unique-local, multicast or unspecified: never a game server. */
    fun isPrivate(ip: String): Boolean {
        if (isV4(ip)) return Ipv4.isPrivate(ip)
        val b = parseV6(ip) ?: return false
        mappedV4(ip)?.let { return Ipv4.isPrivate(it) }
        val b0 = b[0].toInt() and 0xFF
        val b1 = b[1].toInt() and 0xFF
        if (b.all { it.toInt() == 0 }) return true                                   // ::
        if ((0 until 15).all { b[it].toInt() == 0 } && b[15].toInt() == 1) return true // ::1
        if (b0 and 0xFE == 0xFC) return true                                         // fc00::/7
        if (b0 == 0xFE && b1 and 0xC0 == 0x80) return true                           // fe80::/10
        if (b0 == 0xFF) return true                                                  // multicast
        return false
    }

    /** Same server block: the same /24 for IPv4, the same /64 for IPv6. */
    fun sameNet(a: String, b: String): Boolean {
        if (isV4(a) || isV4(b)) return Ipv4.sameSlash24(a, b)
        val x = parseV6(a) ?: return false
        val y = parseV6(b) ?: return false
        for (i in 0 until 8) if (x[i] != y[i]) return false
        return true
    }
}
