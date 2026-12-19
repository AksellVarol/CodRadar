package com.aksell.codradar.capture

import com.aksell.codradar.ui.Fa
import com.aksell.codradar.ui.LivePing

/**
 * Text of the capture notification (pure, unit-tested). Collapsed: unchanged since v0.1.0.
 * Expanded (BigTextStyle): the current match server live, or that no match is running.
 */
object NotifText {
    const val TITLE = "CodRadar"
    const val COLLAPSED = "در حال ضبط ترافیک کالاف دیوتی"
    const val NO_MATCH = "مسابقه‌ای در جریان نیست"
    private const val LRI = "\u2066"
    private const val PDI = "\u2069"
    /** Right-to-left mark: makes each line an RTL paragraph even on an English-language phone. */
    const val RLM = "\u200F"

    /** A number with its Latin unit kept together, left-to-right, inside the RTL line. */
    private fun iso(s: String) = "$LRI$s$PDI"

    data class Live(
        val flag: String, val place: String, val ip: String, val port: Int, val detecting: Boolean,
        val ping: LivePing.Shown, val bytesOut: Long, val bytesIn: Long
    )

    data class Expanded(val title: String, val text: String)

    fun expanded(live: Live?): Expanded {
        if (live == null) return Expanded(COLLAPSED, RLM + NO_MATCH)
        val ping = live.ping.ms?.let { Fa.ms(it) + " ms" + RLM } ?: "—"
        val mark = live.ping.source.label.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: ""
        val lines = listOf(
            "${live.flag} ${live.place}${if (live.detecting) " · در حال تشخیص" else ""}",
            iso("${live.ip} : ${live.port}"),
            "پینگ $ping$mark",
            com.aksell.codradar.ui.ScreenLogic.dataLine(live.bytesOut, live.bytesIn)
        )
        return Expanded("سرور مسابقه", lines.joinToString("\n") { RLM + it })
    }
}
