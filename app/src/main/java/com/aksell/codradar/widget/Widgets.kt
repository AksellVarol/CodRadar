package com.aksell.codradar.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.aksell.codradar.R
import com.aksell.codradar.db.CodDb
import com.aksell.codradar.debug.DebugActivity
import com.aksell.codradar.ping.PingScheduler

/**
 * Home-screen widgets (TEMPORARY layouts until Ali approves the design):
 *  - ServerListWidget (4x4): scrollable list of every match server with its ping;
 *  - CompactWidget (4x2): the same list in a smaller cell.
 * Both read the database through [WidgetLogic.rows]; a server detected as a new match
 * server appears automatically because the engine calls [Widgets.refresh].
 */
object Widgets {
    fun refresh(ctx: Context) {
        val mgr = AppWidgetManager.getInstance(ctx) ?: return
        for (cls in listOf(ServerListWidget::class.java, CompactWidget::class.java)) {
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, cls))
            if (ids.isEmpty()) continue
            for (id in ids) mgr.updateAppWidget(id, views(ctx, id, cls == CompactWidget::class.java))
            @Suppress("DEPRECATION")
            mgr.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
        }
    }

    fun views(ctx: Context, widgetId: Int, compact: Boolean): RemoteViews {
        val rv = RemoteViews(ctx.packageName, if (compact) R.layout.widget_compact else R.layout.widget_list)
        val svc = Intent(ctx, WidgetRowsService::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            .putExtra(WidgetRowsService.EXTRA_COMPACT, compact)
        svc.data = Uri.parse(svc.toUri(Intent.URI_INTENT_SCHEME))
        @Suppress("DEPRECATION")
        rv.setRemoteAdapter(R.id.widget_list, svc)
        rv.setEmptyView(R.id.widget_list, R.id.widget_empty)
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, DebugActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        rv.setOnClickPendingIntent(R.id.widget_title, open)
        val count = CodDb.get(ctx).servers(com.aksell.codradar.db.ServerRow.ROLE_MATCH).size
        rv.setTextViewText(R.id.widget_title, "CodRadar · $count")
        return rv
    }

    /** Periodic widget update (updatePeriodMillis): one ping round, then redraw. */
    fun onPeriodic(ctx: Context, provider: AppWidgetProvider) {
        val pending = provider.goAsync()
        Thread {
            try { PingScheduler.pingAllOnce(ctx) } catch (e: Throwable) { }
            finally { refresh(ctx); pending.finish() }
        }.start()
    }
}

open class ServerListWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        Widgets.refresh(context)
        Widgets.onPeriodic(context, this)
    }
}

class CompactWidget : ServerListWidget()

class WidgetRowsService : RemoteViewsService() {
    companion object { const val EXTRA_COMPACT = "compact" }

    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        Factory(applicationContext, intent.getBooleanExtra(EXTRA_COMPACT, false))

    private class Factory(val ctx: Context, val compact: Boolean) : RemoteViewsFactory {
        private var rows: List<WidgetLogic.Row> = emptyList()

        override fun onCreate() {}
        override fun onDataSetChanged() {
            rows = WidgetLogic.rows(CodDb.get(ctx).servers(), System.currentTimeMillis())
        }
        override fun onDestroy() {}
        override fun getCount() = rows.size
        override fun getViewAt(position: Int): RemoteViews {
            val r = rows.getOrNull(position) ?: return RemoteViews(ctx.packageName, R.layout.widget_row)
            val v = RemoteViews(ctx.packageName, R.layout.widget_row)
            v.setTextViewText(R.id.row_place, (if (r.isNew) "● NEW  " else "") + r.place)
            v.setTextViewText(R.id.row_ip, if (compact) "" else r.ip)
            v.setTextViewText(R.id.row_ping, r.pingText)
            v.setTextColor(R.id.row_ping, r.color.argb)
            v.setInt(R.id.row_dot, "setColorFilter", r.color.argb)
            return v
        }
        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount() = 1
        override fun getItemId(position: Int) = rows.getOrNull(position)?.ip?.hashCode()?.toLong() ?: position.toLong()
        override fun hasStableIds() = true
    }
}
