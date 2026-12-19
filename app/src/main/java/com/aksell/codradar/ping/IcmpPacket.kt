package com.aksell.codradar.ping

/** ICMP echo request building / echo reply parsing (pure, for unprivileged SOCK_DGRAM ICMP sockets). */
object IcmpPacket {
    const val ECHO_REQUEST = 8
    const val ECHO_REPLY = 0
    const val ECHO_REQUEST_V6 = 128
    const val ECHO_REPLY_V6 = 129
    const val HEADER = 8

    fun checksum(b: ByteArray, len: Int = b.size): Int {
        var sum = 0L
        var i = 0
        while (i + 1 < len) {
            sum += ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < len) sum += (b[i].toInt() and 0xFF) shl 8
        while (sum shr 16 != 0L) sum = (sum and 0xFFFF) + (sum shr 16)
        return (sum.inv() and 0xFFFF).toInt()
    }

    /** Echo request with id 0 (the kernel sets the id on ping sockets) and a 16-byte payload. */
    fun echoRequest(seq: Int, payloadLen: Int = 16, v6: Boolean = false): ByteArray {
        val b = ByteArray(HEADER + payloadLen)
        b[0] = (if (v6) ECHO_REQUEST_V6 else ECHO_REQUEST).toByte()
        b[6] = (seq shr 8).toByte()
        b[7] = seq.toByte()
        for (i in 0 until payloadLen) b[HEADER + i] = ('A'.code + (i % 26)).toByte()
        val c = checksum(b)
        b[2] = (c shr 8).toByte()
        b[3] = c.toByte()
        return b
    }

    /** True if [len] bytes of [b] are an echo reply with sequence [seq] (ping sockets deliver no IP header). */
    fun isReplyTo(b: ByteArray, len: Int, seq: Int, v6: Boolean = false): Boolean {
        if (len < HEADER) return false
        if ((b[0].toInt() and 0xFF) != (if (v6) ECHO_REPLY_V6 else ECHO_REPLY)) return false
        val s = ((b[6].toInt() and 0xFF) shl 8) or (b[7].toInt() and 0xFF)
        return s == (seq and 0xFFFF)
    }
}
