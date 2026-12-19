package com.aksell.codradar

import com.aksell.codradar.engine.AsnTable
import com.aksell.codradar.engine.Classifier
import com.aksell.codradar.engine.ClassifierEvent
import com.aksell.codradar.engine.CodSig
import com.aksell.codradar.engine.Confidence
import com.aksell.codradar.engine.FlowClass
import com.aksell.codradar.engine.FlowDump
import com.aksell.codradar.engine.FlowDumpResult
import com.aksell.codradar.engine.FlowSnapshot
import com.aksell.codradar.ping.PingRound
import com.aksell.codradar.ping.UdpProbeLimiter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.Random

/**
 * v0.1.3: nDPI's Call of Duty: Mobile signatures (nDPI src/lib/protocols/cod_mobile.c, LGPL-3.0,
 * ntop.org). Positive and negative cases for both, plus how the classifier and pinger use them.
 */
class V013Test {
    private val asn = AsnTable.parse("43.157.0.0/16\tAS132203\tTencent\n98.98.0.0/16\tAS21859\tZenlayer\n")
    private fun classifier() = Classifier(asnOf = { asn.lookup(it)?.asn })

    private fun bytes(hex: String) = FlowDump.hex(hex)!!
    private val probe = bytes("000000011234abcd70696e67")          // ...."ping"

    private fun matchPkt(len: Int, first: Int = 0xCE, text: String? = CodSig.MATCH_TEXT, at: Int = 100): ByteArray {
        val b = ByteArray(len) { 0x41 }
        b[0] = first.toByte()
        if (text != null) text.toByteArray().copyInto(b, at)
        return b
    }

    private fun flow(id: Long, dst: String, dport: Int, start: Long, now: Long, ppsOut: Double, ppsIn: Double,
                     size: Int = 250, stopAt: Long = Long.MAX_VALUE, sig: Int = 0, closed: Long = 0): FlowSnapshot {
        val end = minOf(now, stopAt)
        val secs = (end - start).coerceAtLeast(0) / 1000.0
        val po = (ppsOut * secs).toLong(); val pi = (ppsIn * secs).toLong()
        return FlowSnapshot(id, 17, "10.215.173.1", 40000, dst, dport, po * size, pi * size, po, pi,
            start, end, if (po > 0) start else 0, if (pi > 0) start + 40 else 0, if (pi > 0) end else 0, 50, closed, null, sig)
    }

    private fun run(c: Classifier, t0: Long, t1: Long, gen: (Long) -> List<FlowSnapshot>): List<ClassifierEvent> {
        val ev = ArrayList<ClassifierEvent>()
        var t = t0
        while (t <= t1) { ev += c.update(t, FlowDumpResult(gen(t), emptyList(), emptyList(), null)); t += 1000 }
        return ev
    }

    // ------------------------------------------------------------------ 1. QoS probe signature

    @Test fun probeSignaturePositive() {
        assertTrue(CodSig.isProbe(probe, 12, 50117, 7500))
        assertTrue("the server's reply", CodSig.isProbe(probe, 12, 7500, 50117))
        assertTrue(CodSig.isReplayableProbe(probe))
        assertTrue(CodSig.isProbeReply(probe + ByteArray(20), 12))   // receive buffer larger than the datagram
    }

    @Test fun probeSignatureNegative() {
        assertFalse("port 7500 on neither side", CodSig.isProbe(probe, 12, 50117, 7920))
        assertFalse("11 bytes", CodSig.isProbe(probe.copyOf(11), 11, 50117, 7500))
        assertFalse("13 bytes", CodSig.isProbe(probe.copyOf(13), 13, 50117, 7500))
        assertFalse("pinG", CodSig.isProbe(bytes("000000011234abcd70696e47")))
        assertFalse("ping not at offset 8", CodSig.isProbe(bytes("70696e670000000000000000")))
        assertFalse(CodSig.isProbe(null))
        assertFalse(CodSig.isReplayableProbe(byteArrayOf(1, 2)))
        assertFalse("v0.1.2-style arbitrary template", CodSig.isReplayableProbe(bytes("01020304aabbccdd00000009")))
        assertFalse("reply shorter than 12", CodSig.isProbeReply(probe, 8))
    }

    // ------------------------------------------------------------------ 2. match signature (0xCE)

    @Test fun matchSignaturePositive() {
        assertTrue(CodSig.isMatch(matchPkt(351)))
        assertTrue("text at the very end", CodSig.isMatch(matchPkt(600, at = 600 - 24)))
        assertTrue("text right after the 0xCE byte", CodSig.isMatch(matchPkt(400, at = 1)))
    }

    @Test fun matchSignatureNegative() {
        assertFalse("350 bytes is not > 350", CodSig.isMatch(matchPkt(350)))
        assertFalse("first byte 0xCF", CodSig.isMatch(matchPkt(400, first = 0xCF)))
        assertFalse("0xCE alone is not enough (nDPI also needs the loadout name)", CodSig.isMatch(matchPkt(400, text = null)))
        assertFalse(CodSig.isMatch(matchPkt(400, text = "LOC_PREFAB_LOADOUTNAME_2")))
        assertFalse("cut at the end", CodSig.isMatch(matchPkt(400, text = "LOC_PREFAB_LOADOUTNAME_", at = 400 - 23)))
        assertFalse("len beyond the buffer", CodSig.isMatch(matchPkt(351), 400))
        assertFalse(CodSig.isMatch(null))
    }

    // ------------------------------------------------------------------ dump column

    @Test fun dumpParsesSignatureColumnAndOldLines() {
        val base = "F\t7\t17\t10.215.173.1\t40001\t43.131.16.59\t7913\t300\t400\t1\t1\t1000\t1040\t1000\t1040\t1040\t0\t0\t-"
        assertEquals(CodSig.MATCH, FlowDump.parse("$base\t4\n").flows.single().sig)
        assertTrue(FlowDump.parse("$base\t4\n").flows.single().hasMatchSig)
        assertEquals("19-column line from older native code", 0, FlowDump.parse("$base\n").flows.single().sig)
        val pr = FlowDump.parse("$base\t3\n").flows.single()
        assertTrue(pr.hasProbeSig); assertFalse(pr.hasMatchSig)
    }

    // ------------------------------------------------------------------ classifier: probe flows

    @Test fun probeFlowsAreMarkedVerifiedOnlyWithTheSignature() {
        val c = classifier()
        val ev = run(c, 1000, 2000) { t ->
            listOf(flow(1, "98.98.97.26", 7500, 500, t, 2.0, 2.0, size = 40, stopAt = 1500, sig = CodSig.PROBE_OUT or CodSig.PROBE_IN),
                flow(2, "98.98.97.30", 7500, 500, t, 2.0, 2.0, size = 40, stopAt = 1500, sig = 0))
        }.filterIsInstance<ClassifierEvent.ProbeSeen>()
        val a = ev.single { it.serverIp == "98.98.97.26" }
        val b = ev.single { it.serverIp == "98.98.97.30" }
        assertTrue(a.verified && a.replyVerified)
        assertFalse("port rule unchanged: still a probe, just not verified", b.verified || b.replyVerified)
        assertEquals(FlowClass.REGION_PROBE, c.classOf(1)); assertEquals(FlowClass.REGION_PROBE, c.classOf(2))
    }

    // ------------------------------------------------------------------ classifier: match signature

    @Test fun matchSignatureMakesConfidenceHighAndReportsTheServerOnce() {
        val c = classifier()
        // unknown ASN, port outside 7700-8300: LOW by the old rules
        val ev = run(c, 1000, 45_000) { t -> listOf(flow(1, "203.0.113.9", 9100, 0, t, 30.0, 30.0, sig = CodSig.MATCH)) }
        assertEquals(1, ev.filterIsInstance<ClassifierEvent.MatchSignature>().size)
        assertEquals(Confidence.HIGH, ev.filterIsInstance<ClassifierEvent.MatchCandidate>().single().confidence)
        val conf = ev.filterIsInstance<ClassifierEvent.MatchConfirmed>().single()
        assertEquals(Confidence.HIGH, conf.confidence)
        assertTrue(conf.codSig)
        // same traffic without the signature: LOW, no signature event
        val c2 = classifier()
        val ev2 = run(c2, 1000, 45_000) { t -> listOf(flow(1, "203.0.113.9", 9100, 0, t, 30.0, 30.0)) }
        assertTrue(ev2.none { it is ClassifierEvent.MatchSignature })
        assertEquals(Confidence.LOW, ev2.filterIsInstance<ClassifierEvent.MatchConfirmed>().single().confidence)
        assertFalse(ev2.filterIsInstance<ClassifierEvent.MatchConfirmed>().single().codSig)
    }

    @Test fun signedCandidateIsConfirmedSoonerButNeverWithoutTheRateRules() {
        val c = classifier()
        val ev = run(c, 1000, 28_000) { t -> listOf(flow(1, "43.157.111.37", 7913, 0, t, 30.0, 30.0, sig = CodSig.MATCH)) }
        val conf = ev.filterIsInstance<ClassifierEvent.MatchConfirmed>().single()
        assertTrue("confirmed before the 30 s rule", conf.tsMs < 30_000)
        assertTrue("but only after >= 20 s sustained", conf.tsMs >= 20_000)

        val plain = classifier()
        val ev2 = run(plain, 1000, 28_000) { t -> listOf(flow(1, "43.157.111.37", 7913, 0, t, 30.0, 30.0)) }
        assertTrue("old rule unchanged without the signature", ev2.none { it is ClassifierEvent.MatchConfirmed })
    }

    @Test fun signatureAloneNeverMakesACandidateButHoldsPings() {
        val c = classifier()
        // a loadout packet, then only a trickle (5 pkt/s): not match-rate traffic
        val ev = run(c, 1000, 60_000) { t -> listOf(flow(1, "43.157.111.37", 7913, 0, t, 5.0, 5.0, sig = CodSig.MATCH)) }
        assertTrue(ev.none { it is ClassifierEvent.MatchCandidate || it is ClassifierEvent.MatchConfirmed })
        assertEquals(1, ev.filterIsInstance<ClassifierEvent.MatchSignature>().size)
        assertTrue("signed game flow still active: no pings", c.gameTrafficLive)
        // flow stops: after a few seconds pings are allowed again
        run(c, 61_000, 70_000) { t -> listOf(flow(1, "43.157.111.37", 7913, 0, t, 5.0, 5.0, sig = CodSig.MATCH, stopAt = 60_000)) }
        assertFalse(c.gameTrafficLive)
    }

    @Test fun signatureOnTheLoadingSocketCountsForTheSession() {
        val c = classifier()
        // loading socket (signed, short) then the main socket (unsigned) to the same server
        val ev = run(c, 1000, 28_000) { t ->
            listOf(flow(1, "43.157.111.37", 7913, 0, t, 20.0, 20.0, stopAt = 2_000, sig = CodSig.MATCH),
                flow(2, "43.157.111.37", 7913, 2_000, t, 30.0, 30.0))
        }
        val conf = ev.filterIsInstance<ClassifierEvent.MatchConfirmed>().single()
        assertTrue(conf.codSig)
        assertTrue(conf.tsMs < 32_000)
    }

    @Test fun voiceAndProbeRulesWinOverTheMatchSignature() {
        val c = classifier()
        val ev = run(c, 1000, 45_000) { t -> listOf(flow(1, "49.51.10.10", 20001, 0, t, 30.0, 30.0, sig = CodSig.MATCH)) }
        assertTrue(ev.none { it is ClassifierEvent.MatchCandidate || it is ClassifierEvent.MatchSignature })
        assertEquals(FlowClass.VOICE, c.classOf(1))
    }

    // ------------------------------------------------------------------ pinger: replay only real probes

    @Test fun onlySignedProbeTemplatesAreReplayed() {
        val udpTo = ArrayList<String>()
        val kinds = Collections.synchronizedList(ArrayList<String>())
        val lim = UdpProbeLimiter(minGapMs = 0, rnd = Random(5))
        val round = PingRound({ false }, { 90.0 }, { ip, p -> assertTrue(CodSig.isReplayableProbe(p)); udpTo += ip; 70.0 },
            { ip -> when (ip) { "1.1.1.1" -> bytes("01020304aabbccdd00000009"); "2.2.2.2" -> probe; else -> null } },
            lim, { 0L }, { ip, _, k -> kinds += "$ip $k" })
        val r = round.run(listOf("1.1.1.1", "2.2.2.2", "3.3.3.3"))
        assertEquals(listOf("2.2.2.2"), udpTo)
        assertEquals(1, r.udpSent)
        assertTrue("1.1.1.1 icmp" in kinds); assertTrue("2.2.2.2 udp" in kinds); assertTrue("3.3.3.3 icmp" in kinds)
        assertNull("a non-probe template never touches the limiter", lim.failures("1.1.1.1").takeIf { it > 0 })
    }

    @Test fun signedProbeIsStillNeverSentDuringAMatch() {
        val sent = ArrayList<String>()
        val r = PingRound({ true }, { sent += "icmp"; 1.0 }, { _, _ -> sent += "udp"; 1.0 }, { probe },
            UdpProbeLimiter(rnd = Random(1)), { 0L }, { _, _, _ -> }).run(listOf("1.1.1.1"))
        assertTrue(sent.isEmpty()); assertTrue(r.stoppedForMatch)
    }
}
