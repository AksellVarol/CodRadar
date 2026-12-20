package com.aksell.codradar.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.aksell.codradar.R
import com.aksell.codradar.capture.CaptureService
import com.aksell.codradar.db.CodDb
import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.ping.PingScheduler
import com.aksell.codradar.ui.Fa
import com.aksell.codradar.ui.MainActivity
import java.time.ZoneId

/**
 * Home-screen widgets (approved design, widgets.html):
 *  - ServerListWidget (4x4): scrollable list of EVERY match server with its own ping,
 *    "جدید" badge for new servers, current match server highlighted;
 *  - CompactWidget (4x2, resizable): as many rows as its height holds, then a "+N" pill.
 *    Android 12+: one RemoteViews per row-count breakpoint (size map; the launcher picks the
 *    largest that fits). Older: the row count comes from the widget's reported max height.
 * Header: CodRadar · last ping time + refresh · capture switch.
 * A server detected as a new match server appears automatically: the engine calls [refresh].
 */
object Widgets {
    const val ACTION_REFRESH = "com.aksell.codradar.WIDGET_REFRESH"

    fun refresh(ctx: Context) {
        val mgr = AppWidgetManager.getInstance(ctx) ?: return
        val data = load(ctx)
        for (cls in listOf(ServerListWidget::class.java, CompactWidget::class.java)) {
            val ids = try { mgr.getAppWidgetIds(ComponentName(ctx, cls)) } catch (e: Exception) { IntArray(0) }
            if (ids.isEmpty()) continue
            val compact = cls == CompactWidget::class.java
            for (id in ids) mgr.updateAppWidget(id, if (compact) compactViews(ctx, mgr.getAppWidgetOptions(id), data) else views(ctx, id, false, data))
            if (!compact) {
                @Suppress("DEPRECATION")
                mgr.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
            }
        }
    }

    class Data(val rows: List<WidgetLogic.Row>, val lastPingAt: Long?)

    fun load(ctx: Context): Data {
        val db = CodDb.get(ctx)
        val now = System.currentTimeMillis()
        val servers = db.servers(ServerRow.ROLE_MATCH)
        val rows = WidgetLogic.rows(servers, now, db.activeMatch()?.serverIp)
        return Data(rows, servers.mapNotNull { it.lastPingAtMs }.maxOrNull())
    }

    private fun header(ctx: Context, rv: RemoteViews, data: Data) {
        rv.setTextViewText(R.id.widget_time, data.lastPingAt?.let { Fa.hm(it, ZoneId.systemDefault()) } ?: "—")
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        rv.setOnClickPendingIntent(R.id.widget_title, open)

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

    fun views(ctx: Context, widgetId: Int, compact: Boolean, data: Data = load(ctx)): RemoteViews {
        if (compact) return compactViewsFor(ctx, WidgetLogic.COMPACT_ROWS, data)
        val rv = RemoteViews(ctx.packageName, R.layout.widget_list)
        header(ctx, rv, data)
        val svc = Intent(ctx, WidgetRowsService::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        svc.data = Uri.parse(svc.toUri(Intent.URI_INTENT_SCHEME))
        @Suppress("DEPRECATION")
        rv.setRemoteAdapter(R.id.widget_list, svc)
        rv.setEmptyView(R.id.widget_list, R.id.widget_empty)
        rv.setPendingIntentTemplate(R.id.widget_list,
            PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        return rv
    }

    /** Compact widget that fills its height: a size map on Android 12+, else rows from the reported height. */
    fun compactViews(ctx: Context, options: Bundle?, data: Data = load(ctx)): RemoteViews {
        if (Build.VERSION.SDK_INT >= 31) {
            val map = LinkedHashMap<SizeF, RemoteViews>()
            for (n in 1..WidgetLogic.COMPACT_MAX_ROWS)
                map[SizeF(40f, WidgetLogic.compactHeightFor(n))] = compactViewsFor(ctx, n, data)
            return RemoteViews(map)
        }
        val h = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0) ?: 0
        val n = if (h > 0) WidgetLogic.compactRowsFor(h.toFloat()) else WidgetLogic.COMPACT_ROWS
        return compactViewsFor(ctx, n, data)
    }

    /** Compact widget with room for [capacity] rows. A full widget stretches its rows to the bottom edge. */
    fun compactViewsFor(ctx: Context, capacity: Int, data: Data = load(ctx)): RemoteViews {
        val rv = RemoteViews(ctx.packageName, R.layout.widget_compact)
        header(ctx, rv, data)
        val (top, more) = WidgetLogic.compact(data.rows, capacity)
        val fill = top.size >= capacity
        rv.removeAllViews(R.id.widget_rows)
        for (r in top) rv.addView(R.id.widget_rows, row(ctx, r, true, fill))
        rv.setViewVisibility(R.id.widget_more, if (more > 0) View.VISIBLE else View.GONE)
        rv.setTextViewText(R.id.widget_more, "+" + Fa.num(more))
        rv.setViewVisibility(R.id.widget_empty, if (top.isEmpty()) View.VISIBLE else View.GONE)
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        rv.setOnClickPendingIntent(R.id.widget_rows, open)
        return rv
    }

    /** "۶۸ms" with a smaller "ms". */
    fun pingSpan(r: WidgetLogic.Row): CharSequence {
        if (r.ping == null) return "—"
        val s = SpannableString(r.pingText + "ms")
        s.setSpan(RelativeSizeSpan(0.63f), r.pingText.length, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return s
    }

    fun row(ctx: Context, r: WidgetLogic.Row, compact: Boolean, fill: Boolean = false): RemoteViews {
        val layout = when { !compact -> R.layout.widget_row; fill -> R.layout.widget_row_compact_fill; else -> R.layout.widget_row_compact }
        val v = RemoteViews(ctx.packageName, layout)
        v.setTextViewText(R.id.row_flag, r.flag)
        v.setTextViewText(R.id.row_place, r.place)
        v.setViewVisibility(R.id.row_new, if (r.isNew) View.VISIBLE else View.GONE)
        v.setTextViewText(R.id.row_ip, r.ip)
        v.setTextViewText(R.id.row_plays, r.playsText)
        v.setTextViewText(R.id.row_ping, pingSpan(r))
        v.setTextColor(R.id.row_ping, r.color.widgetArgb)
        v.setInt(R.id.row_dot, "setColorFilter", r.color.widgetArgb)
        v.setInt(R.id.row_root, "setBackgroundResource", if (r.isCurrent) R.drawable.row_current else R.drawable.row_plain)
        return v
    }

    /**
     * The widget's refresh arrow only (v0.1.4: no periodic widget update of any kind,
     * updatePeriodMillis=0): one ping round unless a match is active, then redraw.
     */
    fun pingAndRefresh(ctx: Context, provider: AppWidgetProvider) {
        val pending = provider.goAsync()
        Thread {
            // no ping while a match session is open (the capture service's engine knows)
            try { PingScheduler.pingAllOnce(ctx, matchActive = { CaptureService.engine?.matchSessionOpen == true }) } catch (e: Throwable) { }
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

    /** Resized on the home screen: redraw so the compact widget's row count follows its height. */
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
            val v = Widgets.row(ctx, r, false)
            v.setOnClickFillInIntent(R.id.row_root, Intent())
            return v
        }
        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount() = 1
        override fun getItemId(position: Int) = rows.getOrNull(position)?.ip?.hashCode()?.toLong() ?: position.toLong()
        override fun hasStableIds() = true
    }
}
