package com.aksell.codradar.engine

/** Small IPv4 helpers (pure Kotlin, no android.net). */
object Ipv4 {
    /** Returns the address as an unsigned 32-bit value in a Long, or null if not dotted IPv4. */
    fun toLong(ip: String): Long? {
        val p = ip.trim().split('.')
        if (p.size != 4) return null
        var v = 0L
        for (s in p) {
            if (s.isEmpty() || s.length > 3 || !s.all { it in '0'..'9' }) return null
            val n = s.toInt()
            if (n > 255) return null
            v = (v shl 8) or n.toLong()
        }
        return v
    }

    fun isValid(ip: String) = toLong(ip) != null

    /** "a.b.c" prefix of an address (its /24), or null. */
    fun slash24(ip: String): String? = if (isValid(ip)) ip.trim().substringBeforeLast('.') else null

    fun sameSlash24(a: String, b: String): Boolean {
        val x = slash24(a) ?: return false
        return x == slash24(b)
    }

    /** True if ip is inside cidr ("43.131.0.0/16"). */
    fun inCidr(ip: String, cidr: String): Boolean {
        val slash = cidr.indexOf('/')
        val base = toLong(if (slash < 0) cidr else cidr.substring(0, slash)) ?: return false
        val bits = if (slash < 0) 32 else cidr.substring(slash + 1).toIntOrNull() ?: return false
        if (bits !in 0..32) return false
        val v = toLong(ip) ?: return false
        if (bits == 0) return true
        val mask = (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL
        return (v and mask) == (base and mask)
    }

    fun isPrivate(ip: String): Boolean =
        inCidr(ip, "10.0.0.0/8") || inCidr(ip, "172.16.0.0/12") || inCidr(ip, "192.168.0.0/16") ||
            inCidr(ip, "127.0.0.0/8") || inCidr(ip, "100.64.0.0/10")
}
