package com.aksell.codradar.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Persian text helpers: Persian digits, Jalali (Solar Hijri) dates, times and durations. Pure Kotlin. */
object Fa {
    private const val DIGITS = "۰۱۲۳۴۵۶۷۸۹"

    val MONTHS = arrayOf("فروردین", "اردیبهشت", "خرداد", "تیر", "مرداد", "شهریور",
        "مهر", "آبان", "آذر", "دی", "بهمن", "اسفند")

    /** java.time DayOfWeek.value (1 = Monday .. 7 = Sunday) -> Persian name. */
    private val WEEKDAYS = mapOf(1 to "دوشنبه", 2 to "سه‌شنبه", 3 to "چهارشنبه", 4 to "پنجشنبه",
        5 to "جمعه", 6 to "شنبه", 7 to "یکشنبه")

    /** Latin digits -> Persian digits (everything else unchanged). */
    fun digits(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) sb.append(if (c in '0'..'9') DIGITS[c - '0'] else c)
        return sb.toString()
    }

    fun num(n: Long) = digits(n.toString())
    fun num(n: Int) = digits(n.toString())

    data class JDate(val year: Int, val month: Int, val day: Int)

    /** Gregorian -> Jalali (algorithm of jalaali-js / Kazimierz Borkowski). */
    fun toJalali(gy: Int, gm: Int, gd: Int): JDate {
        val gdm = intArrayOf(0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334)
        val gy2 = if (gm > 2) gy + 1 else gy
        var days = 355666 + 365 * gy + (gy2 + 3) / 4 - (gy2 + 99) / 100 + (gy2 + 399) / 400 + gd + gdm[gm - 1]
        var jy = -1595 + 33 * (days / 12053)
        days %= 12053
        jy += 4 * (days / 1461)
        days %= 1461
        if (days > 365) {
            jy += (days - 1) / 365
            days = (days - 1) % 365
        }
        val jm: Int
        val jd: Int
        if (days < 186) { jm = 1 + days / 31; jd = 1 + days % 31 }
        else { jm = 7 + (days - 186) / 30; jd = 1 + (days - 186) % 30 }
        return JDate(jy, jm, jd)
    }

    fun jalali(d: LocalDate) = toJalali(d.year, d.monthValue, d.dayOfMonth)

    /** "۲۶ آذر" */
    fun dayMonth(d: LocalDate): String { val j = jalali(d); return "${num(j.day)} ${MONTHS[j.month - 1]}" }

    fun weekday(d: LocalDate): String = WEEKDAYS[d.dayOfWeek.value] ?: ""

    /** History day header: "امروز · ۲۶ آذر", "دیروز · ۲۵ آذر", else "سه‌شنبه · ۲۴ آذر" (+ year if not this Jalali year). */
    fun dayHeader(dayMs: Long, nowMs: Long, zone: ZoneId): String {
        val d = Instant.ofEpochMilli(dayMs).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val head = when (d) {
            today -> "امروز"
            today.minusDays(1) -> "دیروز"
            else -> weekday(d)
        }
        val j = jalali(d)
        val year = if (j.year != jalali(today).year) " ${num(j.year)}" else ""
        return "$head · ${dayMonth(d)}$year"
    }

    /** "۱۸:۱۰" */
    fun hm(ms: Long, zone: ZoneId): String {
        val t = Instant.ofEpochMilli(ms).atZone(zone)
        return digits(String.format(java.util.Locale.US, "%02d:%02d", t.hour, t.minute))
    }

    /** Duration as "۶:۱۲" (m:ss) or "۱:۰۲:۰۵" (h:mm:ss). */
    fun duration(ms: Long): String {
        val s = (ms.coerceAtLeast(0) / 1000)
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        val t = if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(java.util.Locale.US, "%d:%02d", m, sec)
        return digits(t)
    }

    /** Ping value as Persian digits, rounded: 67.6 -> "۶۸". */
    fun ms(v: Double): String = num(Math.round(v))

    /** Right-to-left mark: ends a Latin unit so the next Persian number stays in RTL order. */
    const val RLM = "\u200F"

    private fun unitOf(n: Long): Pair<Double, String> {
        val v = n.coerceAtLeast(0).toDouble()
        return when {
            v < 1024 -> 1.0 to "B"
            v < 1024 * 1024 -> 1024.0 to "KB"
            v < 1024.0 * 1024 * 1024 -> 1024.0 * 1024 to "MB"
            else -> 1024.0 * 1024 * 1024 to "GB"
        }
    }

    /** The number part of [n] in the unit chosen for [unitFrom] ("۷٫۹" for 7.9 MB). */
    fun bytesNumber(n: Long, unitFrom: Long = n): String {
        val (div, unit) = unitOf(unitFrom)
        val x = n.coerceAtLeast(0) / div
        val t = when (unit) {
            "B" -> x.toLong().toString()
            "KB" -> Math.round(x).toString()
            "MB" -> String.format(java.util.Locale.US, "%.1f", x)
            else -> String.format(java.util.Locale.US, "%.2f", x)
        }
        return digits(t).replace('.', '٫')
    }

    /** Data size with Persian digits: "۸۵۰ B", "۳۴۲ KB", "۳٫۷ MB", "۱٫۲۵ GB" (1024-based, like PCAPdroid). */
    fun bytes(n: Long): String = bytesNumber(n) + " " + unitOf(n).second + RLM
}
