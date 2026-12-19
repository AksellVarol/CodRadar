package com.aksell.codradar.engine

/** One flow as reported by the native packet loop (see cr_flows.h for the dump format). */
data class FlowSnapshot(
    val id: Long,
    val proto: Int,              // 6 TCP, 17 UDP, 1 ICMP
    val srcIp: String,
    val srcPort: Int,
    val dstIp: String,
    val dstPort: Int,
    val bytesOut: Long,
    val bytesIn: Long,
    val pktsOut: Long,
    val pktsIn: Long,
    val firstMs: Long,
    val lastMs: Long,
    val firstOutMs: Long,
    val firstInMs: Long,
    val lastInMs: Long,
    val maxGapMs: Long,
    val closedMs: Long,          // 0 while open
    val host: String?            // DNS name of dstIp, null if unknown
) {
    val isUdp get() = proto == PROTO_UDP
    val isTcp get() = proto == PROTO_TCP
    val isClosed get() = closedMs > 0
    val totalBytes get() = bytesOut + bytesIn

    companion object {
        const val PROTO_ICMP = 1
        const val PROTO_TCP = 6
        const val PROTO_UDP = 17
    }
}

/** Inbound silence on a UDP flow while the app kept sending (native "G" line). */
data class GapEvent(val flowId: Long, val tsMs: Long, val gapMs: Long)

/** New DNS answer seen in the tunnel (native "D" line). */
data class DnsName(val ip: String, val name: String)

/**
 * First outbound UDP payload of a region-probe flow (native "P" line, v0.1.2): the game's own QoS
 * probe packet, replayed by the pinger to measure UDP RTT the way the game does.
 */
data class ProbePayload(val dstIp: String, val dstPort: Int, val payload: ByteArray, val tsMs: Long) {
    override fun equals(other: Any?) = other is ProbePayload && other.dstIp == dstIp && other.dstPort == dstPort &&
        other.tsMs == tsMs && other.payload.contentEquals(payload)
    override fun hashCode() = dstIp.hashCode() * 31 + payload.contentHashCode()
}

data class NativeStats(val totalPkts: Long, val openFlows: Int, val droppedFlows: Long, val gapsDropped: Long)

data class FlowDumpResult(
    val flows: List<FlowSnapshot>,
    val gaps: List<GapEvent>,
    val dns: List<DnsName>,
    val stats: NativeStats?,
    val probes: List<ProbePayload> = emptyList()
)

enum class FlowClass { UNKNOWN, DNS, LOBBY, VOICE, REGION_PROBE, MATCH_CANDIDATE, MATCH_CONFIRMED, FAILED_MATCH }

enum class Confidence { LOW, MEDIUM, HIGH }

/** Events produced by [Classifier.update]; the engine turns them into database writes. */
sealed class ClassifierEvent {
    abstract val tsMs: Long

    /** Sustained two-way UDP reached the candidate threshold: start fast pinging this server. */
    data class MatchCandidate(override val tsMs: Long, val key: String, val serverIp: String, val port: Int,
                              val flowId: Long, val confidence: Confidence) : ClassifierEvent()

    /** Candidate became a confirmed match (first time for this match session). */
    data class MatchConfirmed(override val tsMs: Long, val key: String, val serverIp: String, val port: Int,
                              val startMs: Long, val confidence: Confidence, val host: String?) : ClassifierEvent()

    /** Running totals of a match session (all its flows), emitted once per update while active. */
    data class MatchProgress(override val tsMs: Long, val key: String, val serverIp: String, val port: Int,
                             val bytesOut: Long, val bytesIn: Long, val pktsOut: Long, val pktsIn: Long,
                             val flows: Int, val reconnects: Int, val maxGapMs: Long) : ClassifierEvent()

    /** A new flow to the same server (same IP or same /24) after the previous one stopped. */
    data class Reconnect(override val tsMs: Long, val key: String, val serverIp: String, val oldPort: Int,
                         val newPort: Int, val newServerIp: String, val silenceMs: Long) : ClassifierEvent()

    /** Inbound silence on the active match flow. kind = "lag_spike" (<3 s) or "gap" (>=3 s). */
    data class Gap(override val tsMs: Long, val key: String, val serverIp: String, val gapMs: Long,
                   val kind: String) : ClassifierEvent()

    /** No flow to the match server for the reconnect window: the match is over. */
    data class MatchEnded(override val tsMs: Long, val key: String, val serverIp: String, val endMs: Long) : ClassifierEvent()

    /** Region probe (UDP 7500) answered or not. rttMs null when no reply yet/at all. */
    data class ProbeSeen(override val tsMs: Long, val serverIp: String, val port: Int, val rttMs: Long?) : ClassifierEvent()

    /** Game-port UDP with many packets sent and nothing back. */
    data class FailedAttempt(override val tsMs: Long, val serverIp: String, val port: Int, val pktsOut: Long) : ClassifierEvent()

    data class LobbySeen(override val tsMs: Long, val serverIp: String, val port: Int, val host: String?) : ClassifierEvent()
}
