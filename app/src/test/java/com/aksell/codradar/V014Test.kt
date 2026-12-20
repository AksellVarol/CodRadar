package com.aksell.codradar

import com.aksell.codradar.capture.NotifText
import com.aksell.codradar.db.PingRow
import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.geo.GeoRanges
import com.aksell.codradar.ui.LivePing
import com.aksell.codradar.ui.LivePing.Sample
import com.aksell.codradar.ui.LivePing.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v0.1.4: in-match ping fallback to the same range, then the same city (no packet sent). */
class V014Test {
    private val min = 60_000L
    private val start = 1_000_000_000L          // match session start
    private val now = start + 10 * min

    private fun p(rtt: Double?, ctx: String = "out_of_match", kind: String = "icmp") = PingRow(1, "x", 0, rtt, kind, null, ctx)
    private fun srv(ip: String, country: String? = "Germany", city: String? = "Frankfurt am Main") =
        ServerRow(ip, ServerRow.ROLE_KNOWN, country, city, "range", "AS132203", null, 0, 0, null, null, 0, null, null, null, null)

    @Test fun fallbackOrderIsPassiveOwnRangeCity() {
        val passive = p(80.0, "in_match_passive", "probe"); val own = p(100.0)
        assertEquals(LivePing.Shown(80.0, Source.PASSIVE), LivePing.choose(true, passive, own, 110.0, 120.0))
        assertEquals(LivePing.Shown(100.0, Source.LAST_BEFORE_MATCH), LivePing.choose(true, null, own, 110.0, 120.0))
        assertEquals(LivePing.Shown(110.0, Source.SAME_RANGE), LivePing.choose(true, null, null, 110.0, 120.0))
        assertEquals(LivePing.Shown(120.0, Source.SAME_CITY), LivePing.choose(true, null, null, null, 120.0))
        assertEquals(LivePing.Shown(null, Source.NONE), LivePing.choose(true, null, null, null, null))
        // lost pings (null rtt) never count as a value
        assertEquals(Source.SAME_RANGE, LivePing.choose(true, p(null, "in_match_passive", "probe"), p(null), 110.0, null).source)
        // out of a match the neighbours are never used
        assertEquals(Source.NONE, LivePing.choose(false, null, null, 110.0, 120.0).source)
        assertEquals("پینگ خود بازی", Source.PASSIVE.label)
        assertEquals("آخرین پینگ قبل از بازی", Source.LAST_BEFORE_MATCH.label)
        assertEquals("پینگ بازهٔ همین سرور", Source.SAME_RANGE.label)
        assertEquals("پینگ شهر", Source.SAME_CITY.label)
    }

    @Test fun recentMedianPrefersLast30MinThen3h() {
        val s = listOf(Sample("a", start - 5 * min, 100.0), Sample("b", start - 10 * min, 110.0), Sample("a", start - 20 * min, 300.0),
            Sample("c", start - 2 * 60 * min, 50.0))
        assertEquals(110.0, LivePing.recentMedian(s, start, now)!!, 0.0)   // only the 30-min ones
        assertEquals(50.0, LivePing.recentMedian(listOf(Sample("c", start - 2 * 60 * min, 50.0)), start, now)!!, 0.0)
        assertNull(LivePing.recentMedian(listOf(Sample("c", start - 4 * 60 * min, 50.0)), start, now))
        // latest 5 only
        val many = (1..8).map { Sample("a", start - it * min, if (it <= 5) 100.0 else 900.0) }
        assertEquals(100.0, LivePing.recentMedian(many, start, now)!!, 0.0)
    }

    @Test fun peersBySlash24GeoRangeAndCity() {
        val servers = listOf(srv("43.131.16.59"), srv("43.131.16.60"), srv("43.131.45.14"), srv("43.157.58.79"),
            srv("98.98.97.26", "United States", "Chicago"), srv("1.2.3.4", null, null))
        assertEquals(listOf("43.131.16.60"), LivePing.slash24Peers("43.131.16.59", servers))
        val gr = GeoRanges.parse("43.131.0.0/16\tGermany\tFrankfurt am Main\tAS132203\n98.98.97.0/24\tUnited States\tChicago\tAS21859")
        assertEquals(listOf("43.131.16.59", "43.131.16.60", "43.131.45.14"), LivePing.geoRangePeers("43.131.99.1", gr.rangeOf("43.131.99.1"), servers))
        assertTrue(LivePing.geoRangePeers("8.8.8.8", gr.rangeOf("8.8.8.8"), servers).isEmpty())
        assertEquals("Frankfurt am Main", gr.lookup("43.131.99.1")!!.city)   // lookup unchanged
        assertEquals(listOf("43.131.16.60", "43.131.45.14", "43.157.58.79"), LivePing.cityPeers(srv("43.131.16.59"), servers))
        assertTrue(LivePing.cityPeers(srv("5.5.5.5", null, null), servers).isEmpty())
    }

    @Test fun neighboursRangeBeforeCity() {
        val servers = listOf(srv("43.131.16.60"), srv("43.131.45.14"), srv("43.157.58.79"), srv("43.131.16.59"))
        val target = srv("43.131.16.59")
        val gr = GeoRanges.parse("43.131.0.0/16\tGermany\tFrankfurt am Main\tAS132203")
        val data = mutableMapOf<String, List<Sample>>()
        val get = { ip: String, since: Long -> data[ip].orEmpty().filter { it.tsMs >= since } }
        fun run() = LivePing.neighbours(target.ip, target, servers, gr.rangeOf(target.ip), start, now, get)
        assertEquals(null to null, run())
        data["43.157.58.79"] = listOf(Sample("43.157.58.79", start - min, 140.0))
        assertEquals(null to 140.0, run())                          // only same city
        data["43.131.45.14"] = listOf(Sample("43.131.45.14", start - min, 120.0))
        assertEquals(120.0 to null, run())                          // geo range beats city
        data["43.131.16.60"] = listOf(Sample("43.131.16.60", start - 2 * min, 90.0), Sample("43.131.16.60", start - 3 * min, 94.0))
        assertEquals(92.0 to null, run())                           // /24 beats geo range
        // the target's own (missing) samples never matter; samples after 'now' are ignored
        data["43.131.16.60"] = listOf(Sample("43.131.16.60", now + min, 10.0))
        assertEquals(120.0 to null, run())
    }

    @Test fun notificationShowsNewLabelsInPersianDigits() {
        val strip = { t: String -> t.filter { it != '\u200F' && it != '\u2066' && it != '\u2069' } }
        fun line(s: LivePing.Shown) = strip(NotifText.expanded(NotifText.Live("🇩🇪", "فرانکفورت", "43.131.16.59", 7913, false, s, 1, 1)).text).split("\n")[2]
        assertEquals("پینگ ۹۲ ms (پینگ بازهٔ همین سرور)", line(LivePing.Shown(92.0, Source.SAME_RANGE)))
        assertEquals("پینگ ۱۴۰ ms (پینگ شهر)", line(LivePing.Shown(140.4, Source.SAME_CITY)))
        assertEquals("پینگ —", line(LivePing.Shown(null, Source.NONE)))
    }

    // ------------------------------------------------------------------ widgets: refresh arrow only

    private fun srcRoot() = listOf(File("src/main"), File("app/src/main")).first { it.exists() }
    private fun code(f: File) = f.readLines().filterNot { val t = it.trim(); t.startsWith("//") || t.startsWith("*") || t.startsWith("/*") }.joinToString("\n")

    @Test fun noPeriodicWidgetUpdate() {
        val infos = File(srcRoot(), "res/xml").listFiles()!!.filter { "appwidget-provider" in it.readText() }
        assertEquals(2, infos.size)
        for (f in infos) {
            val m = Regex("""updatePeriodMillis="(\d+)"""").find(f.readText())
            assertEquals("${f.name}: updatePeriodMillis must be 0", "0", m?.groupValues?.get(1) ?: "0")
        }
        // no periodic work, alarm or job anywhere in the app
        val banned = listOf("AlarmManager", "setRepeating", "setInexactRepeating", "WorkManager", "PeriodicWorkRequest", "JobScheduler", "JobInfo")
        val hits = srcRoot().walk().filter { it.isFile && it.extension in setOf("kt", "java", "xml") }
            .flatMap { f -> banned.filter { it in code(f) }.map { "${f.name}: $it" } }.toList()
        assertTrue(hits.toString(), hits.isEmpty())
        val manifest = File(srcRoot(), "AndroidManifest.xml").readText()
        assertFalse("BOOT_COMPLETED" in manifest)
        assertFalse("SCHEDULE_EXACT_ALARM" in manifest)
        // the system's widget update only redraws; the only ping from a widget is the refresh arrow
        val w = code(File(srcRoot(), "java/com/aksell/codradar/widget/Widgets.kt"))
        val onUpdate = w.substringAfter("override fun onUpdate(").substringBefore("override fun ")
        assertFalse("pingAndRefresh" in onUpdate)
        val calls = Regex("pingAndRefresh\\(").findAll(w).count()
        assertEquals("pingAndRefresh: its definition + the ACTION_REFRESH receiver only", 2, calls)
        val onReceive = w.substringAfter("override fun onReceive(").substringBefore("\n    }")
        assertTrue("Widgets.ACTION_REFRESH) Widgets.pingAndRefresh" in onReceive)
        assertFalse("prepare(" in w)
    }
}
