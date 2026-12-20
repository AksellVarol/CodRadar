package com.aksell.codradar

import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.widget.Health
import com.aksell.codradar.widget.Health.Level
import com.aksell.codradar.widget.WidgetLogic
import com.aksell.codradar.widget.WidgetLogic.PingColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v0.1.5: widget connection-health score, levels, deltas and per-server delta reference. */
class V015Test {
    private val eps = 1e-9

    // ------------------------------------------------------------------ score

    @Test fun pingPenaltyRamp() {
        assertEquals(0.0, Health.pingPenalty(0.0), eps)
        assertEquals(0.0, Health.pingPenalty(60.0), eps)
        assertEquals(25.0, Health.pingPenalty(130.0), eps)
        assertEquals(50.0, Health.pingPenalty(200.0), eps)
        assertEquals(50.0, Health.pingPenalty(900.0), eps)
    }

    @Test fun jitterAndLossPenaltyRamps() {
        assertEquals(0.0, Health.jitterPenalty(0.0), eps)
        assertEquals(15.0, Health.jitterPenalty(25.0), eps)
        assertEquals(30.0, Health.jitterPenalty(50.0), eps)
        assertEquals(30.0, Health.jitterPenalty(120.0), eps)
        assertEquals(0.0, Health.lossPenalty(0.0), eps)
        assertEquals(8.0, Health.lossPenalty(2.0), eps)
        assertEquals(20.0, Health.lossPenalty(5.0), eps)
        assertEquals(20.0, Health.lossPenalty(100.0), eps)
    }

    @Test fun scoreCombinesAndClamps() {
        assertEquals(100, Health.score(40.0))
        assertEquals(100, Health.score(60.0, 0.0, 0.0))
        assertEquals(75, Health.score(130.0))                         // 100 - 25
        assertEquals(84, Health.score(104.0))                         // 100 - 15.71 -> 84.3
        assertEquals(65, Health.score(130.0, 50.0 / 3, 0.0))          // jitter 16.67 ms -> 10
        assertEquals(57, Health.score(130.0, 50.0 / 3, 2.0))          // loss 2 % -> 8
        assertEquals(0, Health.score(500.0, 100.0, 50.0))             // 100 - 50 - 30 - 20 = 0
        assertEquals(0, Health.score(Double.MAX_VALUE, 1e9, 1e9))
        assertEquals(100, Health.score(Health.Measure(30.0)))
    }

    @Test fun levels() {
        assertEquals(Level.GOOD, Health.level(100))
        assertEquals(Level.GOOD, Health.level(75))
        assertEquals(Level.MEDIUM, Health.level(74))
        assertEquals(Level.MEDIUM, Health.level(50))
        assertEquals(Level.BAD, Health.level(49))
        assertEquals(Level.BAD, Health.level(0))
        assertEquals("خوب", Level.GOOD.label); assertEquals("متوسط", Level.MEDIUM.label); assertEquals("ضعیف", Level.BAD.label)
        assertEquals(PingColor.GREEN, Level.GOOD.color)
        assertEquals(PingColor.YELLOW, Level.MEDIUM.color)
        assertEquals(PingColor.RED, Level.BAD.color)
    }

    // ------------------------------------------------------------------ measurements

    @Test fun nowMeasureFromOneRefreshRound() {
        assertNull("no reply -> no now", Health.measureOf(listOf(null)))
        assertNull(Health.measureOf(emptyList()))
        val one = Health.measureOf(listOf(111.0))!!
        assertEquals(111.0, one.pingMs, eps); assertEquals("one sample -> jitter 0", 0.0, one.jitterMs, eps); assertEquals(0.0, one.lossPct, eps)
        val many = Health.measureOf(listOf(100.0, null, 110.0, 104.0))!!
        assertEquals(104.0, many.pingMs, eps)
        assertEquals(8.0, many.jitterMs, eps)          // |110-100|, |104-110| -> (10 + 6) / 2
        assertEquals(25.0, many.lossPct, eps)
    }

    @Test fun lastMatchMeasureChain() {
        // the game's own probes: median ping, jitter from their variation
        val m = Health.matchMeasure(listOf(100.0, 120.0, 110.0), 90.0, 1.0) { error("neighbours not asked") }!!
        assertEquals(110.0, m.pingMs, eps); assertEquals(15.0, m.jitterMs, eps); assertEquals(1.0, m.lossPct, eps)
        // no probes -> last pre-match ping, jitter 0
        val pre = Health.matchMeasure(emptyList(), 90.0) { error("neighbours not asked") }!!
        assertEquals(90.0, pre.pingMs, eps); assertEquals(0.0, pre.jitterMs, eps)
        // neither -> v0.1.4 fallback chain (range / city)
        assertEquals(130.0, Health.matchMeasure(emptyList(), null) { 130.0 }!!.pingMs, eps)
        assertNull(Health.matchMeasure(emptyList(), null) { null })
    }

    @Test fun gapLoss() {
        assertEquals(0.0, Health.gapLossPct(emptyList(), 60_000), eps)
        assertEquals(0.0, Health.gapLossPct(listOf(5_000), 0), eps)
        assertEquals(5.0, Health.gapLossPct(listOf(1_000, 2_000), 60_000), eps)
        assertEquals(100.0, Health.gapLossPct(listOf(90_000), 60_000), eps)
    }

    // ------------------------------------------------------------------ deltas

    @Test fun healthDeltaSignAndColour() {
        assertEquals(11, Health.delta(82, 71))
        assertEquals(-13, Health.delta(58, 71))
        assertEquals(0, Health.delta(70, 70))
        assertNull("no previous match", Health.delta(82, null))
        assertNull(Health.delta(null, 70))
        assertEquals(PingColor.GREEN, Health.healthDeltaColor(11))
        assertEquals(PingColor.RED, Health.healthDeltaColor(-13))
        assertEquals(PingColor.GREY, Health.healthDeltaColor(0))
        assertEquals(PingColor.GREY, Health.healthDeltaColor(null))
        assertEquals("+۱۱", Health.signed(11))
        assertEquals("\u2212۱۳", Health.signed(-13))
        assertEquals("۰", Health.signed(0))
        assertEquals("—", Health.signed(null))
    }

    @Test fun pingDeltaSignAndColour() {
        assertEquals(-19, Health.pingDelta(111.0, 130.0))
        assertEquals(8, Health.pingDelta(112.4, 104.0))
        assertEquals(0, Health.pingDelta(100.4, 99.6))
        assertNull(Health.pingDelta(null, 100.0))
        assertNull(Health.pingDelta(100.0, null))
        assertEquals("lower ping is better", PingColor.GREEN, Health.pingDeltaColor(-19))
        assertEquals(PingColor.RED, Health.pingDeltaColor(8))
        assertEquals(PingColor.GREY, Health.pingDeltaColor(0))
        assertEquals(PingColor.GREY, Health.pingDeltaColor(null))
    }

    @Test fun perServerReferenceChoice() {
        assertEquals("probe median first", 110.0, Health.serverReference(listOf(100.0, 120.0, 110.0), 90.0)!!, eps)
        assertEquals(105.0, Health.serverReference(listOf(100.0, 110.0), null)!!, eps)
        assertEquals("else last pre-match ping", 90.0, Health.serverReference(emptyList(), 90.0)!!, eps)
        assertNull("else none", Health.serverReference(emptyList(), null))
    }

    private fun srv(ip: String, ping: Double?, at: Long?) =
        ServerRow(ip, "match", "Germany", "Frankfurt am Main", "exact", null, null, 0, 0, 0, at, 1, 7900, ping, at, null)

    @Test fun widgetRowsCarryTheirDelta() {
        val now = 10L * 24 * 3600 * 1000
        val rows = WidgetLogic.rows(listOf(srv("1.1.1.1", 111.0, now), srv("2.2.2.2", 112.0, now), srv("3.3.3.3", 151.0, now), srv("4.4.4.4", null, now)),
            now, refs = mapOf("1.1.1.1" to 130.0, "2.2.2.2" to 104.0, "4.4.4.4" to 80.0))
        val by = rows.associateBy { it.ip }
        assertEquals("\u2212۱۹", by["1.1.1.1"]!!.deltaText); assertEquals(PingColor.GREEN, by["1.1.1.1"]!!.deltaColor)
        assertEquals("+۸", by["2.2.2.2"]!!.deltaText); assertEquals(PingColor.RED, by["2.2.2.2"]!!.deltaColor)
        assertEquals("no reference -> dash", "—", by["3.3.3.3"]!!.deltaText); assertEquals(PingColor.GREY, by["3.3.3.3"]!!.deltaColor)
        assertEquals("no current ping -> dash", "—", by["4.4.4.4"]!!.deltaText)
        // the old constructor (no delta) still works
        assertEquals("—", WidgetLogic.Row("x", "", "", null, "—", PingColor.GREY, false, false, 1, "").deltaText)
    }

    // ------------------------------------------------------------------ hero

    @Test fun heroBetterWorseSameAndEmpty() {
        val good = Health.hero(Health.Measure(104.0), 73, true, 111.0, 130.0, "فرانکفورت")
        assertEquals(84, good.score); assertEquals("۸۴", good.scoreText); assertEquals(Level.GOOD, good.level)
        assertEquals(PingColor.GREEN, good.color)
        assertEquals("+۱۱", good.deltaText); assertEquals(PingColor.GREEN, good.deltaColor)
        assertEquals("۱۱۱", good.serverPingText); assertEquals("\u2212۱۹", good.serverDeltaText); assertEquals(PingColor.GREEN, good.serverColor)
        assertEquals("فرانکفورت", good.serverPlace)

        val worse = Health.hero(Health.Measure(184.0), 71, true, 184.0, 130.0, "فرانکفورت")
        assertEquals(56, worse.score); assertEquals(Level.MEDIUM, worse.level); assertEquals(PingColor.YELLOW, worse.color)
        assertEquals("\u2212۱۵", worse.deltaText); assertEquals(PingColor.RED, worse.deltaColor)
        assertEquals("+۵۴", worse.serverDeltaText); assertEquals(PingColor.RED, worse.serverColor)

        val same = Health.hero(Health.Measure(130.0), 75, true, 130.0, 130.0, null)
        assertEquals("۰", same.deltaText); assertEquals(PingColor.GREY, same.deltaColor)

        val noLast = Health.hero(Health.Measure(130.0), null, true, 130.0, null, "لندن")
        assertEquals("—", noLast.deltaText); assertEquals(PingColor.GREY, noLast.deltaColor)
        assertEquals("—", noLast.serverDeltaText)
        assertEquals("no delta: ping keeps its own colour", PingColor.RED, noLast.serverColor)

        val noNow = Health.hero(null, 70, true, null, 130.0, "لندن")
        assertNull(noNow.score); assertEquals("—", noNow.scoreText); assertNull(noNow.level); assertEquals(PingColor.GREY, noNow.color)
        assertEquals("—", noNow.deltaText)

        val noMatch = Health.hero(null, null, false, null, null, null)
        assertFalse(noMatch.hasMatch); assertEquals("—", noMatch.deltaText); assertEquals("", noMatch.serverPlace)
    }

    // ------------------------------------------------------------------ source scans

    private fun srcRoot() = listOf(File("src/main"), File("app/src/main")).first { it.exists() }
    private fun code(f: File) = f.readLines().filterNot { val t = it.trim(); t.startsWith("//") || t.startsWith("*") || t.startsWith("/*") }.joinToString("\n")

    @Test fun widgetsLayoutAndNoMetricBoxes() {
        val list = File(srcRoot(), "res/layout/widget_list.xml").readText()
        val compact = File(srcRoot(), "res/layout/widget_compact.xml").readText()
        for (x in listOf(list, compact)) {
            for (id in listOf("hero_score", "hero_level", "hero_delta", "hero_caption", "widget_refresh", "widget_time", "widget_toggle"))
                assertTrue(id, "@+id/$id" in x)
            assertFalse("no ping/jitter/loss boxes", "jitter" in x.lowercase())
        }
        assertTrue("@+id/widget_list" in list)
        assertTrue("@+id/row_delta" in File(srcRoot(), "res/layout/widget_row.xml").readText())
        val w = code(File(srcRoot(), "java/com/aksell/codradar/widget/Widgets.kt"))
        assertFalse("prepare(" in w)
        assertFalse("Widgets keep no timer", "scheduleAtFixedRate" in w || "Handler(" in w)
    }

    @Test fun lastMatchScoreStoredWhenAMatchEnds() {
        val eng = code(File(srcRoot(), "java/com/aksell/codradar/engine/Engine.kt"))
        val ended = eng.substringAfter("is ClassifierEvent.MatchEnded ->").substringBefore("is ClassifierEvent.ProbeSeen")
        assertTrue("Widgets.storeMatchScore(ctx, id)" in ended)
        val db = code(File(srcRoot(), "java/com/aksell/codradar/db/CodDb.kt"))
        assertTrue("DB schema unchanged (v3)", Regex("""const val VERSION = 3\b""").containsMatchIn(db))
    }
}
