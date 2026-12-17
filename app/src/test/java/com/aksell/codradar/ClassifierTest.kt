package com.aksell.codradar

import com.aksell.codradar.engine.AsnTable
import com.aksell.codradar.engine.Classifier
import com.aksell.codradar.engine.ClassifierEvent
import com.aksell.codradar.engine.Confidence
import com.aksell.codradar.engine.FlowClass
import com.aksell.codradar.engine.FlowDumpResult
import com.aksell.codradar.engine.FlowSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassifierTest {
    private val asn = AsnTable.parse("98.98.0.0/16\tAS21859\tZenlayer\n43.131.0.0/16\tAS132203\tTencent\n")
    private fun classifier() = Classifier(asnOf = { asn.lookup(it)?.asn })

    /** A flow sending [ppsOut]/[ppsIn] packets per second of [size] bytes since [start] (ms), seen at [now]. */
    private fun flow(id: Long, dst: String, dport: Int, start: Long, now: Long, ppsOut: Double, ppsIn: Double,
                     size: Int = 250, proto: Int = 17, closed: Long = 0, host: String? = null, stopAt: Long = Long.MAX_VALUE,
                     sport: Int = 40000): FlowSnapshot {
        val end = minOf(now, stopAt)
        val secs = (end - start) / 1000.0
        val po = (ppsOut * secs).toLong(); val pi = (ppsIn * secs).toLong()
        return FlowSnapshot(id, proto, "10.215.173.1", sport, dst, dport, po * size, pi * size, po, pi,
            start, end, if (po > 0) start else 0, if (pi > 0) start + 40 else 0, if (pi > 0) end else 0, 50, closed, host)
    }

    private fun dump(vararg f: FlowSnapshot) = FlowDumpResult(f.toList(), emptyList(), emptyList(), null)

    /** Feeds one dump per second from t0 to t1 (inclusive) and collects the events. */
    private fun run(c: Classifier, t0: Long, t1: Long, gen: (Long) -> List<FlowSnapshot>): List<ClassifierEvent> {
        val ev = ArrayList<ClassifierEvent>()
        var t = t0
        while (t <= t1) { ev += c.update(t, FlowDumpResult(gen(t), emptyList(), emptyList(), null)); t += 1000 }
        return ev
    }

    @Test fun sustainedTwoWayUdpBecomesCandidateThenConfirmed() {
        val c = classifier()
        val ev = run(c, 1000, 45_000) { t -> listOf(flow(1, "98.98.97.26", 7920, 0, t, 30.0, 30.0)) }
        val cand = ev.filterIsInstance<ClassifierEvent.MatchCandidate>()
        val conf = ev.filterIsInstance<ClassifierEvent.MatchConfirmed>()
        assertEquals(1, cand.size)
        assertEquals(1, conf.size)
        assertEquals("98.98.97.26", conf[0].serverIp)
        assertEquals(7920, conf[0].port)
        assertEquals(Confidence.HIGH, conf[0].confidence)
        assertTrue("candidate after >= 10 s of sustained traffic", cand[0].tsMs >= 10_000)
        assertTrue("confirmed after >= 30 s", conf[0].tsMs >= 30_000)
        assertEquals(FlowClass.MATCH_CONFIRMED, c.classOf(1))
    }

    @Test fun belowRateIsNeverACandidate() {
        val c = classifier()
        val ev = run(c, 1000, 60_000) { t -> listOf(flow(1, "98.98.97.26", 7920, 0, t, 10.0, 10.0, size = 1000)) }
        assertTrue(ev.none { it is ClassifierEvent.MatchCandidate })
    }

    @Test fun oneWayTrafficIsNotAMatch() {
        val c = classifier()
        val ev = run(c, 1000, 60_000) { t -> listOf(flow(1, "98.98.97.26", 7920, 0, t, 40.0, 0.0)) }
        assertTrue(ev.none { it is ClassifierEvent.MatchCandidate })
        val failed = ev.filterIsInstance<ClassifierEvent.FailedAttempt>()
        assertEquals("game-port flow with no replies is a failed attempt", 1, failed.size)
        assertEquals(FlowClass.FAILED_MATCH, c.classOf(1))
    }

    @Test fun lowVolumeIsNotACandidateEvenIfFastEnough() {
        val c = classifier()
        // 16 pps, 40-byte packets: rate OK, but only ~13 KB after 10 s
        val ev = run(c, 1000, 20_000) { t -> listOf(flow(1, "98.98.97.26", 7920, 0, t, 16.0, 16.0, size = 40)) }
        assertTrue(ev.none { it is ClassifierEvent.MatchCandidate })
    }

    @Test fun confidenceUsesPortAndAsn() {
        val c = classifier()
        assertEquals(Confidence.HIGH, c.confidenceOf("43.131.16.59", 7913))
        assertEquals(Confidence.MEDIUM, c.confidenceOf("43.131.16.59", 9999))
        assertEquals(Confidence.MEDIUM, c.confidenceOf("1.2.3.4", 8000))
        assertEquals(Confidence.LOW, c.confidenceOf("1.2.3.4", 9999))
        // still detected (as low confidence) outside the port range / known ASNs
        val ev = run(c, 1000, 40_000) { t -> listOf(flow(1, "1.2.3.4", 9999, 0, t, 30.0, 30.0)) }
        assertEquals(Confidence.LOW, ev.filterIsInstance<ClassifierEvent.MatchConfirmed>().single().confidence)
    }

    @Test fun regionProbeReportsRtt() {
        val c = classifier()
        val f = flow(7, "43.157.79.190", 7500, 1000, 1500, 2.0, 2.0)  // first in = start + 40
        val ev = c.update(2000, dump(f))
        val p = ev.filterIsInstance<ClassifierEvent.ProbeSeen>().single()
        assertEquals(40L, p.rttMs)
        assertEquals(FlowClass.REGION_PROBE, c.classOf(7))
        // reported once only
        assertTrue(c.update(3000, dump(f)).none { it is ClassifierEvent.ProbeSeen })
    }

    @Test fun unansweredProbeReportedWithoutRtt() {
        val c = classifier()
        val ev = run(c, 1000, 7000) { t -> listOf(flow(8, "43.157.79.190", 7500, 0, t, 1.0, 0.0, stopAt = 2000)) }
        val p = ev.filterIsInstance<ClassifierEvent.ProbeSeen>().single()
        assertNull(p.rttMs)
    }

    @Test fun voiceAndLobbyAreNeverMatchServers() {
        val c = classifier()
        val ev = run(c, 1000, 45_000) { t ->
            listOf(flow(1, "49.51.10.20", 20001, 0, t, 50.0, 50.0),
                flow(2, "1.1.1.1", 65010, 0, t, 30.0, 30.0, proto = 6, host = "usalive.lobby2.west.codm.activision.com"))
        }
        assertTrue(ev.none { it is ClassifierEvent.MatchCandidate })
        assertEquals(FlowClass.VOICE, c.classOf(1))
        assertEquals(FlowClass.LOBBY, c.classOf(2))
        assertEquals(1, ev.filterIsInstance<ClassifierEvent.LobbySeen>().size)
    }

    @Test fun newPortToSameServerIsAReconnect() {
        val c = classifier()
        // flow 1 runs 0..60 s then stops; flow 2 (new port) starts at 70 s to the same IP
        val ev = run(c, 1000, 120_000) { t ->
            val l = arrayListOf(flow(1, "98.98.143.150", 7973, 0, t, 30.0, 30.0, stopAt = 60_000))
            if (t >= 70_000) l += flow(2, "98.98.143.150", 7974, 70_000, t, 30.0, 30.0, sport = 40001)
            l
        }
        val r = ev.filterIsInstance<ClassifierEvent.Reconnect>().single()
        assertEquals(7973, r.oldPort)
        assertEquals(7974, r.newPort)
        assertTrue(r.silenceMs in 9_000..11_000)
        assertEquals("one match session, not two", 1, ev.filterIsInstance<ClassifierEvent.MatchCandidate>().size)
        val last = ev.filterIsInstance<ClassifierEvent.MatchProgress>().last()
        assertEquals(2, last.flows)
        assertEquals(1, last.reconnects)
    }

    @Test fun sameSlash24CountsAsSameServer() {
        val c = classifier()
        val ev = run(c, 1000, 80_000) { t ->
            val l = arrayListOf(flow(1, "98.98.97.26", 7920, 0, t, 30.0, 30.0, stopAt = 40_000))
            if (t >= 45_000) l += flow(2, "98.98.97.30", 7921, 45_000, t, 30.0, 30.0)
            l
        }
        val r = ev.filterIsInstance<ClassifierEvent.Reconnect>().single()
        assertEquals("98.98.97.30", r.newServerIp)
    }

    @Test fun matchEndsAfterTwoMinutesOfSilence() {
        val c = classifier()
        val ev = run(c, 1000, 200_000) { t -> listOf(flow(1, "98.98.97.26", 7920, 0, t, 30.0, 30.0, stopAt = 50_000)) }
        val end = ev.filterIsInstance<ClassifierEvent.MatchEnded>().single()
        assertEquals(50_000L, end.endMs)
        assertTrue(end.tsMs >= 170_000)
        assertTrue(c.openSessions().isEmpty())
        // a new flow after the window is a new match, not a reconnect
        val ev2 = run(c, 201_000, 250_000) { t -> listOf(flow(3, "98.98.97.26", 7925, 201_000, t, 30.0, 30.0)) }
        assertTrue(ev2.none { it is ClassifierEvent.Reconnect })
        assertEquals(1, ev2.filterIsInstance<ClassifierEvent.MatchCandidate>().size)
    }

    @Test fun gapEventsOnMatchFlowAreLagSpikesOrGaps() {
        val c = classifier()
        run(c, 1000, 15_000) { t -> listOf(flow(1, "98.98.97.26", 7920, 0, t, 30.0, 30.0)) }
        val ev = c.update(16_000, FlowDumpResult(listOf(flow(1, "98.98.97.26", 7920, 0, 16_000, 30.0, 30.0)),
            listOf(com.aksell.codradar.engine.GapEvent(1, 15_500, 450), com.aksell.codradar.engine.GapEvent(1, 15_900, 3500),
                com.aksell.codradar.engine.GapEvent(99, 15_900, 5000)), emptyList(), null))
        val gaps = ev.filterIsInstance<ClassifierEvent.Gap>()
        assertEquals(2, gaps.size)
        assertEquals("lag_spike", gaps[0].kind)
        assertEquals("gap", gaps[1].kind)
    }

    @Test fun briefDipDoesNotResetSustainedTimer() {
        val c = classifier()
        // 1-second hiccup at 8 s (no packets) must not restart the 10 s count
        var po = 0L; var pi = 0L
        val ev = ArrayList<ClassifierEvent>()
        for (t in 1000L..14_000L step 1000) {
            if (t != 8000L) { po += 30; pi += 30 }
            ev += c.update(t, dump(FlowSnapshot(1, 17, "10.215.173.1", 1, "98.98.97.26", 7920, po * 300, pi * 300, po, pi,
                0, t, 1, 40, t, 0, 0, null)))
        }
        assertNotNull(ev.filterIsInstance<ClassifierEvent.MatchCandidate>().firstOrNull())
    }

    @Test fun dnsAndPrivateTrafficIgnored() {
        val c = classifier()
        val ev = run(c, 1000, 40_000) { t ->
            listOf(flow(1, "10.215.173.2", 53, 0, t, 30.0, 30.0), flow(2, "192.168.1.5", 7900, 0, t, 30.0, 30.0))
        }
        assertTrue(ev.isEmpty() || ev.none { it is ClassifierEvent.MatchCandidate })
        assertEquals(FlowClass.DNS, c.classOf(1))
        assertFalse(c.classOf(2) == FlowClass.MATCH_CANDIDATE)
    }
}
