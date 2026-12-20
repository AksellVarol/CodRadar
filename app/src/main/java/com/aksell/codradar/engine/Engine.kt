package com.aksell.codradar.engine

import android.content.Context
import com.aksell.codradar.db.CodDb
import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.ping.PingRound
import com.aksell.codradar.ping.PingScheduler
import com.aksell.codradar.widget.Widgets

/**
 * Glue between the native flow dump, the [Classifier] and the database.
 * One instance per capture session; [onDump] is called once per second from the
 * capture service's tick thread.
 */
class Engine(private val ctx: Context) {
    private val db = CodDb.get(ctx)
    private val asn = Bundled.asnTable(ctx)
    val classifier = Classifier(asnOf = { ip -> asn.lookup(ip)?.asn ?: db.server(ip)?.asn })

    private val matchIds = HashMap<String, Long>()                 // session key -> matches.id
    private val pending = HashMap<String, MutableList<ClassifierEvent>>()  // events before confirmation
    private val lastProgressWrite = HashMap<String, Long>()
    private val log = ArrayDeque<String>()
    private val dnsNames = HashMap<String, String>()
    @Volatile var lastStats: NativeStats? = null
        private set
    /** True while any match session (candidate or confirmed) is open: no ping may be sent then. */
    @Volatile var matchSessionOpen = false
        private set

    var onlineGeoEnabled: Boolean
        get() = GeoResolver.onlineEnabled
        set(v) { GeoResolver.onlineEnabled = v }

    fun activeMatchId(ip: String): Long? = synchronized(this) {
        classifier.openSessions().firstOrNull { it.serverIp == ip }?.let { matchIds[it.key] }
    }

    @Synchronized
    fun onDump(nowMs: Long, dump: FlowDumpResult) {
        dump.stats?.let { lastStats = it }
        dump.dns.forEach { dnsNames[it.ip] = it.name }
        for (p in dump.probes) {
            // v0.1.3: only a real CoD QoS probe (nDPI signature) may be stored for replay
            if (!CodSig.isReplayableProbe(p.payload)) continue
            if (db.putProbeTemplate(p.dstIp, p.payload, p.tsMs)) PingScheduler.limiter.reset(p.dstIp)
        }
        var widgetsDirty = false


        for (ev in classifier.update(nowMs, dump)) {
            when (ev) {
                is ClassifierEvent.MatchCandidate -> {
                    db.touchServer(ev.serverIp, ServerRow.ROLE_KNOWN, nowMs, ev.port, dnsNames[ev.serverIp])
                    matchSessionOpen = true
                    ensureLocation(ev.serverIp)
                    note("candidate ${ev.serverIp}:${ev.port} (${ev.confidence})")
                }
                is ClassifierEvent.MatchConfirmed -> {
                    val isNew = db.server(ev.serverIp)?.role != ServerRow.ROLE_MATCH
                    db.touchServer(ev.serverIp, ServerRow.ROLE_MATCH, nowMs, ev.port, ev.host ?: dnsNames[ev.serverIp])
                    db.markMatchServer(ev.serverIp, ev.port, nowMs)
                    ensureLocation(ev.serverIp)
                    val id = db.insertMatch(ev.key, ev.serverIp, ev.port, ev.startMs, nowMs, ev.confidence.name, ev.host)
                    matchIds[ev.key] = id
                    pending.remove(ev.key)?.forEach { record(it, id) }
                    widgetsDirty = true
                    note("MATCH ${ev.serverIp}:${ev.port} id=$id${if (isNew) " NEW SERVER" else ""}${if (ev.codSig) " (CoD sig)" else ""}")
                }
                is ClassifierEvent.MatchProgress -> {
                    val id = matchIds[ev.key] ?: continue
                    if (nowMs - (lastProgressWrite[ev.key] ?: 0L) >= 5_000) {
                        lastProgressWrite[ev.key] = nowMs
                        db.updateMatchProgress(id, ev.port, ev.bytesOut, ev.bytesIn, ev.pktsOut, ev.pktsIn, ev.flows, ev.reconnects, ev.maxGapMs)
                    }
                }
                is ClassifierEvent.Reconnect, is ClassifierEvent.Gap -> {
                    val key = if (ev is ClassifierEvent.Reconnect) ev.key else (ev as ClassifierEvent.Gap).key
                    val id = matchIds[key]
                    if (id != null) record(ev, id) else pending.getOrPut(key) { ArrayList() }.add(ev)
                    if (ev is ClassifierEvent.Reconnect) {
                        if (ev.newServerIp != ev.serverIp) {
                            db.touchServer(ev.newServerIp, ServerRow.ROLE_KNOWN, nowMs, ev.newPort)
                            ensureLocation(ev.newServerIp)
                        }
                        note("reconnect ${ev.serverIp} ${ev.oldPort}->${ev.newPort} after ${ev.silenceMs} ms")
                    } else if ((ev as ClassifierEvent.Gap).kind == "gap") note("gap ${ev.gapMs} ms on ${ev.serverIp}")
                }
                is ClassifierEvent.MatchEnded -> {
                    val id = matchIds.remove(ev.key)
                    pending.remove(ev.key)
                    lastProgressWrite.remove(ev.key)
                    if (id != null) {
                        db.endMatch(id, ev.endMs)
                        Widgets.storeMatchScore(ctx, id)   // v0.1.5: "last match" health for the widgets
                        widgetsDirty = true
                    }
                    note("match ended ${ev.serverIp}${if (id == null) " (never confirmed)" else " id=$id"}")
                }
                is ClassifierEvent.ProbeSeen -> {
                    val port = Policy.portToStore(ev.port, true, db.server(ev.serverIp)?.role)
                    db.touchServer(ev.serverIp, ServerRow.ROLE_PROBE, nowMs, port, dnsNames[ev.serverIp])
                    val open = classifier.openSessions().isNotEmpty()
                    if (ev.rttMs != null) db.insertPing(ev.serverIp, nowMs, ev.rttMs.toDouble(), PingRound.KIND_PROBE,
                        if (open) activeMatchIdLocked(ev.serverIp) else null, Policy.probeContext(open))
                    ensureLocation(ev.serverIp)
                    note("probe ${ev.serverIp} rtt=${ev.rttMs ?: "none"}${if (ev.verified) " sig" else ""}${if (ev.replyVerified) "+reply" else ""}")
                }
                is ClassifierEvent.FailedAttempt -> {
                    db.touchServer(ev.serverIp, ServerRow.ROLE_KNOWN, nowMs, ev.port)
                    db.insertDisconnect(null, ev.serverIp, ev.tsMs, "failed_attempt", null, null, ev.port)
                    note("failed attempt ${ev.serverIp}:${ev.port} (${ev.pktsOut} sent, 0 back)")
                }
                is ClassifierEvent.MatchSignature -> {
                    // nDPI CoD Mobile match signature: this IP is a CoD match server (shown, pinged out of match)
                    db.touchServer(ev.serverIp, ServerRow.ROLE_KNOWN, nowMs, ev.port, dnsNames[ev.serverIp])
                    ensureLocation(ev.serverIp)
                    note("CoD match signature ${ev.serverIp}:${ev.port}")
                }
                is ClassifierEvent.LobbySeen -> note("lobby ${ev.host ?: ev.serverIp}:${ev.port}")
            }
        }
        matchSessionOpen = classifier.openSessions().isNotEmpty() || classifier.gameTrafficLive
        if (widgetsDirty) Widgets.refresh(ctx)
    }

    private fun activeMatchIdLocked(ip: String): Long? =
        classifier.openSessions().firstOrNull { it.serverIp == ip }?.let { matchIds[it.key] }

    private fun record(ev: ClassifierEvent, matchId: Long) {
        when (ev) {
            is ClassifierEvent.Reconnect ->
                db.insertDisconnect(matchId, ev.newServerIp, ev.tsMs, "reconnect", ev.silenceMs, ev.oldPort, ev.newPort)
            is ClassifierEvent.Gap -> {
                db.insertDisconnect(matchId, ev.serverIp, ev.tsMs, ev.kind, ev.gapMs, null, null)
                if (ev.kind == "lag_spike") db.incLagSpikes(matchId)
            }
            else -> {}
        }
    }

    /** ASN hint, then location: offline at once, online (with fallbacks, cached) in the background. */
    private fun ensureLocation(ip: String) {
        asn.lookup(ip)?.let { db.setAsnIfMissing(ip, it.asn) }
        GeoResolver.ensure(ctx, ip)
    }

    private fun note(s: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        synchronized(log) {
            log.addFirst("$t $s")
            while (log.size > 60) log.removeLast()
        }
    }

    data class OpenSession(val serverIp: String, val port: Int, val confirmed: Boolean, val startMs: Long, val matchId: Long?,
                           val bytesOut: Long = 0, val bytesIn: Long = 0)

    /** Open match sessions (taken under the engine lock), for the Live screen. */
    @Synchronized
    fun openSessions(): List<OpenSession> =
        classifier.openSessions().map { OpenSession(it.serverIp, it.port, it.confirmed, it.startMs, matchIds[it.key], it.bytesOut, it.bytesIn) }

    /** Live text for diagnostics (taken under the engine lock). */
    @Synchronized
    fun debugText(): String {
        val sb = StringBuilder()
        sb.append("\n-- open match sessions --\n")
        classifier.openSessions().forEach {
            sb.append("${it.serverIp}:${it.port} confirmed=${it.confirmed} conf=${it.confidence} recon=${it.reconnects} " +
                "in=${it.bytesIn / 1024}KB out=${it.bytesOut / 1024}KB maxGap=${it.maxGapMs}ms switches=${it.flowSwitches}\n")
        }
        sb.append("\n-- flows (newest 40, DNS hidden) --\n")
        classifier.trackedFlows().sortedByDescending { it.first.lastMs }.filter { it.second != FlowClass.DNS }.take(40).forEach { (f, c) ->
            val p = if (f.isUdp) "U" else if (f.isTcp) "T" else "I"
            sb.append("$p ${f.dstIp}:${f.dstPort} ${c.name.lowercase()} ${f.pktsOut}/${f.pktsIn}p ${f.host ?: ""}\n")
        }
        sb.append("\n-- log --\n")
        recentLog().take(25).forEach { sb.append(it).append('\n') }
        return sb.toString()
    }

    fun recentLog(): List<String> = synchronized(log) { log.toList() }

    fun shutdown(nowMs: Long) {
        synchronized(this) {
            for ((key, id) in matchIds) {
                val sess = classifier.openSessions().firstOrNull { it.key == key }
                db.endMatch(id, sess?.lastActivityMs ?: nowMs)
                Widgets.storeMatchScore(ctx, id)
            }
            matchIds.clear()
        }
        Widgets.refresh(ctx)
    }
}
