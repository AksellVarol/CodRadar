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
    val lastProbeRttMs: Long?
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
    val kind: String,              // "icmp" | "probe"
    val matchId: Long?
)

data class DisconnectRow(
    val id: Long,
    val matchId: Long?,
    val serverIp: String,
    val tsMs: Long,
    val kind: String,              // "reconnect" | "gap" | "lag_spike" | "failed_attempt"
    val gapMs: Long?,
    val oldPort: Int?,
    val newPort: Int?
)
