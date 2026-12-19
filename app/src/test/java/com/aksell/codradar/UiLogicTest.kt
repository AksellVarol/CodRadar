package com.aksell.codradar

import com.aksell.codradar.db.DisconnectRow
import com.aksell.codradar.db.MatchRow
import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.ui.Fa
import com.aksell.codradar.ui.Places
import com.aksell.codradar.ui.ScreenLogic
import com.aksell.codradar.widget.WidgetLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class UiLogicTest {
    private val tehran = ZoneId.of("Asia/Tehran")
    private val t0 = 1_797_434_460_000L // 2026-12-16 18:51 Tehran

    @Test fun persianDigits() {
        assertEquals("۱۸:۱۰", Fa.digits("18:10"))
        assertEquals("۱۲۲", Fa.num(122))
        assertEquals("۶۸", Fa.ms(67.6))
        assertEquals("۶:۱۲", Fa.duration(372_000))
        assertEquals("۱:۰۲:۰۵", Fa.duration(3_725_000))
    }

    @Test fun jalaliDates() {
        assertEquals(Fa.JDate(1405, 9, 26), Fa.jalali(LocalDate.of(2026, 12, 17)))
        assertEquals(Fa.JDate(1405, 1, 1), Fa.jalali(LocalDate.of(2026, 3, 21)))
        assertEquals(Fa.JDate(1403, 12, 30), Fa.jalali(LocalDate.of(2025, 3, 20)))  // 1403 is a leap year
        assertEquals(Fa.JDate(1399, 10, 11), Fa.jalali(LocalDate.of(2020, 12, 31)))
        assertEquals("۲۶ آذر", Fa.dayMonth(LocalDate.of(2026, 12, 17)))
        assertEquals("پنجشنبه", Fa.weekday(LocalDate.of(2026, 12, 17)))
    }

    @Test fun dayHeaders() {
        val now = t0 + 24 * 3600_000L // 2026-12-17
        assertEquals("امروز · ۲۶ آذر", Fa.dayHeader(now, now, tehran))
        assertEquals("دیروز · ۲۵ آذر", Fa.dayHeader(t0, now, tehran))
        assertEquals("سه‌شنبه · ۲۴ آذر", Fa.dayHeader(t0 - 24 * 3600_000L, now, tehran))
        assertEquals("۱۸:۵۱", Fa.hm(t0, tehran))
    }

    @Test fun places() {
        assertEquals("فرانکفورت", Places.city("Frankfurt am Main", "Germany"))
        assertEquals("سائوپائولو", Places.city("São Paulo", "Brazil"))
        assertEquals("Atlantis", Places.city("Atlantis", "X"))
        assertEquals("آلمان", Places.city(null, "Germany"))
        assertEquals("؟", Places.city(null, null))
        assertEquals("\uD83C\uDDEC\uD83C\uDDE7", Places.flag("United Kingdom"))
        assertEquals("\uD83C\uDFF3\uFE0F", Places.flag("Nowhere"))
    }

    private fun srv(ip: String, city: String, role: String, count: Int, ping: Double?, now: Long, firstMatch: Long? = null) =
        ServerRow(ip, role, "Germany", city, "exact", null, null, 0, 0, firstMatch, null, count, null, ping, if (ping != null) now else null, null)

    @Test fun cityGroups() {
        val now = t0
        val servers = listOf(
            srv("1.1.1.1", "Frankfurt am Main", "match", 4, 62.0, now, firstMatch = now - 1000),
            srv("1.1.1.2", "Frankfurt am Main", "match", 2, 58.0, now),
            srv("1.1.1.3", "Frankfurt am Main", "probe", 0, null, now),
            srv("2.2.2.2", "London", "match", 1, 75.0, now),
            srv("3.3.3.3", "Dubai", "known", 0, null, now),
            srv("3.3.3.4", "Dubai", "probe", 0, null, now),
            srv("4.4.4.4", "Tokyo", "known", 0, null, now))
        val (played, others) = ScreenLogic.cityGroups(servers, mapOf("1.1.1.1" to listOf(70.0, 71.0, 69.0), "1.1.1.2" to listOf(66.0, 100.0), "1.1.1.3" to listOf(5.0)), now)
        assertEquals(listOf("فرانکفورت", "لندن"), played.map { it.name })
        assertEquals(listOf("توکیو", "دبی"), others.map { it.name })
        val fra = played[0]
        assertEquals("probe-only server hidden", 6, fra.matchCount); assertEquals(2, fra.servers.size)
        assertEquals(58.0, fra.bestPing!!, 0.001); assertEquals("median of all samples", 70.0, fra.avgPing!!, 0.001)
        assertTrue(fra.isNew)
        assertEquals("۲ سرور · ۶ بازی", ScreenLogic.citySubtitle(fra))
        assertEquals("۱ سرور", ScreenLogic.citySubtitle(others[0]))
        assertNull(others[0].bestPing)
        val sum = ScreenLogic.summary(servers, 10)
        assertEquals("probe-only servers not counted", 5, sum.servers); assertEquals(4, sum.cities); assertEquals(10, sum.matches)
    }

    private fun match(status: String = "ended", end: Long? = t0 + 600_000) = MatchRow(1, "1.1.1.1", 7900, t0, end, t0 + 30_000,
        1_200_000, 3_700_000, 0, 0, 1, 0, 0, 0, "HIGH", status, null, "k")
    private fun disc(kind: String, ts: Long, gap: Long? = 5000) = DisconnectRow(0, 1, "1.1.1.1", ts, kind, gap, null, null)

    @Test fun historyTags() {
        assertEquals(ScreenLogic.Tag("سالم", ScreenLogic.Tone.OK), ScreenLogic.tag(match(), listOf(disc("lag_spike", t0 + 5000, 400))))
        assertEquals(ScreenLogic.Tag("قطعی ۱ · برگشت", ScreenLogic.Tone.WARN), ScreenLogic.tag(match(), listOf(disc("reconnect", t0 + 60_000))))
        assertEquals("قطعی ۳", ScreenLogic.tag(match(), (1..3).map { disc("reconnect", t0 + it * 60_000L) }).text)
        assertEquals(ScreenLogic.Tone.WARN, ScreenLogic.tag(match(), (1..3).map { disc("reconnect", t0 + it * 60_000L) }).tone)
        assertEquals(ScreenLogic.Tag("قطعی ۹", ScreenLogic.Tone.BAD), ScreenLogic.tag(match(), (1..9).map { disc("reconnect", t0 + it * 30_000L) }))
        assertEquals(ScreenLogic.Tag("قطع شد", ScreenLogic.Tone.BAD), ScreenLogic.tag(match(), listOf(disc("gap", t0 + 590_000))))
        assertEquals("در حال بازی", ScreenLogic.tag(match("active", null), emptyList()).text)
    }

    @Test fun historyPing() {
        assertEquals("—" to WidgetLogic.PingColor.GREY, ScreenLogic.pingSummary(emptyList()))
        assertEquals("۶۸" to WidgetLogic.PingColor.GREEN, ScreenLogic.pingSummary(listOf(67.0, 68.0, 69.0, 68.0, 68.0)))
        assertEquals("۶۰–۷۰", ScreenLogic.pingSummary(listOf(60.0, 62.0, 65.0, 66.0, 68.0, 70.0)).first)
        assertEquals(WidgetLogic.PingColor.YELLOW, ScreenLogic.pingSummary(listOf(100.0, 101.0)).second)
    }

    @Test fun liveStats() {
        val m = match()
        val s = ScreenLogic.liveStats(m, listOf(disc("reconnect", t0 + 1000, 40_000), disc("lag_spike", t0 + 2000, 500), disc("lag_spike", t0 + 3000, 600)), t0 + 999_999)
        assertEquals(1, s.drops); assertEquals(40, s.dropSeconds); assertEquals(2, s.lags); assertEquals(600_000, s.durationMs)
        assertEquals("قطعی · ۴۰ ثانیه", ScreenLogic.dropsLabel(s))
        val live = ScreenLogic.liveStats(match("active", null), emptyList(), t0 + 372_000)
        assertEquals(372_000, live.durationMs)
        assertEquals("قطعی", ScreenLogic.dropsLabel(live))
    }

    @Test fun historyByDay() {
        val now = t0 + 24 * 3600_000L
        val ms = listOf(match().copy(id = 1, startMs = t0), match().copy(id = 2, startMs = now - 1000), match().copy(id = 3, startMs = t0 + 3600_000))
        val secs = ScreenLogic.byDay(ms, now, tehran)
        assertEquals(listOf("امروز · ۲۶ آذر", "دیروز · ۲۵ آذر"), secs.map { it.header })
        assertEquals(listOf(3L, 1L), secs[1].matches.map { it.id })
    }
}
