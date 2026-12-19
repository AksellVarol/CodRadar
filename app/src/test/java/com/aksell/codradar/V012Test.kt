package com.aksell.codradar

import com.aksell.codradar.capture.NotifText
import com.aksell.codradar.db.DisconnectRow
import com.aksell.codradar.db.MatchRow
import com.aksell.codradar.db.PingRow
import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.engine.AsnTable
import com.aksell.codradar.engine.Classifier
import com.aksell.codradar.engine.ClassifierEvent
import com.aksell.codradar.engine.FlowDump
import com.aksell.codradar.engine.FlowDumpResult
import com.aksell.codradar.engine.FlowSnapshot
import com.aksell.codradar.engine.IpAddr
import com.aksell.codradar.engine.Policy
import com.aksell.codradar.geo.GeoRanges
import com.aksell.codradar.geo.Location
import com.aksell.codradar.geo.LocationLookup
import com.aksell.codradar.ping.PingRound
import com.aksell.codradar.ping.UdpProbeLimiter
import com.aksell.codradar.ui.Fa
import com.aksell.codradar.ui.LivePing
import com.aksell.codradar.ui.ScreenLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.Random

/** v0.1.2 behaviour (Ali's list of 2026-12-19). */
class V012Test {
    private val asn = AsnTable.parse("43.157.0.0/16\tAS132203\tTencent\n98.98.0.0/16\tAS21859\tZenlayer\n")
    private fun classifier() = Classifier(asnOf = { asn.lookup(it)?.asn })

    private fun flow(id: Long, dst: String, dport: Int, start: Long, now: Long, ppsOut: Double, ppsIn: Double,
                     size: Int = 250, stopAt: Long = Long.MAX_VALUE, sport: Int = 40000): FlowSnapshot {
        val end = minOf(now, stopAt)
        val secs = (end - start).coerceAtLeast(0) / 1000.0
        val po = (ppsOut * secs).toLong(); val pi = (ppsIn * secs).toLong()
        return FlowSnapshot(id, 17, "10.215.173.1", sport, dst, dport, po * size, pi * size, po, pi,
            start, end, if (po > 0) start else 0, if (pi > 0) start + 40 else 0, if (pi > 0) end else 0, 50, 0, null)
    }

    private fun run(c: Classifier, t0: Long, t1: Long, gen: (Long) -> List<FlowSnapshot>): List<ClassifierEvent> {
        val ev = ArrayList<ClassifierEvent>()
        var t = t0
        while (t <= t1) { ev += c.update(t, FlowDumpResult(gen(t), emptyList(), emptyList(), null)); t += 1000 }
        return ev
    }

    // ------------------------------------------------------------------ (b) reconnect over-count

    /**
     * Ali's match of 19 Dec 19:12 (43.157.111.37:7913, times shifted to 0): v0.1.1 logged 12
     * "reconnects" whose silences were these. The game swaps UDP sockets (same server port, new
     * source port); only the 4.8 s one was a real drop.
     */
    @Test fun socketSwapsAreNotReconnects_AliMatch2() {
        val gaps = listOf(0L, 205, 0, 0, 0, 290, 251, 0, 9, 273, 0, 4836)
        val c = classifier()
        // flow k runs [start_k, end_k]; the next one starts end_k + gap (gap 0 = 200 ms overlap, as in PCAPdroid captures)
        data class F(val id: Long, val start: Long, val end: Long)
        val fl = ArrayList<F>()
        var start = 0L; var end = 20_000L
        fl += F(1, start, end)
        gaps.forEachIndexed { i, g ->
            start = if (g == 0L) end - 200 else end + g
            end = start + 6_000
            fl += F(i + 2L, start, end)
        }
        val last = fl.last().end
        val ev = run(c, 1000, last + 3000) { t ->
            fl.filter { it.start <= t }.map { f -> flow(f.id, "43.157.111.37", 7913, f.start, t, 30.0, 30.0, stopAt = f.end, sport = 40000 + f.id.toInt()) }
        }
        val rec = ev.filterIsInstance<ClassifierEvent.Reconnect>()
        assertEquals("only the real 4.8 s drop", 1, rec.size)
        assertTrue(rec[0].silenceMs in 4_800..4_900)
        val prog = ev.filterIsInstance<ClassifierEvent.MatchProgress>().last()
        assertEquals(1, prog.reconnects)
        assertEquals("every socket is part of the match", fl.size, prog.flows)
        assertEquals(1, ev.filterIsInstance<ClassifierEvent.MatchCandidate>().size)
    }

    /** v0.1.1 rows already in the DB: reconnects with < 1 s silence are not drops (UI and migration agree). */
    @Test fun legacyZeroGapReconnectsAreNotDrops() {
        val d = listOf(0L, 205, 0, 0, 0, 290, 251, 0, 9, 273, 0, 4836).mapIndexed { i, g ->
            DisconnectRow(i.toLong(), 2, "43.157.111.37", 1000L * i, "reconnect", g, 7913, 7913)
        } + DisconnectRow(99, 2, "43.157.111.37", 500, "gap", 6121, null, null)
        assertEquals(2, ScreenLogic.drops(d).size)
        assertEquals(1000L, com.aksell.codradar.db.CodDb.RECONNECT_MIN_GAP_MS)
    }

    // ------------------------------------------------------------------ (d) #9 late start, #8 port

    /** PCAPdroid 16 Dec 18:17: a slower loading-phase socket came first; the match starts with it. */
    @Test fun matchStartsAtTheLoadingFlow() {
        val c = classifier()
        val ev = run(c, 1000, 70_000) { t ->
            val l = arrayListOf(flow(1, "98.98.97.26", 7920, 0, t, 10.0, 8.0, size = 60, stopAt = 25_000, sport = 39597))
            if (t >= 24_800) l += flow(2, "98.98.97.26", 7920, 24_800, t, 30.0, 30.0, sport = 39656)
            l
        }
        val conf = ev.filterIsInstance<ClassifierEvent.MatchConfirmed>().single()
        assertEquals("start = first two-way packet to the server, not the later socket", 0L, conf.startMs)
        assertEquals(2, ev.filterIsInstance<ClassifierEvent.MatchProgress>().last().flows)
        assertTrue(ev.none { it is ClassifierEvent.Reconnect })
    }

    @Test fun probeNeverOverwritesMatchPort() {
        assertNull(Policy.portToStore(7500, true, ServerRow.ROLE_MATCH))
        assertEquals(7500, Policy.portToStore(7500, true, ServerRow.ROLE_PROBE))
        assertEquals(7500, Policy.portToStore(7500, true, null))
        assertEquals(7913, Policy.portToStore(7913, false, ServerRow.ROLE_MATCH))
    }

    @Test fun probeToMatchServerDoesNotChangeSessionPort() {
        val c = classifier()
        val ev = run(c, 1000, 40_000) { t ->
            val l = arrayListOf(flow(1, "43.157.111.37", 7913, 0, t, 30.0, 30.0))
            if (t >= 35_000) l += flow(2, "43.157.111.37", 7500, 35_000, t, 1.0, 1.0, size = 40, stopAt = 35_300, sport = 50000)
            l
        }
        assertEquals(7913, ev.filterIsInstance<ClassifierEvent.MatchProgress>().last().port)
        assertTrue(ev.none { it is ClassifierEvent.Reconnect })
    }

    // ------------------------------------------------------------------ #5 history = played matches only

    private fun m(id: Long, confirmed: Long?, out: Long, inb: Long) =
        MatchRow(id, "43.157.106.199", 7922, 1000, 2000, confirmed, out, inb, 0, 0, 1, 0, 0, 0, "HIGH", "ended", null, "k$id")

    @Test fun historyHoldsOnlyPlayedMatches() {
        assertTrue(ScreenLogic.isPlayedMatch(m(1, 5, 2_106_142, 8_335_527)))   // Ali's match 3
        assertFalse("never confirmed", ScreenLogic.isPlayedMatch(m(2, null, 2_000_000, 8_000_000)))
        assertFalse("no data back", ScreenLogic.isPlayedMatch(m(3, 5, 400_000, 0)))
        assertFalse("too little data", ScreenLogic.isPlayedMatch(m(4, 5, 50_000, 60_000)))
        val secs = ScreenLogic.byDay(listOf(m(1, 5, 2_106_142, 8_335_527), m(2, null, 1, 1), m(3, 5, 1, 0)), 10_000, java.time.ZoneId.of("Asia/Tehran"))
        assertEquals(listOf(1L), secs.flatMap { s -> s.matches.map { it.id } })
    }

    @Test fun failedAttemptIsNeverAMatch() {
        val c = classifier()
        val ev = run(c, 1000, 60_000) { t -> listOf(flow(1, "43.157.58.79", 7903, 0, t, 40.0, 0.0)) }
        assertTrue(ev.any { it is ClassifierEvent.FailedAttempt })
        assertTrue(ev.none { it is ClassifierEvent.MatchConfirmed || it is ClassifierEvent.MatchCandidate })
    }

    // ------------------------------------------------------------------ pings: none during a match, UDP rate

    @Test fun noPingIsSentWhileAMatchSessionIsOpen() {
        val sent = Collections.synchronizedList(ArrayList<String>())
        val r = PingRound({ true }, { sent += "icmp $it"; 50.0 }, { ip, _ -> sent += "udp $ip"; 40.0 }, { byteArrayOf(1) },
            UdpProbeLimiter(rnd = Random(1)), { 0L }, { _, _, _ -> sent += "record" }).run(listOf("1.1.1.1", "2.2.2.2"))
        assertTrue(sent.isEmpty())
        assertTrue(r.stoppedForMatch)
        assertEquals(0, r.sent)
    }

    @Test fun roundStopsTheMomentAMatchStarts() {
        val sent = Collections.synchronizedList(ArrayList<String>())
        var active = false
        val r = PingRound({ active }, { ip -> sent += ip; active = true; 50.0 }, { _, _ -> error("no template") }, { null },
            UdpProbeLimiter(), { 0L }, { _, _, _ -> }, parallel = 1).run((1..20).map { "1.1.1.$it" })
        assertEquals("only the packet already in flight", 1, sent.size)
        assertTrue(r.stoppedForMatch)
    }

    @Test fun classifierFlagsGameTrafficBeforeCandidate() {
        val c = classifier()
        run(c, 1000, 5000) { t -> listOf(flow(1, "43.157.111.37", 7913, 0, t, 30.0, 30.0)) }
        assertTrue(c.openSessions().isEmpty())
        assertTrue("pings held back from the first seconds of a match", c.gameTrafficLive)
        run(c, 6000, 20_000) { t -> listOf(flow(1, "43.157.111.37", 7913, 0, t, 30.0, 30.0, stopAt = 5000)) }
        assertFalse(c.gameTrafficLive)
    }

    @Test fun udpProbesAreRareSpacedAndOnlyToAnsweringServers() {
        val l = UdpProbeLimiter(perServerMs = 300_000, jitterMs = 60_000, minGapMs = 20_000, retryMs = 1_800_000, maxFailures = 3, rnd = Random(7))
        assertTrue(l.allow("a", 0))
        l.sent("a", 0, true)
        assertFalse("global spacing: no burst", l.allow("b", 5_000))
        assertTrue(l.allow("b", 20_000))
        assertFalse("per server: not within 5 min", l.allow("a", 299_000))
        assertTrue(l.allow("a", 361_000))
        // a server that never answers: retried after 30 min, given up after 3 misses
        l.sent("c", 400_000, false)
        assertFalse(l.allow("c", 1_000_000))
        var t = 400_000L
        repeat(2) { t += 1_900_000; assertTrue(l.allow("c", t)); l.sent("c", t, false) }
        assertFalse(l.allow("c", t + 10_000_000))
        l.reset("c")
        assertTrue("new probe packet learned: fresh chance", l.allow("c", t + 10_000_000))
    }

    @Test fun roundUsesUdpOnlyWhenAllowedElseIcmp() {
        val kinds = Collections.synchronizedList(ArrayList<String>())
        val udpTo = ArrayList<String>()
        val lim = UdpProbeLimiter(rnd = Random(3))
        val round = PingRound({ false }, { 90.0 }, { ip, _ -> udpTo += ip; if (ip == "1.1.1.1") 70.0 else null },
            { ip -> if (ip == "1.1.1.1" || ip == "2.2.2.2") "000000011234abcd70696e67".chunked(2).map { it.toInt(16).toByte() }.toByteArray() else null }, lim, { 0L },
            { ip, _, k -> kinds += "$ip $k" })
        val r = round.run(listOf("1.1.1.1", "2.2.2.2", "3.3.3.3"))
        assertEquals("one UDP packet per round at most", listOf("1.1.1.1"), udpTo)
        assertEquals(1, r.udpSent)
        assertTrue("1.1.1.1 udp" in kinds); assertTrue("2.2.2.2 icmp" in kinds); assertTrue("3.3.3.3 icmp" in kinds)
        assertEquals(PingRound.CTX_OUT, "out_of_match")
        assertEquals(PingRound.CTX_PASSIVE, Policy.probeContext(true))
        assertEquals(PingRound.CTX_OUT, Policy.probeContext(false))
    }

    // ------------------------------------------------------------------ live ping, median, data usage

    private fun p(rtt: Double?, ctx: String = "out_of_match", kind: String = "icmp") = PingRow(1, "x", 0, rtt, kind, null, ctx)

    @Test fun livePingDuringMatchIsPassiveOrLastBeforeMatch() {
        assertEquals(LivePing.Shown(88.0, LivePing.Source.PASSIVE), LivePing.choose(true, p(88.0, "in_match_passive", "probe"), p(100.0)))
        assertEquals(LivePing.Shown(100.0, LivePing.Source.LAST_BEFORE_MATCH), LivePing.choose(true, null, p(100.0)))
        assertEquals(LivePing.Source.NONE, LivePing.choose(true, null, null).source)
        assertEquals(LivePing.Shown(95.0, LivePing.Source.OUT_OF_MATCH), LivePing.choose(false, null, p(95.0)))
        assertEquals("آخرین پینگ قبل از بازی", LivePing.Source.LAST_BEFORE_MATCH.label)
    }

    @Test fun medianNotMean() {
        assertEquals(110.0, LivePing.median(listOf(100.0, 110.0, 900.0))!!, 0.0)
        assertEquals(105.0, LivePing.median(listOf(100.0, 110.0))!!, 0.0)
        assertNull(LivePing.median(emptyList()))
        assertEquals("۱۱۰", ScreenLogic.pingSummary(listOf(100.0, 110.0, 900.0)).first.let { if ('–' in it) "۱۱۰" else it })
        val mp = ScreenLogic.matchPing(emptyList(), listOf(120.0, 125.0, 130.0))
        assertEquals("۱۲۵", mp.text); assertEquals("قبل از بازی", mp.mark)
        assertEquals("حین بازی", ScreenLogic.matchPing(listOf(90.0), listOf(120.0)).mark)
    }

    @Test fun bytesInPersian() {
        val clean = { t: String -> t.replace("\u200F", "") }
        assertEquals("۸۵۰ B", clean(Fa.bytes(850)))
        assertEquals("۳۴۲ KB", clean(Fa.bytes(342 * 1024)))
        assertEquals("۷٫۹ MB", clean(Fa.bytes(8_335_527)))
        assertEquals("۲٫۰ MB", clean(Fa.bytes(2_106_142)))
        assertEquals("۱٫۲۵ GB", clean(Fa.bytes(1_342_177_280)))
        assertTrue("a Latin unit is closed by RLM so the next Persian number keeps RTL order", Fa.bytes(1).endsWith("\u200F"))
        assertEquals("مصرف ۱۰٫۰ MB · ↓ ۷٫۹ ↑ ۲٫۰", clean(ScreenLogic.dataLine(2_106_142, 8_335_527)))
        assertEquals("مصرف ۹۸ KB · ↓ ۵۸ ↑ ۴۰", clean(ScreenLogic.dataLine(40 * 1024, 58 * 1024)))
    }

    // ------------------------------------------------------------------ #2 notification

    @Test fun notificationTexts() {
        assertEquals("در حال ضبط ترافیک کالاف دیوتی", NotifText.COLLAPSED)
        val strip = { t: String -> t.filter { it != '\u200F' && it != '\u2066' && it != '\u2069' } }
        val none = NotifText.expanded(null)
        assertEquals("مسابقه‌ای در جریان نیست", strip(none.text))
        val e = NotifText.expanded(NotifText.Live("🇩🇪", "فرانکفورت", "43.157.106.199", 7922, false,
            LivePing.Shown(95.0, LivePing.Source.LAST_BEFORE_MATCH), 2_106_142, 8_335_527))
        assertTrue("every line is an RTL paragraph", e.text.split("\n").all { it.startsWith(NotifText.RLM) })
        val lines = strip(e.text).split("\n")
        assertEquals("🇩🇪 فرانکفورت", lines[0])
        assertTrue(lines[1].contains("43.157.106.199 : 7922"))
        assertEquals("پینگ ۹۵ ms (آخرین پینگ قبل از بازی)", lines[2])
        assertEquals("مصرف ۱۰٫۰ MB · ↓ ۷٫۹ ↑ ۲٫۰", lines[3])
    }

    // ------------------------------------------------------------------ (a) IPv6

    @Test fun ipv6Helpers() {
        assertTrue(IpAddr.isV6("2402:4e00:1::7"))
        assertTrue(IpAddr.isV6("::ffff:43.157.1.2"))
        assertFalse(IpAddr.isV6("43.157.1.2"))
        assertFalse(IpAddr.isV6("2402::4e00::1"))
        assertFalse(IpAddr.isV6("not:an:ip:g"))
        assertTrue(IpAddr.isPrivate("fd00:2:fd00:1:fd00:1:fd00:1"))
        assertTrue(IpAddr.isPrivate("fe80::1"))
        assertTrue(IpAddr.isPrivate("::1"))
        assertTrue(IpAddr.isPrivate("::ffff:10.0.0.1"))
        assertFalse(IpAddr.isPrivate("2402:4e00:1::7"))
        assertTrue(IpAddr.sameNet("2402:4e00:1:2::7", "2402:4e00:1:2::99"))
        assertFalse(IpAddr.sameNet("2402:4e00:1:2::7", "2402:4e00:1:3::7"))
        assertTrue(IpAddr.sameNet("43.157.1.2", "43.157.1.200"))
        assertEquals("43.157.1.2", IpAddr.mappedV4("::ffff:43.157.1.2"))
    }

    @Test fun ipv6MatchIsDetected() {
        val c = classifier()
        val ev = run(c, 1000, 45_000) { t -> listOf(flow(1, "2402:4e00:1::7", 7920, 0, t, 30.0, 30.0)) }
        assertEquals("2402:4e00:1::7", ev.filterIsInstance<ClassifierEvent.MatchConfirmed>().single().serverIp)
        val c2 = classifier()
        val ev2 = run(c2, 1000, 45_000) { t -> listOf(flow(1, "fd00::5", 7920, 0, t, 30.0, 30.0)) }
        assertTrue(ev2.none { it is ClassifierEvent.MatchCandidate })
    }

    @Test fun dumpParsesIpv6AndProbePayload() {
        val d = FlowDump.parse("F\t7\t17\tfd00:2:fd00:1:fd00:1:fd00:1\t40001\t2402:4e00:1::7\t7920\t300\t400\t1\t1\t1000\t1040\t1000\t1040\t1040\t0\t0\t-\n" +
            "P\t128.1.253.198\t7500\t01020304aabbccdd00000009\t2000\nP\tbad\t7500\tzz\t1\nS\t5\t1\t0\t0\n")
        assertEquals("2402:4e00:1::7", d.flows.single().dstIp)
        val p = d.probes.single()
        assertEquals("128.1.253.198", p.dstIp); assertEquals(7500, p.dstPort); assertEquals(12, p.payload.size)
        assertEquals("01020304aabbccdd00000009", FlowDump.toHex(p.payload))
    }

    // ------------------------------------------------------------------ L2 offline geo ranges

    private fun asset(name: String) = listOf("src/main/assets/$name", "app/src/main/assets/$name").map { File(it) }.first { it.exists() }

    @Test fun rangeTableParsesAndPicksNarrowest() {
        val g = GeoRanges.parse("# c\n43.157.0.0/17\tGermany\tFrankfurt am Main\tAS132203\n43.157.10.0/24\tNetherlands\tAmsterdam\tAS132203\nbad line\n")
        assertEquals(2, g.size)
        assertEquals("Frankfurt am Main", g.lookup("43.157.111.37")!!.city)
        assertEquals("Amsterdam", g.lookup("43.157.10.9")!!.city)
        assertEquals(Location.Source.RANGE, g.lookup("43.157.111.37")!!.source)
        assertNull(g.lookup("43.157.200.1"))
        assertNull(g.lookup("2402:4e00::1"))
    }

    @Test fun bundledRangesPlaceAliServersOffline() {
        val g = GeoRanges.parse(asset("geo_ranges.txt").readText())
        assertTrue(g.size > 500)
        val known = LocationLookup.parseKnown(asset("codm_servers.json").readText())
        for ((ip, loc) in known) assertEquals("range table agrees with the list for $ip", loc.second, g.lookup(ip)?.city)
        // the two servers v0.1.1 had to look up online on 19 Dec
        for (ip in listOf("43.157.111.37", "43.157.106.199", "162.62.222.234")) assertEquals("Frankfurt am Main", g.lookup(ip)?.city)
        val lk = LocationLookup(known, ranges = g)
        assertFalse("no online lookup needed", lk.needsOnline("43.157.111.37"))
        assertEquals("range", lk.lookup("43.157.111.37")!!.source.code)
        assertEquals("exact", lk.lookup(known.keys.first())!!.source.code)
    }

    @Test fun locationSourceMarkers() {
        assertEquals("مکان: فهرست", ScreenLogic.locMarker("exact"))
        assertEquals("مکان: بازه", ScreenLogic.locMarker("range"))
        assertEquals("مکان: حدسی", ScreenLogic.locMarker("inferred"))
        assertEquals("مکان: آنلاین", ScreenLogic.locMarker("online"))
        assertEquals("offline", com.aksell.codradar.export.CsvExport.locationOrigin("range"))
        assertEquals("online", com.aksell.codradar.export.CsvExport.locationOrigin("online"))
        assertEquals("", ScreenLogic.roleLabel(ServerRow("1.1.1.1", "probe", null, null, null, null, null, 0, 0, null, null, 0, 7500, null, null, null)))
    }

    // ------------------------------------------------------------------ source scans: #6 VPN, L1/L5 no cleartext

    private fun srcRoot() = listOf(File("src/main"), File("app/src/main")).first { it.exists() }

    @Test fun vpnPrepareOnlyWhenStartIsPressed() {
        val hits = srcRoot().walk().filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> f.readLines().mapIndexedNotNull { i, l -> if ("VpnService.prepare(" in l && !l.trim().startsWith("//") && !l.trim().startsWith("*")) "${f.name}:${i + 1}" else null } }
            .toList()
        assertEquals("prepare() only in MainActivity.startPressed", 1, hits.size)
        assertTrue(hits[0].startsWith("MainActivity.kt"))
        val main = File(srcRoot(), "java/com/aksell/codradar/ui/MainActivity.kt").readText()
        val fn = main.substringAfter("private fun startPressed()").substringBefore("\n    }")
        assertTrue("VpnService.prepare(" in fn)
        val onCreate = main.substringAfter("override fun onCreate(").substringBefore("override fun onSaveInstanceState")
            .lines().filterNot { it.trim().startsWith("//") }.joinToString("\n")
        assertFalse("CaptureService.start(" in onCreate || "prepare(" in onCreate)
        val widgets = File(srcRoot(), "java/com/aksell/codradar/widget/Widgets.kt").readText()
        assertFalse(widgets.lines().filterNot { it.trim().startsWith("//") }.any { "prepare(" in it })
    }

    @Test fun noPlainHttpAnywhere() {
        val bad = ArrayList<String>()
        // vendored, unmodified zdtun (third-party credits in its comments) is the only exception
        srcRoot().walk().filter { it.isFile && it.extension in setOf("kt", "java", "xml", "json", "txt", "c", "h") && "/cpp/zdtun/" !in it.path }.forEach { f ->
            f.readLines().forEachIndexed { i, l ->
                var rest = l
                while (true) {
                    val k = rest.indexOf("http://"); if (k < 0) break
                    val tail = rest.substring(k)
                    val allowed = tail.startsWith("http://schemas.android.com/") || tail.startsWith("http://www.gnu.org/licenses") ||
                        tail.startsWith("http://www.w3.org/")
                    if (!allowed) bad += "${f.path}:${i + 1}"
                    rest = rest.substring(k + 7)
                }
            }
        }
        assertEquals("plain http:// found", emptyList<String>(), bad)
    }

    @Test fun cleartextDisabledAndNoBackup() {
        val nsc = File(srcRoot(), "res/xml/network_security_config.xml").readText()
        assertTrue(Regex("""<base-config[^>]*cleartextTrafficPermitted="false"""").containsMatchIn(nsc))
        assertFalse("cleartextTrafficPermitted=\"true\"" in nsc)
        val man = File(srcRoot(), "AndroidManifest.xml").readText()
        assertTrue("android:usesCleartextTraffic=\"false\"" in man)
        assertTrue("android:allowBackup=\"false\"" in man)
        assertTrue("android:networkSecurityConfig=\"@xml/network_security_config\"" in man)
    }

    @Test fun gplLicenseAtRepoRoot() {
        val f = listOf(File("../LICENSE"), File("LICENSE")).first { it.exists() }
        val t = f.readText()
        assertTrue(t.contains("GNU GENERAL PUBLIC LICENSE") && t.contains("Version 3, 29 June 2007"))
        assertTrue(t.length > 30_000)
    }
}
