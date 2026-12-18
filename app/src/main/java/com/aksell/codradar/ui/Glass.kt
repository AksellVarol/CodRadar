package com.aksell.codradar.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.aksell.codradar.R

/** Design tokens and view helpers for the approved glass design (mock/glass.css). */
object Glass {
    const val CANVAS = 0xFF05060A.toInt()
    const val INK = 0xFFF6F8FB.toInt()
    const val INK2 = 0xFF9AA3B2.toInt()
    const val INK3 = 0xFF8A93A3.toInt()
    const val MINT = 0xFF3EE6A8.toInt()
    const val AMBER = 0xFFFFB84D.toInt()
    const val ROSE = 0xFFFF6B81.toInt()
    const val GREY = 0xFF6B7280.toInt()
    const val MUTE = 0xFF5D6472.toInt()
    const val TIME = 0xFFD7DCE6.toInt()
    const val DIVIDER = 0x12FFFFFF

    private var regular: Typeface? = null
    private var bold: Typeface? = null

    fun font(ctx: Context, isBold: Boolean): Typeface {
        if (regular == null) {
            regular = try { ctx.resources.getFont(R.font.vazirmatn_regular) } catch (e: Exception) { Typeface.DEFAULT }
            bold = try { ctx.resources.getFont(R.font.vazirmatn_bold) } catch (e: Exception) { Typeface.DEFAULT_BOLD }
        }
        return if (isBold) bold!! else regular!!
    }

    fun dp(ctx: Context, v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()
    fun dpf(ctx: Context, v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics)

    /** .card: linear-gradient(180deg, rgba(255,255,255,.11), rgba(255,255,255,.043)), 1px rgba(255,255,255,.10), radius 28. */
    fun card(ctx: Context, radiusDp: Float = 28f) = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x1CFFFFFF, 0x0BFFFFFF)).apply {
        cornerRadius = dpf(ctx, radiusDp)
        setStroke(dp(ctx, 1f).coerceAtLeast(1), 0x1AFFFFFF)
    }

    /** .inset: rgba(255,255,255,.05), radius 18. */
    fun inset(ctx: Context) = GradientDrawable().apply { setColor(0x0DFFFFFF); cornerRadius = dpf(ctx, 18f) }

    fun pillBg(ctx: Context, tone: ScreenLogic.Tone): GradientDrawable {
        val (fill, stroke) = when (tone) {
            ScreenLogic.Tone.OK -> 0x243EE6A8 to 0x3D3EE6A8
            ScreenLogic.Tone.WARN -> 0x21FFB84D to 0x3DFFB84D
            ScreenLogic.Tone.BAD -> 0x21FF6B81 to 0x3DFF6B81
            ScreenLogic.Tone.NEUTRAL -> 0x14FFFFFF to 0x1AFFFFFF
        }
        return GradientDrawable().apply { setColor(fill); setStroke(dp(ctx, 1f).coerceAtLeast(1), stroke); cornerRadius = dpf(ctx, 999f) }
    }

    fun toneColor(tone: ScreenLogic.Tone) = when (tone) {
        ScreenLogic.Tone.OK -> MINT; ScreenLogic.Tone.WARN -> AMBER; ScreenLogic.Tone.BAD -> ROSE; ScreenLogic.Tone.NEUTRAL -> 0xFFCFD5E0.toInt()
    }

    fun text(ctx: Context, s: CharSequence, sp: Float, color: Int = INK, isBold: Boolean = false): TextView = TextView(ctx).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        typeface = font(ctx, isBold)
        includeFontPadding = false
    }

    /** Latin, left-to-right text inside RTL rows (IPs, ports). */
    fun ltr(ctx: Context, s: String, sp: Float, color: Int = INK3): TextView = text(ctx, s, sp, color).apply {
        textDirection = View.TEXT_DIRECTION_LTR
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        typeface = Typeface.DEFAULT
    }

    fun pill(ctx: Context, s: String, tone: ScreenLogic.Tone, sp: Float = 12f): TextView = text(ctx, s, sp, toneColor(tone)).apply {
        background = pillBg(ctx, tone)
        setPadding(dp(ctx, 10f), dp(ctx, 4f), dp(ctx, 10f), dp(ctx, 5f))
        gravity = Gravity.CENTER
        maxLines = 1
    }

    fun row(ctx: Context, gravity: Int = Gravity.CENTER_VERTICAL) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        this.gravity = gravity
    }

    fun column(ctx: Context) = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
        LinearLayout.LayoutParams(w, h, weight)

    fun wrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    fun divider(ctx: Context) = View(ctx).apply {
        setBackgroundColor(DIVIDER)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1f).coerceAtLeast(1))
    }

    fun pingColor(ms: Double?) = com.aksell.codradar.widget.WidgetLogic.pingColor(ms).argb
}

/**
 * Aurora background (NetWatch AuroraBackgroundView look): canvas #05060A with three soft
 * radial glows (violet top, azure right, mint bottom-left) as in .aur of glass.css.
 */
class AuroraView(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun glow(c: Canvas, fx: Float, fy: Float, color: Int, alpha: Float, stop: Float) {
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w * fx; val cy = h * fy
        val far = maxOf(Math.hypot(cx.toDouble(), cy.toDouble()), Math.hypot((w - cx).toDouble(), cy.toDouble()),
            Math.hypot(cx.toDouble(), (h - cy).toDouble()), Math.hypot((w - cx).toDouble(), (h - cy).toDouble())).toFloat()
        val r = (far * stop).coerceAtLeast(1f)
        val a = (alpha * 255).toInt()
        val inner = Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
        val mid = Color.argb(a / 2, Color.red(color), Color.green(color), Color.blue(color))
        p.shader = RadialGradient(cx, cy, r, intArrayOf(inner, mid, 0), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Glass.CANVAS)
        glow(c, 0.50f, 0.08f, 0xFF8B5CF6.toInt(), 0.38f, 0.46f)
        glow(c, 0.85f, 0.42f, 0xFF5B8CFF.toInt(), 0.30f, 0.40f)
        glow(c, 0.15f, 0.85f, 0xFF0FD6A0.toInt(), 0.20f, 0.38f)
    }
}

/** Ping sparkline: mint line with a fading fill; the highest spike is marked with a rose dot. */
class SparkView(ctx: Context) : View(ctx) {
    var values: List<Double> = emptyList()
        set(v) { field = v; invalidate() }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Glass.dpf(ctx, 2f); color = Glass.MINT; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Glass.ROSE }

    override fun onDraw(c: Canvas) {
        val v = values
        if (v.size < 2) return
        val w = width.toFloat(); val h = height.toFloat()
        val pad = Glass.dpf(context, 5f)
        val lo = v.minOrNull()!!; val hi = v.maxOrNull()!!
        val span = (hi - lo).coerceAtLeast(10.0)
        fun x(i: Int) = i * w / (v.size - 1)
        fun y(d: Double) = (h - pad - ((d - lo) / span * (h - 2 * pad))).toFloat()
        val path = Path()
        v.forEachIndexed { i, d -> if (i == 0) path.moveTo(x(i), y(d)) else path.lineTo(x(i), y(d)) }
        val area = Path(path).apply { lineTo(w, h); lineTo(0f, h); close() }
        fill.shader = LinearGradient(0f, 0f, 0f, h, 0x593EE6A8, 0x003EE6A8, Shader.TileMode.CLAMP)
        c.drawPath(area, fill)
        c.drawPath(path, line)
        val median = v.sorted()[v.size / 2]
        val iMax = v.indexOf(hi)
        if (hi > median * 1.3 && hi - median >= 15) c.drawCircle(x(iMax), y(hi), Glass.dpf(context, 3.5f), dot)
    }
}
