package com.aksell.codradar.shots

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.SizeF
import android.util.TypedValue
import android.widget.FrameLayout
import android.widget.TextView
import com.aksell.codradar.engine.Bundled
import com.aksell.codradar.engine.GeoResolver
import com.aksell.codradar.widget.CompactWidget
import com.aksell.codradar.widget.ServerListWidget
import com.aksell.codradar.widget.Widgets

/**
 * CI-only widget preview host. Extras: kind = compact|list, w/h = widget size in dp.
 * Binds the real provider through AppWidgetHost (needs `appwidget grantbind`), sizes the host view
 * exactly, and lets the provider draw, so the screenshot is what a launcher shows at that size.
 */
class WidgetShotsActivity : Activity() {
    private lateinit var host: AppWidgetHost

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val kind = intent.getStringExtra("kind") ?: "compact"
        val wDp = intent.getIntExtra("w", 372)
        val hDp = intent.getIntExtra("h", 258)
        val px = { dp: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp.toFloat(), resources.displayMetrics).toInt() }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(root)
        window.statusBarColor = Color.BLACK

        Thread {
            try { Bundled.seed(this); GeoResolver.backfillNow(this) } catch (e: Throwable) { Log.w("CodRadar.shots", "seed/backfill", e) }
            Handler(Looper.getMainLooper()).post {
                host = AppWidgetHost(this, 4711)
                host.startListening()
                val mgr = AppWidgetManager.getInstance(this)
                val cn = ComponentName(this, if (kind == "list") ServerListWidget::class.java else CompactWidget::class.java)
                val id = host.allocateAppWidgetId()
                val ok = mgr.bindAppWidgetIdIfAllowed(id, cn)
                if (!ok) { root.addView(TextView(this).apply { text = "bind failed"; setTextColor(Color.RED) }); return@post }
                val info = mgr.getAppWidgetInfo(id)
                val view = host.createView(applicationContext, id, info)
                view.setPadding(0, 0, 0, 0)
                root.addView(view, FrameLayout.LayoutParams(px(wDp), px(hDp)).apply { leftMargin = px(20); topMargin = px(60) })
                val opts = Bundle().apply {
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, wDp); putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, wDp)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, hDp); putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, hDp)
                }
                if (android.os.Build.VERSION.SDK_INT >= 31) view.updateAppWidgetSize(opts, listOf(SizeF(wDp.toFloat(), hDp.toFloat())))
                else mgr.updateAppWidgetOptions(id, opts)
                Thread { Widgets.refresh(this) }.start()
                // The emulator cannot ping game servers, so the provider's own ping round marks them lost.
                // Put Ali's real last pings back afterwards so the preview shows ping colours.
                val demo = intent.getStringExtra("pings").orEmpty()
                if (demo.isNotEmpty()) Handler(Looper.getMainLooper()).postDelayed({
                    Thread {
                        val db = com.aksell.codradar.db.CodDb.get(this)
                        val now = System.currentTimeMillis()
                        for (kv in demo.split(',')) {
                            val ip = kv.substringBefore(':'); val ms = kv.substringAfter(':').toDoubleOrNull() ?: continue
                            db.writableDatabase.execSQL("UPDATE servers SET last_ping_ms=?, last_ping_at=? WHERE ip=?", arrayOf<Any>(ms, now, ip))
                        }
                        Widgets.refresh(this)
                    }.start()
                }, 5000)
                Log.i("CodRadar.shots", "bound $kind id=$id ${wDp}x$hDp")
            }
        }.start()
    }

    override fun onDestroy() {
        if (::host.isInitialized) host.stopListening()
        super.onDestroy()
    }
}
