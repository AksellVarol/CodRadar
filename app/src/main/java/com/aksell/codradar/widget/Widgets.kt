package com.aksell.codradar.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.graphics.Typeface
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.aksell.codradar.R
import com.aksell.codradar.capture.CaptureService
import com.aksell.codradar.db.CodDb
import com.aksell.codradar.db.MatchRow
import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.engine.Bundled
import com.aksell.codradar.ping.PingScheduler
import com.aksell.codradar.ui.Fa
import com.aksell.codradar.ui.LivePing
import com.aksell.codradar.ui.MainActivity
import com.aksell.codradar.ui.Places
import java.time.ZoneId

/**
 * Home-screen widgets (v0.1.5 design approved by Ali 2026-12-20, mock2/widget_v015.png):
 *  - ServerListWidget (4x4): header · health hero (score %, level pill, delta vs the last match,
 *    caption) · scrollable list of EVERY match server with its ping and its ping delta vs that
 *    server's most recent match; "جدید" badge, current match server highlighted;
 *  - CompactWidget (4x2): header · health hero with one line for the last match's server
 *    ("پینگ ۱۱۱ms (−۱۹) · فرانکفورت").
 * Header: CodRadar · last ping time + refresh · capture switch.
 * Health (see [Health]): "now" = the latest refresh-arrow tap, measured to the last match's
 * server; "last match" = that match's in-match data, stored when it ends.
 * A server detected as a new match server appears automatically: the engine calls [refresh].
 */
object Widgets {
    const val ACTION_REFRESH = "com.aksell.codradar.WIDGET_REFRESH"

    private const val PREFS = "widget_health"
    private const val K_TAP_START = "tap_start"
    private const val K_TAP_END = "tap_end"
    private const val K_MATCH_ID = "last_match_id"
    private const val K_MATCH_SCORE = "last_match_score"
    private const val LRI = "\u2066"
    private const val PDI = "\u2069"
    private const val TXT2 = 0x8CEAF5EF.toInt()

    fun refresh(ctx: Context) {
        val mgr = AppWidgetManager.getInstance(ctx) ?: return
        val data = load(ctx)
        for (cls in listOf(ServerListWidget::class.java, CompactWidget::class.java)) {
            val ids = try { mgr.getAppWidgetIds(ComponentName(ctx, cls)) } catch (e: Exception) { IntArray(0) }
            if (ids.isEmpty()) continue
            val compact = cls == CompactWidget::class.java
            for (id in ids) mgr.updateAppWidget(id, if (compact) compactViews(ctx, data) else views(ctx, id, false, data))
            if (!compact) {
                @Suppress("DEPRECATION")
                mgr.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
            }
        }
    }

    class Data(val rows: List<WidgetLogic.Row>, val lastPingAt: Long?, val hero: Health.Hero)

    fun load(ctx: Context): Data {
        val db = CodDb.get(ctx)
        val now = System.currentTimeMillis()
        val servers = db.servers(ServerRow.ROLE_MATCH)
        val ended = db.matches().filter { it.status == "ended" }          // newest first
        // per-server reference: the server's most recent finished match
        val refs = HashMap<String, Double>()
        val seen = HashSet<String>()
        for (m in ended) if (seen.add(m.serverIp)) {
            try { Health.serverReference(db.matchRtts(m.id), db.lastOwnPingBefore(m.serverIp, m.startMs))?.let { refs[m.serverIp] = it } }
            catch (e: Exception) { }
        }
        val rows = WidgetLogic.rows(servers, now, db.activeMatch()?.serverIp, refs)
        val last = ended.firstOrNull()
        val hero = if (last == null) Health.hero(null, null, false, null, null, null) else {
            val nowM = nowMeasure(ctx, last.serverIp, last.endMs ?: last.startMs)
            val srv = servers.firstOrNull { it.ip == last.serverIp } ?: db.server(last.serverIp)
            val pingNow = nowM?.pingMs ?: rows.firstOrNull { it.ip == last.serverIp }?.ping
            Health.hero(nowM, matchScore(ctx, last), true, pingNow, refs[last.serverIp],
                Places.city(srv?.city ?: last.city, srv?.country ?: last.country, srv?.locSource ?: last.locSource))
        }
        return Data(rows, servers.mapNotNull { it.lastPingAtMs }.maxOrNull(), hero)
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * "Now": the samples the latest refresh-arrow round took of [ip]. Null when there was no tap
     * since [notBeforeMs] (the end of the last match: an older tap is not "now"), or no reply.
     */
    fun nowMeasure(ctx: Context, ip: String, notBeforeMs: Long = 0L): Health.Measure? {
        val p = prefs(ctx)
        val a = p.getLong(K_TAP_START, 0L); val b = p.getLong(K_TAP_END, 0L)
        if (a <= 0L || b < a || b < notBeforeMs) return null
        return Health.measureOf(CodDb.get(ctx).ownPingsBetween(ip, a, b))
    }

    /** Health score of a finished match from its own in-match data (null = no ping known for it). */
    fun computeMatchScore(ctx: Context, m: MatchRow): Int? {
        val db = CodDb.get(ctx)
        val dur = (m.endMs ?: m.confirmedMs ?: m.startMs) - m.startMs
        val loss = Health.gapLossPct(db.matchGapsMs(m.id), dur)
        val measure = Health.matchMeasure(db.matchRtts(m.id), db.lastOwnPingBefore(m.serverIp, m.startMs), loss) {
            // v0.1.4 fallback chain (same range, then same city), anchored at the match start
            try {
                val (range, city) = LivePing.neighbours(m.serverIp, db.server(m.serverIp), db.servers(),
                    Bundled.geoRanges(ctx).rangeOf(m.serverIp), m.startMs, m.startMs) { peer, since -> db.outOfMatchSamples(peer, since) }
                range ?: city
            } catch (e: Exception) { null }
        }
        return measure?.let { Health.score(it) }
    }

    /** Called when a match ends: keeps its score as "last match" for the widgets. */
    fun storeMatchScore(ctx: Context, matchId: Long) {
        try {
            val m = CodDb.get(ctx).match(matchId) ?: return
            val score = computeMatchScore(ctx, m)
            prefs(ctx).edit().putLong(K_MATCH_ID, matchId).putInt(K_MATCH_SCORE, score ?: -1).apply()
        } catch (e: Exception) { }
    }

    /** Stored score of [m], computed (and stored) when it is not the stored match (older matches). */
    private fun matchScore(ctx: Context, m: MatchRow): Int? {
        val p = prefs(ctx)
        if (p.getLong(K_MATCH_ID, -1L) == m.id) return p.getInt(K_MATCH_SCORE, -1).takeIf { it >= 0 }
        val s = computeMatchScore(ctx, m)
        p.edit().putLong(K_MATCH_ID, m.id).putInt(K_MATCH_SCORE, s ?: -1).apply()
        return s
    }

    private fun header(ctx: Context, rv: RemoteViews, data: Data) {
        rv.setTextViewText(R.id.widget_time, data.lastPingAt?.let { Fa.hm(it, ZoneId.systemDefault()) } ?: "—")
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        rv.setOnClickPendingIntent(R.id.widget_title, open)
        rv.setOnClickPendingIntent(R.id.hero, open)

        val refresh = PendingIntent.getBroadcast(ctx, 2,
            Intent(ctx, ServerListWidget::class.java).setAction(ACTION_REFRESH), PendingIntent.FLAG_IMMUTABLE)
        rv.setOnClickPendingIntent(R.id.widget_refresh, refresh)

        val on = CaptureService.running
        rv.setImageViewResource(R.id.widget_toggle, if (on) R.drawable.toggle_on else R.drawable.toggle_off)
        // v0.1.2 (#6): never call VpnService.prepare() here. prepare() on an app that already has VPN
        // consent makes it the active VPN and tears down any other VPN; widget redraws (and the app
        // start, which redraws widgets) were disconnecting Ali's other VPN. Start goes through the app.
        val toggle = if (on)
            PendingIntent.getService(ctx, 3, Intent(ctx, CaptureService::class.java).setAction(CaptureService.ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        else PendingIntent.getActivity(ctx, 4, Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_START_CAPTURE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        rv.setOnClickPendingIntent(R.id.widget_toggle, toggle)
    }

    /** Health hero of both widgets. */
    private fun hero(rv: RemoteViews, h: Health.Hero, compact: Boolean) {
        rv.setTextViewText(R.id.hero_score, scoreSpan(h))
        rv.setTextColor(R.id.hero_score, h.color.widgetArgb)
        val lv = h.level
        if (lv == null) rv.setViewVisibility(R.id.hero_level, View.GONE) else {
            rv.setViewVisibility(R.id.hero_level, View.VISIBLE)
            rv.setTextViewText(R.id.hero_level, lv.label)
            rv.setTextColor(R.id.hero_level, lv.color.widgetArgb)
            rv.setInt(R.id.hero_level, "setBackgroundResource", when (lv) {
                Health.Level.GOOD -> R.drawable.pill_ok; Health.Level.MEDIUM -> R.drawable.pill_warn; Health.Level.BAD -> R.drawable.pill_bad })
        }
        rv.setTextViewText(R.id.hero_delta, deltaSpan(h))
        rv.setTextColor(R.id.hero_delta, h.deltaColor.widgetArgb)
        val caption: CharSequence = when {
            !h.hasMatch -> NO_MATCH
            compact -> serverLine(h)
            h.score == null -> TAP_HINT
            else -> CAPTION
        }
        rv.setTextViewText(R.id.hero_caption, caption)
    }

    const val CAPTION = "سلامت اتصال برای کالاف"
    const val NO_MATCH = "هنوز بازی‌ای ثبت نشده"
    const val TAP_HINT = "برای اندازه‌گیری، دکمهٔ تازه‌سازی را بزنید"

    /** "۸۲ ٪" with a small grey percent sign, or "—". */
    fun scoreSpan(h: Health.Hero): CharSequence {
        if (h.score == null) return "—"
        val s = SpannableString(h.scoreText + "\u2009٪")
        s.setSpan(RelativeSizeSpan(0.4f), h.scoreText.length, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        s.setSpan(ForegroundColorSpan(TXT2), h.scoreText.length, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return s
    }

    /** "+۱۱ نسبت به آخرین بازی" (bold number, isolated so its sign stays in front). */
    fun deltaSpan(h: Health.Hero): CharSequence {
        val b = SpannableStringBuilder()
        val num = LRI + h.deltaText + PDI
        b.append(num)
        b.setSpan(StyleSpan(Typeface.BOLD), 0, num.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        b.setSpan(RelativeSizeSpan(1.15f), 0, num.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        b.append(" نسبت به آخرین بازی")
        return b
    }

    /** Small widget: "پینگ ۱۱۱ms (−۱۹) · فرانکفورت" for the last match's server. */
    fun serverLine(h: Health.Hero): CharSequence {
        val b = SpannableStringBuilder("پینگ ")
        val c = h.serverColor.widgetArgb
        val ping = LRI + (if (h.serverPingText == "—") "—" else h.serverPingText + "ms") + PDI
        var a = b.length; b.append(ping)
        b.setSpan(StyleSpan(Typeface.BOLD), a, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        b.setSpan(ForegroundColorSpan(c), a, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (h.serverDeltaText != "—") {
            b.append(" "); a = b.length
            b.append(LRI + "(" + h.serverDeltaText + ")" + PDI)
            b.setSpan(ForegroundColorSpan(c), a, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (h.serverPlace.isNotEmpty()) b.append(" · ").append(h.serverPlace)
        return b
    }

    fun views(ctx: Context, widgetId: Int, compact: Boolean, data: Data = load(ctx)): RemoteViews {
        if (compact) return compactViews(ctx, data)
        val rv = RemoteViews(ctx.packageName, R.layout.widget_list)
        header(ctx, rv, data)
        hero(rv, data.hero, false)
        val svc = Intent(ctx, WidgetRowsService::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        svc.data = Uri.parse(svc.toUri(Intent.URI_INTENT_SCHEME))
        @Suppress("DEPRECATION")
        rv.setRemoteAdapter(R.id.widget_list, svc)
        rv.setEmptyView(R.id.widget_list, R.id.widget_empty)
        rv.setPendingIntentTemplate(R.id.widget_list,
            PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        return rv
    }

    /** Compact widget (v0.1.5): header and the health hero with the last match server's line. */
    fun compactViews(ctx: Context, data: Data = load(ctx)): RemoteViews {
        val rv = RemoteViews(ctx.packageName, R.layout.widget_compact)
        header(ctx, rv, data)
        hero(rv, data.hero, true)
        return rv
    }

    /** "۶۸ms" with a smaller "ms". */
    fun pingSpan(r: WidgetLogic.Row): CharSequence {
        if (r.ping == null) return "—"
        val s = SpannableString(r.pingText + "ms")
        s.setSpan(RelativeSizeSpan(0.63f), r.pingText.length, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return s
    }

    fun row(ctx: Context, r: WidgetLogic.Row): RemoteViews {
        val v = RemoteViews(ctx.packageName, R.layout.widget_row)
        v.setTextViewText(R.id.row_flag, r.flag)
        v.setTextViewText(R.id.row_place, r.place)
        v.setViewVisibility(R.id.row_new, if (r.isNew) View.VISIBLE else View.GONE)
        v.setTextViewText(R.id.row_ip, r.ip)
        v.setTextViewText(R.id.row_plays, r.playsText)
        v.setTextViewText(R.id.row_delta, r.deltaText)
        v.setTextColor(R.id.row_delta, r.deltaColor.widgetArgb)
        v.setTextViewText(R.id.row_ping, pingSpan(r))
        v.setTextColor(R.id.row_ping, r.color.widgetArgb)
        v.setInt(R.id.row_dot, "setColorFilter", r.color.widgetArgb)
        v.setInt(R.id.row_root, "setBackgroundResource", if (r.isCurrent) R.drawable.row_current else R.drawable.row_plain)
        return v
    }

    /**
     * The widget's refresh arrow only (v0.1.4: no periodic widget update of any kind,
     * updatePeriodMillis=0): one ping round unless a match is active, then redraw.
     * v0.1.5: the round's time window is kept; its samples are the health "now".
     */
    fun pingAndRefresh(ctx: Context, provider: AppWidgetProvider) {
        val pending = provider.goAsync()
        Thread {
            // no ping while a match session is open (the capture service's engine knows)
            try {
                val start = System.currentTimeMillis()
                val r = PingScheduler.pingAllOnce(ctx, matchActive = { CaptureService.engine?.matchSessionOpen == true })
                if (r.sent > 0) prefs(ctx).edit().putLong(K_TAP_START, start).putLong(K_TAP_END, System.currentTimeMillis()).apply()
            } catch (e: Throwable) { }
            finally { try { refresh(ctx) } finally { pending.finish() } }
        }.start()
    }
}

open class ServerListWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        // system update (widget placed, reboot): redraw only. v0.1.4: no ping here and no timer;
        // pinging from the widget happens only when the refresh arrow is tapped.
        Widgets.refresh(context)
    }

    /** Resized on the home screen: redraw. */
    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        Widgets.refresh(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Widgets.ACTION_REFRESH) Widgets.pingAndRefresh(context, this)
        else super.onReceive(context, intent)
    }
}

class CompactWidget : ServerListWidget()

class WidgetRowsService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = Factory(applicationContext)

    private class Factory(val ctx: Context) : RemoteViewsFactory {
        private var rows: List<WidgetLogic.Row> = emptyList()

        override fun onCreate() {}
        override fun onDataSetChanged() { rows = Widgets.load(ctx).rows }
        override fun onDestroy() {}
        override fun getCount() = rows.size
        override fun getViewAt(position: Int): RemoteViews {
            val r = rows.getOrNull(position) ?: return RemoteViews(ctx.packageName, R.layout.widget_row)
            val v = Widgets.row(ctx, r)
            v.setOnClickFillInIntent(R.id.row_root, Intent())
            return v
        }
        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount() = 1
        override fun getItemId(position: Int) = rows.getOrNull(position)?.ip?.hashCode()?.toLong() ?: position.toLong()
        override fun hasStableIds() = true
    }
}
