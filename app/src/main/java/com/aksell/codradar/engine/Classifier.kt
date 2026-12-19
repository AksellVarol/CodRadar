package com.aksell.codradar.engine

/**
 * Turns the 1 Hz flow snapshots of CoD's traffic into match / probe / voice / lobby
 * knowledge and match-session events. Pure Kotlin (no Android), driven by explicit
 * timestamps so it is fully unit-testable.
 *
 * Rules (agreed 2026-12-17, from Ali's PCAPdroid captures):
 *  - DNS: UDP/TCP port 53.  Lobby: TCP 65010 or a "lobby" host name.
 *  - Voice: UDP to 49.51.0.0/16 ports 20000-20002 (never a match server).
 *  - Region probe: UDP 7500 (RTT = first reply - first request).
 *  - Match candidate: sustained two-way UDP >= 15 pkt/s each way for 10 s and >= 100 KB.
 *  - Match confirmed: sustained 30 s and >= 300 KB.
 *  - Ports 7700-8300 and Tencent AS132203 / Zenlayer AS21859 raise confidence only.
 *  - Failed attempt: game-port UDP, >= 30 sent, 0 received after 10 s.
 *  - Every flow to the match server (same IP, or same /24 | /64) joins the open session; the
 *    game swaps UDP sockets often (new source port, overlapping by ~200 ms), which is NOT a drop.
 *    v0.1.2: a Reconnect is counted only when nothing came back from the server on any of the
 *    session's flows for >= reconnectMinGapMs before the new flow started.
 *  - v0.1.2: a session starts at the first two-way flow to that server IP seen shortly before
 *    the flow that crossed the candidate threshold (the loading phase is often a separate socket).
 *  - The session stays open until no packets for 2 minutes.
 *  - v0.1.3, nDPI CoD Mobile signatures (src/lib/protocols/cod_mobile.c, LGPL-3.0, ntop.org; see
 *    [CodSig]), read from the native flow table:
 *    - UDP 7500 flows still are region probes by port; the "ping" signature marks them verified.
 *    - The match signature (0xCE + "LOC_PREFAB_LOADOUTNAME_1" in a flow's first 4 packets) is a
 *      strong match signal: it makes the server's confidence HIGH, reports the server once
 *      ([ClassifierEvent.MatchSignature]), holds pings like live match traffic, and lets a candidate
 *      that carries it be confirmed after [Config.sigConfirmSustainMs] / [Config.sigConfirmBytes].
 *      It never creates a candidate by itself: the rate rules above still have to be met.
 */
class Classifier(
    private val cfg: Config = Config(),
    private val asnOf: (String) -> String? = { null }
) {
    data class Config(
        val minPps: Double = 15.0,
        val rateWindowMs: Long = 2_000,
        val candidateSustainMs: Long = 10_000,
        val candidateBytes: Long = 100_000,
        val confirmSustainMs: Long = 30_000,
        val confirmBytes: Long = 300_000,
        val sustainGraceMs: Long = 3_000,
        val gamePorts: IntRange = 7700..8300,
        val probePort: Int = 7500,
        val voicePorts: IntRange = 20000..20002,
        val voiceCidr: String = "49.51.0.0/16",
        val lobbyPort: Int = 65010,
        val failedMinSent: Long = 30,
        val failedAfterMs: Long = 10_000,
        val probeTimeoutMs: Long = 5_000,
        val reconnectWindowMs: Long = 120_000,
        val reconnectMinGapMs: Long = 1_000,
        /** v0.1.3: confirmation of a candidate that carries the nDPI CoD match signature. */
        val sigConfirmSustainMs: Long = 20_000,
        val sigConfirmBytes: Long = 200_000,
        /** v0.1.3: a flow with the match signature counts as live game traffic this long after its last packet. */
        val sigLiveMs: Long = 5_000,
        val adoptWindowMs: Long = 90_000,
        val bigGapMs: Long = 3_000,
        val flowForgetMs: Long = 180_000
    )

    private class Sample(val ts: Long, val pktsOut: Long, val pktsIn: Long)

    private class FlowState(var snap: FlowSnapshot) {
        val samples = ArrayDeque<Sample>()
        var cls = FlowClass.UNKNOWN
        var sustainStart: Long? = null
        var lastOkMs = 0L
        var candidate = false
        var confirmed = false
        var failedEmitted = false
        var probeEmitted = false
        var lobbyEmitted = false
        var sigEmitted = false
        var sessionKey: String? = null
    }

    class Session(val key: String, val serverIp: String, var port: Int, val startMs: Long, var confidence: Confidence) {
        /** Some flow of the session (or to its server) carried the nDPI CoD match signature (v0.1.3). */
        var codSig = false
        /** Flows that joined without a real gap (socket swaps): counted as flows, not reconnects. */
        var flowSwitches = 0
        var activeFlowId = 0L
        val flows = LinkedHashMap<Long, FlowSnapshot>()
        var confirmed = false
        var reconnects = 0
        var lastActivityMs = startMs
        val bytesOut get() = flows.values.sumOf { it.bytesOut }
        val bytesIn get() = flows.values.sumOf { it.bytesIn }
        val pktsOut get() = flows.values.sumOf { it.pktsOut }
        val pktsIn get() = flows.values.sumOf { it.pktsIn }
        val maxGapMs get() = flows.values.maxOfOrNull { it.maxGapMs } ?: 0L
    }

    private val flows = HashMap<Long, FlowState>()
    private val sessions = LinkedHashMap<String, Session>()

    fun openSessions(): List<Session> = sessions.values.toList()

    /**
     * True while some game-port UDP flow is sustaining two-way match-rate traffic, even before it is
     * a candidate (the first ~10 s of a match). Pings are held back then too (v0.1.2).
     */
    var gameTrafficLive = false
        private set
    fun classOf(flowId: Long): FlowClass = flows[flowId]?.cls ?: FlowClass.UNKNOWN
    fun trackedFlows(): List<Pair<FlowSnapshot, FlowClass>> = flows.values.map { it.snap to it.cls }

    fun confidenceOf(ip: String, port: Int, codSig: Boolean = false): Confidence {
        if (codSig) return Confidence.HIGH   // v0.1.3: the payload itself says CoD Mobile match
        var score = 0
        if (port in cfg.gamePorts) score++
        if (asnOf(ip) in AsnTable.GAME_ASNS) score++
        return when (score) { 2 -> Confidence.HIGH; 1 -> Confidence.MEDIUM; else -> Confidence.LOW }
    }

    /** Feed one dump (only flows that changed are in it) taken at [nowMs]. */
    fun update(nowMs: Long, dump: FlowDumpResult): List<ClassifierEvent> {
        val out = ArrayList<ClassifierEvent>()

        for (s in dump.flows) {
            val st = flows[s.id]
            if (st == null) flows[s.id] = FlowState(s) else st.snap = s
        }

        // flows sorted by first packet so reconnect order is stable
        for (st in flows.values.sortedBy { it.snap.firstMs }) {
            val s = st.snap
            st.samples.addLast(Sample(nowMs, s.pktsOut, s.pktsIn))
            while (st.samples.size > 2 && st.samples.first().ts < nowMs - 15_000) st.samples.removeFirst()
            classify(nowMs, st, out)
            st.sessionKey?.let { k -> sessions[k]?.let { sess ->
                sess.flows[s.id] = s
                if (s.hasMatchSig && !sess.codSig) { sess.codSig = true; sess.confidence = Confidence.HIGH }
            } }
        }

        // gap events on match flows
        for (g in dump.gaps) {
            val st = flows[g.flowId] ?: continue
            val sess = st.sessionKey?.let { sessions[it] } ?: continue
            out += ClassifierEvent.Gap(g.tsMs, sess.key, sess.serverIp, g.gapMs,
                if (g.gapMs >= cfg.bigGapMs) "gap" else "lag_spike")
        }

        // session progress / end
        val it = sessions.values.iterator()
        while (it.hasNext()) {
            val sess = it.next()
            val last = sess.flows.values.maxOfOrNull { it.lastMs } ?: sess.lastActivityMs
            sess.lastActivityMs = maxOf(sess.lastActivityMs, last)
            if (nowMs - sess.lastActivityMs >= cfg.reconnectWindowMs) {
                out += ClassifierEvent.MatchEnded(nowMs, sess.key, sess.serverIp, sess.lastActivityMs)
                for (id in sess.flows.keys) flows[id]?.sessionKey = null
                it.remove()
            } else {
                out += ClassifierEvent.MatchProgress(nowMs, sess.key, sess.serverIp, sess.port,
                    sess.bytesOut, sess.bytesIn, sess.pktsOut, sess.pktsIn, sess.flows.size, sess.reconnects, sess.maxGapMs)
            }
        }

        gameTrafficLive = flows.values.any {
            (it.sustainStart != null && nowMs - it.lastOkMs <= cfg.sustainGraceMs + 2_000) ||
                (it.snap.hasMatchSig && !it.snap.isClosed && nowMs - it.snap.lastMs <= cfg.sigLiveMs)
        }

        // forget old flows that are not part of an open session
        flows.entries.removeAll { (_, st) ->
            st.sessionKey == null && (nowMs - st.snap.lastMs > cfg.flowForgetMs || (st.snap.isClosed && nowMs - st.snap.closedMs > 10_000))
        }
        return out
    }

    private fun classify(nowMs: Long, st: FlowState, out: MutableList<ClassifierEvent>) {
        val s = st.snap
        when {
            s.dstPort == 53 -> st.cls = FlowClass.DNS
            s.isTcp -> {
                if (s.dstPort == cfg.lobbyPort || (s.host?.contains("lobby", ignoreCase = true) == true)) {
                    st.cls = FlowClass.LOBBY
                    if (!st.lobbyEmitted) { st.lobbyEmitted = true; out += ClassifierEvent.LobbySeen(nowMs, s.dstIp, s.dstPort, s.host) }
                }
            }
            !s.isUdp -> {}
            IpAddr.isPrivate(s.dstIp) -> {}
            s.dstPort in cfg.voicePorts && IpAddr.isV4(s.dstIp) && Ipv4.inCidr(s.dstIp, cfg.voiceCidr) -> st.cls = FlowClass.VOICE
            s.dstPort == cfg.probePort -> {
                st.cls = FlowClass.REGION_PROBE
                if (!st.probeEmitted) {
                    if (s.firstInMs > 0 && s.firstOutMs > 0) {
                        st.probeEmitted = true
                        out += ClassifierEvent.ProbeSeen(nowMs, s.dstIp, s.dstPort, (s.firstInMs - s.firstOutMs).coerceAtLeast(0),
                            (s.sig and CodSig.PROBE_OUT) != 0, (s.sig and CodSig.PROBE_IN) != 0)
                    } else if (nowMs - s.firstMs >= cfg.probeTimeoutMs) {
                        st.probeEmitted = true
                        out += ClassifierEvent.ProbeSeen(nowMs, s.dstIp, s.dstPort, null, (s.sig and CodSig.PROBE_OUT) != 0, false)
                    }
                }
            }
            s.dstPort == 443 || s.dstPort == 123 -> {}
            else -> classifyGameUdp(nowMs, st, out)
        }
    }

    private fun classifyGameUdp(nowMs: Long, st: FlowState, out: MutableList<ClassifierEvent>) {
        val s = st.snap

        if (s.hasMatchSig && !st.sigEmitted) {
            st.sigEmitted = true
            out += ClassifierEvent.MatchSignature(nowMs, s.dstIp, s.dstPort, s.id)
        }

        // a new flow to the server of an open session: a socket swap, or a reconnect after a real gap
        if (st.sessionKey == null && s.pktsOut > 0) {
            val sess = findSession(s.dstIp)
            if (sess != null && sess.activeFlowId != s.id && s.firstMs >= sess.startMs && s.id !in sess.flows) {
                val old = sess.flows[sess.activeFlowId]
                val lastIn = sess.flows.values.filter { it.id != s.id }
                    .maxOfOrNull { f -> f.lastInMs.takeIf { it > 0 } ?: f.lastMs } ?: sess.lastActivityMs
                val silence = s.firstMs - lastIn
                if (silence >= cfg.reconnectMinGapMs) {
                    sess.reconnects++
                    out += ClassifierEvent.Reconnect(s.firstMs, sess.key, sess.serverIp, old?.dstPort ?: sess.port,
                        s.dstPort, s.dstIp, silence)
                } else sess.flowSwitches++
                sess.activeFlowId = s.id
                sess.port = s.dstPort
                sess.flows[s.id] = s
                st.sessionKey = sess.key
            }
        }

        // two-way rate over the last rateWindowMs
        val s0 = st.samples.lastOrNull { it.ts <= nowMs - cfg.rateWindowMs } ?: st.samples.firstOrNull()
        val dt = if (s0 != null) nowMs - s0.ts else 0L
        if (s0 != null && dt >= 1000) {
            val rOut = (s.pktsOut - s0.pktsOut) * 1000.0 / dt
            val rIn = (s.pktsIn - s0.pktsIn) * 1000.0 / dt
            if (rOut >= cfg.minPps && rIn >= cfg.minPps) {
                if (st.sustainStart == null) st.sustainStart = nowMs
                st.lastOkMs = nowMs
            } else if (st.sustainStart != null && nowMs - st.lastOkMs > cfg.sustainGraceMs && !st.confirmed) {
                st.sustainStart = null
            }
        }
        val sustained = st.sustainStart?.let { st.lastOkMs - it } ?: 0L

        if (!st.candidate && sustained >= cfg.candidateSustainMs && s.totalBytes >= cfg.candidateBytes) {
            st.candidate = true
            st.cls = FlowClass.MATCH_CANDIDATE
            if (st.sessionKey == null) {
                // earlier two-way flows to the same server (loading phase on another socket) start the match
                val earlier = flows.values.filter { o ->
                    o !== st && o.sessionKey == null && o.snap.isUdp && o.snap.dstIp == s.dstIp &&
                        o.snap.dstPort != cfg.probePort && o.snap.pktsIn > 0 && o.snap.pktsOut > 0 &&
                        o.snap.firstMs <= s.firstMs && s.firstMs - o.snap.lastMs <= cfg.adoptWindowMs
                }
                val start = minOf(s.firstMs, earlier.minOfOrNull { it.snap.firstMs } ?: s.firstMs)
                val sig = s.hasMatchSig || earlier.any { it.snap.hasMatchSig }
                val conf = confidenceOf(s.dstIp, s.dstPort, sig)
                val sess = Session("${s.dstIp}@$start", s.dstIp, s.dstPort, start, conf)
                sess.codSig = sig
                for (o in earlier.sortedBy { it.snap.firstMs }) {
                    sess.flows[o.snap.id] = o.snap
                    o.sessionKey = sess.key
                    if (o.cls == FlowClass.UNKNOWN || o.cls == FlowClass.FAILED_MATCH) o.cls = FlowClass.MATCH_CANDIDATE
                }
                sess.activeFlowId = s.id
                sess.flows[s.id] = s
                sessions[sess.key] = sess
                st.sessionKey = sess.key
                out += ClassifierEvent.MatchCandidate(nowMs, sess.key, s.dstIp, s.dstPort, s.id, conf)
            }
        }
        val sessSig = s.hasMatchSig || (st.sessionKey?.let { sessions[it]?.codSig } == true)
        val confirmByRate = sustained >= cfg.confirmSustainMs && s.totalBytes >= cfg.confirmBytes
        val confirmBySig = sessSig && sustained >= cfg.sigConfirmSustainMs && s.totalBytes >= cfg.sigConfirmBytes
        if (st.candidate && !st.confirmed && (confirmByRate || confirmBySig)) {
            st.confirmed = true
            st.cls = FlowClass.MATCH_CONFIRMED
            val sess = st.sessionKey?.let { sessions[it] }
            if (sess != null && !sess.confirmed) {
                sess.confirmed = true
                out += ClassifierEvent.MatchConfirmed(nowMs, sess.key, sess.serverIp, sess.port, sess.startMs, sess.confidence, s.host, sess.codSig)
            }
        }
        if (st.cls == FlowClass.UNKNOWN && st.sessionKey != null) st.cls = FlowClass.MATCH_CANDIDATE

        if (!st.failedEmitted && st.sessionKey == null && s.dstPort in cfg.gamePorts && s.pktsIn == 0L &&
            s.pktsOut >= cfg.failedMinSent && nowMs - s.firstMs >= cfg.failedAfterMs) {
            st.failedEmitted = true
            st.cls = FlowClass.FAILED_MATCH
            out += ClassifierEvent.FailedAttempt(nowMs, s.dstIp, s.dstPort, s.pktsOut)
        }
    }

    private fun findSession(ip: String): Session? =
        sessions.values.firstOrNull { it.serverIp == ip }
            ?: sessions.values.firstOrNull { IpAddr.sameNet(it.serverIp, ip) }
}
