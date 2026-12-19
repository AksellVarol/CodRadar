package com.aksell.codradar.db

/** Plain rows of the CodRadar database (no Android types, so CSV/widget logic is JVM-testable). */

data class ServerRow(
    val ip: String,
    val role: String,              // "match" | "probe" | "known"
    val country: String?,
    val city: String?,
    val locSource: String?,        // exact | subnet24 | inferred | online | unknown
    val asn: String?,
    val hostname: String?,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val firstMatchMs: Long?,
    val lastMatchMs: Long?,
    val matchCount: Int,
    val lastPort: Int?,
    val lastPingMs: Double?,       // null = no reply / never pinged
    val lastPingAtMs: Long?,
    val lastProbeRttMs: Long?,
    val lastPingKind: String? = null   // v3: "icmp" | "udp"
) {
    companion object {
        const val ROLE_MATCH = "match"
        const val ROLE_PROBE = "probe"
        const val ROLE_KNOWN = "known"
    }
}

data class MatchRow(
    val id: Long,
    val serverIp: String,
    val serverPort: Int,
    val startMs: Long,
    val endMs: Long?,
    val confirmedMs: Long?,
    val bytesOut: Long,
    val bytesIn: Long,
    val pktsOut: Long,
    val pktsIn: Long,
    val flows: Int,
    val reconnects: Int,
    val lagSpikes: Int,
    val maxGapMs: Long,
    val confidence: String,
    val status: String,            // "active" | "ended"
    val hostname: String?,
    val sessionKey: String,
    // v0.1.1 (DB v2): location of the server, copied onto the match and backfilled
    val country: String? = null,
    val city: String? = null,
    val locSource: String? = null
)

data class PingRow(
    val id: Long,
    val serverIp: String,
    val tsMs: Long,
    val rttMs: Double?,            // null = lost
    val kind: String,              // "icmp" | "udp" (own, out of match) | "probe" (the game's own probe, passive)
    val matchId: Long?,
    val context: String = "out_of_match"   // out_of_match | in_match_passive | in_match_legacy
)

data class DisconnectRow(
    val id: Long,
    val matchId: Long?,
    val serverIp: String,
    val tsMs: Long,
    val kind: String,              // "reconnect" | "gap" | "lag_spike" | "failed_attempt" | "flow_switch" (v0.1.1 rows, migrated)
    val gapMs: Long?,
    val oldPort: Int?,
    val newPort: Int?
)
