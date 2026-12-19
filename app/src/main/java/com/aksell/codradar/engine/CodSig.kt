package com.aksell.codradar.engine

/**
 * Call of Duty: Mobile payload signatures (v0.1.3), the same two checks as native cr_sig.c.
 *
 * Conditions taken from nDPI's CoD Mobile dissector, src/lib/protocols/cod_mobile.c
 * (Copyright (C) 2024 ntop.org and V.G, LGPL-3.0-or-later, https://github.com/ntop/nDPI);
 * re-implemented here, no nDPI code is linked:
 *  - QoS probe: UDP payload of exactly 12 bytes, port 7500 on either side, "ping" at offset 8
 *    (the game's request and the server's reply).
 *  - Match traffic: UDP payload longer than 350 bytes, first byte 0xCE, containing
 *    "LOC_PREFAB_LOADOUTNAME_1". A first byte of 0xCE alone is NOT a match in nDPI.
 *  - nDPI only looks at the first 4 packets of a flow ([MAX_PKTS]); the native loop does the same.
 */
object CodSig {
    const val PROBE_PORT = 7500
    const val PROBE_LEN = 12
    const val MATCH_MIN_LEN = 351
    const val MATCH_FIRST = 0xCE
    const val MATCH_TEXT = "LOC_PREFAB_LOADOUTNAME_1"
    const val MAX_PKTS = 4

    /** Bits of the native F line's sig column (cr_sig.h). */
    const val PROBE_OUT = 0x01
    const val PROBE_IN = 0x02
    const val MATCH = 0x04

    private val PING = byteArrayOf('p'.code.toByte(), 'i'.code.toByte(), 'n'.code.toByte(), 'g'.code.toByte())
    private val TEXT = MATCH_TEXT.toByteArray(Charsets.US_ASCII)

    fun isProbe(p: ByteArray?, len: Int = p?.size ?: 0, sport: Int = 0, dport: Int = PROBE_PORT): Boolean {
        if (p == null || len != PROBE_LEN || len > p.size) return false
        if (sport != PROBE_PORT && dport != PROBE_PORT) return false
        for (i in 0 until 4) if (p[8 + i] != PING[i]) return false
        return true
    }

    /** A packet CodRadar may replay to a server's UDP 7500 (the game's own probe). */
    fun isReplayableProbe(p: ByteArray?) = isProbe(p, dport = PROBE_PORT)

    /** A reply from a server's UDP 7500 that is a CoD probe reply. */
    fun isProbeReply(p: ByteArray, len: Int) = isProbe(p, len, sport = PROBE_PORT, dport = 0)

    fun isMatch(p: ByteArray?, len: Int = p?.size ?: 0): Boolean {
        if (p == null || len < MATCH_MIN_LEN || len > p.size || (p[0].toInt() and 0xFF) != MATCH_FIRST) return false
        outer@ for (i in 0..len - TEXT.size) {
            for (k in TEXT.indices) if (p[i + k] != TEXT[k]) continue@outer
            return true
        }
        return false
    }
}
