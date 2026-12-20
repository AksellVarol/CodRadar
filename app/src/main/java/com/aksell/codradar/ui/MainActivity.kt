package com.aksell.codradar.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.aksell.codradar.R
import com.aksell.codradar.capture.CaptureService
import com.aksell.codradar.db.CodDb
import com.aksell.codradar.db.DisconnectRow
import com.aksell.codradar.db.MatchRow
import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.engine.Bundled
import com.aksell.codradar.engine.GeoResolver
import com.aksell.codradar.engine.Engine
import com.aksell.codradar.export.Exporter
import com.aksell.codradar.ui.Glass.dp
import com.aksell.codradar.widget.Widgets
import java.time.ZoneId
import java.util.concurrent.Executors

/**
 * CodRadar main screen (approved design v2, mock/codradar.html): Persian, RTL, Vazirmatn,
 * aurora background, frosted cards, floating tab bar with three tabs: زنده / سرورها / تاریخچه.
 * Three-dot menu at the top-left: "ذخیره به‌صورت CSV" (whole database). Every history item
 * has its own menu with the CSV of that match.
 */
class MainActivity : Activity() {
    enum class Tab { LIVE, SERVERS, HISTORY }

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private lateinit var tabBar: LinearLayout
    private var tab = Tab.LIVE
    private var insetTop = 0
    private var insetBottom = 0
    private var tick = 0L
    private var pendingCsv: (() -> String?)? = null
    private val expanded = HashSet<String>()
    private var loading = false
    private var fgPings: com.aksell.codradar.ping.PingScheduler? = null
    private var rttCache: Pair<Long, Map<String, List<Double>>>? = null

    companion object {
        /** Widget "start" switch: opens the app, which starts capture as if Start was pressed. */
        const val ACTION_START_CAPTURE = "com.aksell.codradar.START_CAPTURE"
        private const val REQ_VPN = 1
        private const val REQ_SAVE = 2
        private const val EXTRA_TAB = "tab"
    }

    // ------------------------------------------------------------------ shell

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tab = savedInstanceState?.getString(EXTRA_TAB)?.let { runCatching { Tab.valueOf(it) }.getOrNull() } ?: Tab.LIVE

        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION

        val root = FrameLayout(this).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
        root.addView(AuroraView(this), FrameLayout.LayoutParams(-1, -1))
        content = Glass.column(this)
        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(content) }
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        tabBar = buildTabBar()
        root.addView(tabBar, FrameLayout.LayoutParams(-1, dp(this, 60f), Gravity.BOTTOM))
        @Suppress("DEPRECATION")
        root.setOnApplyWindowInsetsListener { _, ins ->
            insetTop = ins.systemWindowInsetTop
            insetBottom = ins.systemWindowInsetBottom
            applyInsets()
            ins
        }
        setContentView(root)
        applyInsets()

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 9)
        // Nothing here touches the VPN (#6): no VpnService.prepare(), no service start. Widgets.refresh
        // no longer calls prepare() either. Only the Start button (or the widget switch) starts capture.
        io.execute { try { Bundled.seed(this); Widgets.refresh(this); GeoResolver.start(this) } catch (e: Exception) { } }
        handleStartIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleStartIntent(intent)
    }

    private fun handleStartIntent(i: Intent?) {
        if (i?.action != ACTION_START_CAPTURE) return
        i.action = null
        if (!CaptureService.running) startPressed()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(EXTRA_TAB, tab.name)
    }

    private fun applyInsets() {
        val side = dp(this, 18f)
        content.setPadding(side, insetTop + dp(this, 30f), side, insetBottom + dp(this, 60f + 12f + 24f))
        (tabBar.layoutParams as FrameLayout.LayoutParams).apply {
            setMargins(dp(this@MainActivity, 14f), 0, dp(this@MainActivity, 14f), insetBottom + dp(this@MainActivity, 12f))
        }
        tabBar.requestLayout()
    }

    override fun onResume() {
        super.onResume()
        loop()
        // out-of-match pings once a minute while the app is on screen; while capture runs the service
        // pings instead, and nothing is sent during a match
        fgPings = com.aksell.codradar.ping.PingScheduler(this, matchActive = { CaptureService.running }).also { it.start(1) }
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacksAndMessages(null)
        fgPings?.stop()
        fgPings = null
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdown()
    }

    /** Live refreshes every second, servers every 5 s, history every 15 s. */
    private fun loop() {
        val every = when (tab) { Tab.LIVE -> 1L; Tab.SERVERS -> 5L; Tab.HISTORY -> 15L }
        if (tick % every == 0L) load(false)
        tick++
        ui.postDelayed({ loop() }, 1000)
    }

    private fun select(t: Tab) {
        if (t == tab) return
        tab = t
        tick = 1
        updateTabBar()
        load(true)
    }

    private fun load(scrollTop: Boolean) {
        if (loading) return
        loading = true
        val t = tab
        io.execute {
            val build: () -> Unit = try {
                when (t) {
                    Tab.LIVE -> loadLive().let { d -> { renderLive(d) } }
                    Tab.SERVERS -> loadServers().let { d -> { renderServers(d) } }
                    Tab.HISTORY -> loadHistory().let { d -> { renderHistory(d) } }
                }
            } catch (e: Exception) { { } }
            ui.post {
                loading = false
                if (isFinishing) return@post
                if (t != tab) { load(true); return@post }
                content.removeAllViews()
                build()
                if (scrollTop) scroll.scrollTo(0, 0)
            }
        }
    }

    // ------------------------------------------------------------------ tab bar

    private val tabItems = listOf(Tab.LIVE to ("زنده" to R.drawable.ic_live), Tab.SERVERS to ("سرورها" to R.drawable.ic_servers),
        Tab.HISTORY to ("تاریخچه" to R.drawable.ic_history))

    private fun buildTabBar(): LinearLayout {
        val bar = Glass.row(this).apply {
            val p = dp(this@MainActivity, 4f)
            setPadding(p, p, p, p)
            background = GradientDrawable().apply {
                setColor(0xF0161822.toInt())
                setStroke(dp(this@MainActivity, 1f), 0x16FFFFFF)
                cornerRadius = Glass.dpf(this@MainActivity, 26f)
            }
            elevation = Glass.dpf(this@MainActivity, 8f)
        }
        for ((t, info) in tabItems) {
            val item = Glass.column(this).apply {
                gravity = Gravity.CENTER
                tag = t
                setOnClickListener { select(t) }
                addView(ImageView(this@MainActivity).apply { setImageResource(info.second) }, LinearLayout.LayoutParams(dp(this@MainActivity, 20f), dp(this@MainActivity, 20f)))
                addView(Glass.text(this@MainActivity, info.first, 11f, Glass.INK2).apply { setPadding(0, dp(this@MainActivity, 3f), 0, 0) }, Glass.wrap())
            }
            bar.addView(item, LinearLayout.LayoutParams(0, -1, 1f).apply { if (t != Tab.LIVE) marginStart = dp(this@MainActivity, 4f) })
        }
        bar.post { updateTabBar() }
        return bar
    }

    private fun updateTabBar() {
        for (i in 0 until tabBar.childCount) {
            val item = tabBar.getChildAt(i) as LinearLayout
            val on = item.tag == tab
            item.background = if (on) GradientDrawable().apply { setColor(0x16FFFFFF); cornerRadius = Glass.dpf(this@MainActivity, 18f) } else null
            val color = if (on) Glass.MINT else Glass.INK2
            (item.getChildAt(0) as ImageView).setColorFilter(color)
            (item.getChildAt(1) as TextView).apply { setTextColor(color); typeface = Glass.font(this@MainActivity, on) }
        }
    }

    // ------------------------------------------------------------------ shared pieces

    /** Title on the right, optional pill, three-dot menu at the top-left. */
    private fun header(title: String, pill: View? = null): View {
        val row = Glass.row(this)
        row.addView(Glass.text(this, title, 29f, Glass.INK, true), Glass.lp(0, -2, 1f))
        if (pill != null) row.addView(pill, Glass.wrap().apply { marginEnd = dp(this@MainActivity, 6f) })
        val more = ImageView(this).apply {
            setImageResource(R.drawable.ic_more)
            val p = dp(this@MainActivity, 7f)
            setPadding(p, p, p, p)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x12FFFFFF) }
            contentDescription = "منو"
            setOnClickListener { v -> showMenu(v, listOf(
                "ذخیره به‌صورت CSV" to { saveDbCsv() },
                "اشتراک‌گذاری CSV" to { shareDbCsv() })) }
        }
        row.addView(more, LinearLayout.LayoutParams(dp(this, 36f), dp(this, 36f)))
        return row
    }

    private fun card(marginTopDp: Float = 14f, radius: Float = 28f): LinearLayout = Glass.column(this).apply {
        background = Glass.card(this@MainActivity, radius)
        setPadding(dp(this@MainActivity, 18f), dp(this@MainActivity, 16f), dp(this@MainActivity, 18f), dp(this@MainActivity, 16f))
        layoutParams = Glass.lp().apply { topMargin = dp(this@MainActivity, marginTopDp) }
    }

    private fun showMenu(anchor: View, items: List<Pair<String, () -> Unit>>) {
        val box = Glass.column(this).apply {
            background = GradientDrawable().apply {
                setColor(0xF51B1D29.toInt()); setStroke(dp(this@MainActivity, 1f), 0x1AFFFFFF); cornerRadius = Glass.dpf(this@MainActivity, 18f)
            }
            val p = dp(this@MainActivity, 6f)
            setPadding(p, p, p, p)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val pop = PopupWindow(box, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        for ((label, action) in items) {
            box.addView(Glass.text(this, label, 14f).apply {
                setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 12f), dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
                minWidth = dp(this@MainActivity, 190f)
                setOnClickListener { pop.dismiss(); action() }
            })
        }
        pop.elevation = Glass.dpf(this, 12f)
        pop.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        pop.showAsDropDown(anchor, 0, dp(this, 4f), Gravity.LEFT)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun flagView(flag: String, sp: Float, marginEndDp: Float) =
        TextView(this).apply { text = flag; textSize = sp; includeFontPadding = false } to Glass.wrap().apply { marginEnd = dp(this@MainActivity, marginEndDp) }

    private fun emptyCard(msg: String) = card().apply {
        addView(Glass.text(this@MainActivity, msg, 13f, Glass.INK2).apply { gravity = Gravity.CENTER; setPadding(0, dp(this@MainActivity, 18f), 0, dp(this@MainActivity, 18f)) }, Glass.lp())
    }

    // ------------------------------------------------------------------ LIVE

    class LiveData(
        val running: Boolean,
        val error: String?,
        val match: MatchRow?,
        val server: ServerRow?,
        val discs: List<DisconnectRow>,
        val spark: List<Double>,
        val ping: Double?,
        val detecting: Engine.OpenSession?,
        val pingMark: String = "",
        val bytesOut: Long = 0,
        val bytesIn: Long = 0
    )

    private fun loadLive(): LiveData {
        val db = CodDb.get(this)
        val running = CaptureService.running
        val sessions = if (running) CaptureService.engine?.openSessions().orEmpty() else emptyList()
        val detecting = sessions.firstOrNull { it.matchId == null }
        val match = db.activeMatch() ?: db.matches().firstOrNull { ScreenLogic.isPlayedMatch(it) }
        val ip = detecting?.serverIp ?: match?.serverIp
        val server = ip?.let { db.server(it) }
        val liveSess = sessions.firstOrNull { it.serverIp == ip }
        val inMatch = liveSess != null || match?.status == "active"
        // no ping is sent during a match: the spark shows the server's out-of-match pings
        val recent = ip?.let { db.recentPings(it, 60) }.orEmpty()
        val spark = recent.mapNotNull { it.rttMs }.reversed()
        val shown: LivePing.Shown = when {
            ip == null -> LivePing.Shown(null, LivePing.Source.NONE)
            inMatch -> CaptureService.inMatchPing(this, ip, liveSess?.startMs ?: match?.startMs ?: System.currentTimeMillis(),
                recent.firstOrNull { it.rttMs != null })
            match != null -> {   // last match: median of its in-match samples, else the hour before it
                val mp = ScreenLogic.matchPing(db.rttsByMatch(listOf(match.id))[match.id].orEmpty(),
                    db.outOfMatchRtts(match.serverIp, match.startMs - 3600_000L, match.startMs))
                val v = LivePing.median(db.rttsByMatch(listOf(match.id))[match.id].orEmpty())
                    ?: LivePing.median(db.outOfMatchRtts(match.serverIp, match.startMs - 3600_000L, match.startMs))
                return LiveData(running, CaptureService.lastError, match, server, db.disconnects(match.id), spark, v, null,
                    if (v != null) "میانه · ${mp.mark}" else "", match.bytesOut, match.bytesIn)
            }
            else -> LivePing.Shown(null, LivePing.Source.NONE)
        }
        val discs = if (detecting == null && match != null) db.disconnects(match.id) else emptyList()
        val bOut = liveSess?.bytesOut ?: match?.bytesOut ?: 0L
        val bIn = liveSess?.bytesIn ?: match?.bytesIn ?: 0L
        return LiveData(running, CaptureService.lastError, if (detecting != null) null else match, server, discs, spark, shown.ms, detecting,
            shown.source.label, bOut, bIn)
    }

    private fun renderLive(d: LiveData) {
        val pill = if (d.running) Glass.pill(this, "در حال ضبط", ScreenLogic.Tone.OK).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Glass.MINT); setSize(dp(this@MainActivity, 8f), dp(this@MainActivity, 8f))
            }, null, null, null)
            compoundDrawablePadding = dp(this@MainActivity, 7f)
        } else Glass.pill(this, "خاموش", ScreenLogic.Tone.NEUTRAL)
        content.addView(header("زنده", pill))

        // big start/stop circle
        val glow = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = Glass.dpf(this@MainActivity, 125f)
                colors = intArrayOf(if (d.running) 0x473EE6A8 else 0x1F3EE6A8, 0x003EE6A8)
                shape = GradientDrawable.OVAL
            }
        }
        val ring = FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (d.running) 0x0F3EE6A8 else 0x08FFFFFF) }
        }
        val btn = Glass.column(this).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = Glass.dpf(this@MainActivity, 88f)
                colors = intArrayOf(if (d.running) 0x333EE6A8 else 0x1A3EE6A8, 0x0AFFFFFF)
                setStroke(dp(this@MainActivity, 1.5f).coerceAtLeast(2), if (d.running) 0x8C3EE6A8.toInt() else 0x593EE6A8)
            }
            if (d.running) addView(View(this@MainActivity).apply {
                background = GradientDrawable().apply { setColor(Glass.MINT); cornerRadius = Glass.dpf(this@MainActivity, 9f) }
            }, LinearLayout.LayoutParams(dp(this@MainActivity, 32f), dp(this@MainActivity, 32f)))
            else addView(ImageView(this@MainActivity).apply { setImageResource(R.drawable.ic_play) }, LinearLayout.LayoutParams(dp(this@MainActivity, 34f), dp(this@MainActivity, 34f)))
            addView(Glass.text(this@MainActivity, if (d.running) "توقف" else "شروع", 17f, Glass.MINT, true).apply { setPadding(0, dp(this@MainActivity, 12f), 0, 0) }, Glass.wrap())
            isClickable = true
            setOnClickListener { toggleCapture(d.running) }
            contentDescription = if (d.running) "توقف" else "شروع"
        }
        ring.addView(btn, FrameLayout.LayoutParams(dp(this, 176f), dp(this, 176f), Gravity.CENTER))
        glow.addView(ring, FrameLayout.LayoutParams(dp(this, 200f), dp(this, 200f), Gravity.CENTER))
        content.addView(glow, LinearLayout.LayoutParams(dp(this, 250f), dp(this, 250f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(this@MainActivity, 6f) })

        content.addView(Glass.text(this, "قبل از مسابقه روشن کن", 12f, Glass.INK2).apply { gravity = Gravity.CENTER }, Glass.lp().apply { topMargin = -dp(this@MainActivity, 8f) })
        if (!d.running && d.error != null)
            content.addView(Glass.text(this, d.error, 12f, Glass.ROSE).apply { gravity = Gravity.CENTER }, Glass.lp().apply { topMargin = dp(this@MainActivity, 6f) })

        // match server card
        val ip = d.detecting?.serverIp ?: d.match?.serverIp
        if (ip == null) { content.addView(emptyCard("هنوز مسابقه‌ای ثبت نشده").apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(this@MainActivity, 26f) }); return }
        val c = card(26f)
        val state = when {
            d.detecting != null -> "در حال تشخیص"
            d.match?.status == "active" -> "در حال بازی"
            else -> "آخرین مسابقه"
        }
        c.addView(Glass.row(this).apply {
            addView(Glass.text(this@MainActivity, "سرور مسابقه", 11.5f, Glass.INK3), Glass.lp(0, -2, 1f))
            addView(Glass.pill(this@MainActivity, state, ScreenLogic.Tone.NEUTRAL, 11.5f))
        })
        val port = d.detecting?.port ?: d.match?.serverPort
        c.addView(Glass.row(this).apply {
            val (f, flp) = flagView(Places.flag(d.server?.country), 24f, 10f)
            addView(f, flp)
            addView(Glass.column(this@MainActivity).apply {
                addView(Glass.text(this@MainActivity, Places.city(d.server?.city, d.server?.country, d.server?.locSource), 21f, Glass.INK, true))
                addView(Glass.ltr(this@MainActivity, "$ip : $port", 11f).apply { setPadding(0, dp(this@MainActivity, 3f), 0, 0) })
            })
        }, Glass.lp().apply { topMargin = dp(this@MainActivity, 8f) })

        val pingColor = Glass.pingColor(d.ping)
        val pv = if (d.ping != null) SpannableString(Fa.ms(d.ping) + "ms").apply {
            val n = Fa.ms(d.ping!!).length
            setSpan(AbsoluteSizeSpan(15, true), n, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(0xFF9FF0CF.toInt()), n, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else "—"
        c.addView(Glass.row(this, Gravity.BOTTOM).apply {
            addView(Glass.text(this@MainActivity, pv, 46f, pingColor, true), Glass.lp(0, -2, 1f))
            addView(SparkView(this@MainActivity).apply { values = d.spark }, LinearLayout.LayoutParams(dp(this@MainActivity, 170f), dp(this@MainActivity, 46f)))
        }, Glass.lp().apply { topMargin = dp(this@MainActivity, 14f) })
        if (d.pingMark.isNotEmpty())
            c.addView(Glass.text(this, d.pingMark, 10.5f, Glass.INK3), Glass.lp().apply { topMargin = dp(this@MainActivity, 2f) })

        val stats = d.match?.let { ScreenLogic.liveStats(it, d.discs, System.currentTimeMillis()) }
        val dur = stats?.durationMs ?: d.detecting?.let { System.currentTimeMillis() - it.startMs } ?: 0L
        c.addView(Glass.row(this).apply {
            fun box(value: String, label: String, color: Int, first: Boolean) = addView(Glass.column(this@MainActivity).apply {
                gravity = Gravity.CENTER
                background = Glass.inset(this@MainActivity)
                setPadding(dp(this@MainActivity, 10f), dp(this@MainActivity, 9f), dp(this@MainActivity, 10f), dp(this@MainActivity, 9f))
                addView(Glass.text(this@MainActivity, value, 16f, color, true), Glass.wrap())
                addView(Glass.text(this@MainActivity, label, 11f, Glass.INK3).apply { setPadding(0, dp(this@MainActivity, 4f), 0, 0) }, Glass.wrap())
            }, Glass.lp(0, -2, 1f).apply { if (!first) marginStart = dp(this@MainActivity, 8f) })
            box(Fa.num(stats?.drops ?: 0), stats?.let { ScreenLogic.dropsLabel(it) } ?: "قطعی", Glass.ROSE, true)
            box(Fa.num(stats?.lags ?: 0), "لگ", Glass.AMBER, false)
            box(Fa.duration(dur), "زمان", Glass.INK, false)
        }, Glass.lp().apply { topMargin = dp(this@MainActivity, 14f) })
        // data usage of this match (v0.1.2, #1)
        c.addView(Glass.row(this).apply {
            fun box(value: String, label: String, first: Boolean) = addView(Glass.column(this@MainActivity).apply {
                gravity = Gravity.CENTER
                background = Glass.inset(this@MainActivity)
                setPadding(dp(this@MainActivity, 8f), dp(this@MainActivity, 9f), dp(this@MainActivity, 8f), dp(this@MainActivity, 9f))
                addView(Glass.text(this@MainActivity, value, 14f, Glass.INK, true), Glass.wrap())
                addView(Glass.text(this@MainActivity, label, 11f, Glass.INK3).apply { setPadding(0, dp(this@MainActivity, 4f), 0, 0) }, Glass.wrap())
            }, Glass.lp(0, -2, 1f).apply { if (!first) marginStart = dp(this@MainActivity, 8f) })
            box(Fa.bytes(d.bytesOut), "↑ ارسال", true)
            box(Fa.bytes(d.bytesIn), "↓ دریافت", false)
            box(Fa.bytes(d.bytesOut + d.bytesIn), "مصرف کل", false)
        }, Glass.lp().apply { topMargin = dp(this@MainActivity, 8f) })
        content.addView(c)
    }

    private fun toggleCapture(running: Boolean) {
        if (running) CaptureService.stop(this) else startPressed()
        ui.postDelayed({ load(false) }, 600)
    }

    /**
     * The only place CodRadar calls VpnService.prepare(): the user pressed Start (button or widget
     * switch). prepare() can take the VPN slot from another app, so it is never called before that.
     */
    private fun startPressed() {
        val prep = VpnService.prepare(this)
        if (prep != null) {
            @Suppress("DEPRECATION")
            startActivityForResult(prep, REQ_VPN)
        } else CaptureService.start(this)
    }

    // ------------------------------------------------------------------ SERVERS

    class ServersData(val summary: ScreenLogic.Summary, val played: List<ScreenLogic.CityGroup>, val others: List<ScreenLogic.CityGroup>, val now: Long)

    private fun loadServers(): ServersData {
        val db = CodDb.get(this)
        val now = System.currentTimeMillis()
        val servers = db.servers()
        val cached = rttCache
        val rtts = if (cached != null && now - cached.first < 60_000) cached.second
        else db.rttsSince(now - 24 * 3600_000L).also { rttCache = now to it }
        val (played, others) = ScreenLogic.cityGroups(servers, rtts, now)
        return ServersData(ScreenLogic.summary(servers, db.matches().count { ScreenLogic.isPlayedMatch(it) }), played, others, now)
    }

    private fun renderServers(d: ServersData) {
        content.addView(header("سرورها"))
        content.addView(Glass.row(this).apply {
            fun box(v: Int, label: String, color: Int, first: Boolean) = addView(Glass.column(this@MainActivity).apply {
                gravity = Gravity.CENTER
                background = Glass.card(this@MainActivity, 22f)
                setPadding(dp(this@MainActivity, 10f), dp(this@MainActivity, 11f), dp(this@MainActivity, 10f), dp(this@MainActivity, 11f))
                addView(Glass.text(this@MainActivity, Fa.num(v), 16f, color, true), Glass.wrap())
                addView(Glass.text(this@MainActivity, label, 11f, Glass.INK3).apply { setPadding(0, dp(this@MainActivity, 4f), 0, 0) }, Glass.wrap())
            }, Glass.lp(0, -2, 1f).apply { if (!first) marginStart = dp(this@MainActivity, 8f) })
            box(d.summary.servers, "سرور", Glass.INK, true)
            box(d.summary.cities, "شهر", Glass.INK, false)
            box(d.summary.matches, "بازی", Glass.MINT, false)
        }, Glass.lp().apply { topMargin = dp(this@MainActivity, 16f) })

        if (d.played.isNotEmpty()) content.addView(cityCard("بازی کرده‌ای", d.played, d.now))
        if (d.others.isNotEmpty()) content.addView(cityCard("بقیه · ${Fa.num(d.others.size)} شهر", d.others, d.now))
    }

    private fun cityCard(title: String, groups: List<ScreenLogic.CityGroup>, now: Long): View {
        val c = card()
        c.addView(Glass.text(this, title, 11.5f, Glass.INK3))
        groups.forEachIndexed { i, g ->
            if (i > 0) c.addView(Glass.divider(this))
            val key = (g.country ?: "") + "|" + (g.city ?: "")
            val row = Glass.row(this).apply {
                setPadding(0, dp(this@MainActivity, 11f), 0, dp(this@MainActivity, 11f))
                val (f, flp) = flagView(g.flag, 22f, 12f)
                addView(f, flp)
                addView(Glass.column(this@MainActivity).apply {
                    addView(Glass.row(this@MainActivity).apply {
                        addView(Glass.text(this@MainActivity, g.name, 15f, Glass.INK, true))
                        if (g.isNew) addView(Glass.pill(this@MainActivity, "جدید", ScreenLogic.Tone.WARN, 10f).apply {
                            setPadding(dp(this@MainActivity, 8f), dp(this@MainActivity, 2f), dp(this@MainActivity, 8f), dp(this@MainActivity, 3f))
                        }, Glass.wrap().apply { marginStart = dp(this@MainActivity, 9f) })
                    })
                    addView(Glass.text(this@MainActivity, ScreenLogic.citySubtitle(g), 11f, Glass.INK3).apply { setPadding(0, dp(this@MainActivity, 3f), 0, 0) })
                }, Glass.lp(0, -2, 1f))
                addView(Glass.column(this@MainActivity).apply {
                    gravity = Gravity.END
                    if (g.played && (g.bestPing != null || g.avgPing != null)) {
                        addView(Glass.text(this@MainActivity, g.bestPing?.let { Fa.ms(it) } ?: "—", 15f, Glass.pingColor(g.bestPing ?: g.avgPing), true), Glass.wrap())
                        if (g.avgPing != null) addView(Glass.text(this@MainActivity, "میانه ${Fa.ms(g.avgPing)}", 10.5f, Glass.INK3).apply { setPadding(0, dp(this@MainActivity, 3f), 0, 0) }, Glass.wrap())
                    } else addView(Glass.text(this@MainActivity, g.bestPing?.let { Fa.ms(it) } ?: "—", 15f, if (g.bestPing != null) Glass.pingColor(g.bestPing) else Glass.MUTE, true), Glass.wrap())
                })
                setOnClickListener { if (!expanded.add(key)) expanded.remove(key); load(false) }
            }
            c.addView(row)
            if (key in expanded) for (s in g.servers) c.addView(serverLine(s, now))
        }
        return c
    }

    /** Expanded per-IP line under a city: ip · N بار · own ping. */
    private fun serverLine(s: ServerRow, now: Long): View = Glass.row(this).apply {
        setPadding(dp(this@MainActivity, 34f), dp(this@MainActivity, 5f), 0, dp(this@MainActivity, 5f))
        addView(Glass.column(this@MainActivity).apply {
            addView(Glass.ltr(this@MainActivity, s.ip, 12f, Glass.INK2))
            val mk = ScreenLogic.locMarker(s.locSource)
            if (mk.isNotEmpty()) addView(Glass.text(this@MainActivity, mk, 9.5f, Glass.INK3).apply { alpha = 0.8f })
        })
        addView(Glass.text(this@MainActivity, ScreenLogic.roleLabel(s), 11f, Glass.INK3), Glass.lp(0, -2, 1f).apply { marginStart = dp(this@MainActivity, 8f) })
        val p = com.aksell.codradar.widget.WidgetLogic.freshPing(s, now)
        addView(Glass.text(this@MainActivity, p?.let { Fa.ms(it) } ?: "—", 13f, if (p != null) Glass.pingColor(p) else Glass.MUTE, true))
    }

    // ------------------------------------------------------------------ HISTORY

    class HistoryData(val sections: List<ScreenLogic.DaySection>, val servers: Map<String, ServerRow>,
                      val rtts: Map<Long, List<Double>>, val discs: Map<Long, List<DisconnectRow>>,
                      val before: Map<Long, List<Double>> = emptyMap())

    private fun loadHistory(): HistoryData {
        val db = CodDb.get(this)
        val matches = db.matchesPage(500).filter { ScreenLogic.isPlayedMatch(it) }
        val ids = matches.map { it.id }
        val rtts = db.rttsByMatch(ids)
        val before = matches.filter { rtts[it.id].isNullOrEmpty() }
            .associate { it.id to db.outOfMatchRtts(it.serverIp, it.startMs - 3600_000L, it.startMs) }
        return HistoryData(ScreenLogic.byDay(matches, System.currentTimeMillis(), zone),
            db.servers().associateBy { it.ip }, rtts, db.disconnectsFor(ids), before)
    }

    private fun renderHistory(d: HistoryData) {
        content.addView(header("تاریخچه"))
        if (d.sections.isEmpty()) { content.addView(emptyCard("هنوز مسابقه‌ای ثبت نشده")); return }
        for (sec in d.sections) {
            content.addView(Glass.text(this, sec.header, 12f, Glass.INK2), Glass.lp().apply {
                topMargin = dp(this@MainActivity, 18f); bottomMargin = dp(this@MainActivity, 8f)
                marginStart = dp(this@MainActivity, 6f); marginEnd = dp(this@MainActivity, 6f)
            })
            val c = card(0f)
            sec.matches.forEachIndexed { i, m ->
                if (i > 0) c.addView(Glass.divider(this))
                c.addView(historyRow(m, d))
            }
            content.addView(c)
        }
    }

    private fun historyRow(m: MatchRow, d: HistoryData): View = Glass.row(this).apply {
        setPadding(0, dp(this@MainActivity, 12f), 0, dp(this@MainActivity, 12f))
        val s = d.servers[m.serverIp]
        val loc = ScreenLogic.matchPlace(m, s)
        addView(Glass.text(this@MainActivity, Fa.hm(m.startMs, zone), 15f, Glass.TIME, true), LinearLayout.LayoutParams(dp(this@MainActivity, 52f), -2))
        val (f, flp) = flagView(Places.flag(loc.country), 20f, 10f)
        addView(f, flp)
        addView(Glass.column(this@MainActivity).apply {
            addView(Glass.text(this@MainActivity, Places.city(loc.city, loc.country, loc.locSource), 14.5f, Glass.INK, true))
            addView(Glass.ltr(this@MainActivity, m.serverIp, 11f).apply { setPadding(0, dp(this@MainActivity, 3f), 0, 0) })
            addView(Glass.text(this@MainActivity, ScreenLogic.dataLine(m.bytesOut, m.bytesIn), 10.5f, Glass.INK3).apply { setPadding(0, dp(this@MainActivity, 2f), 0, 0) })
        }, Glass.lp(0, -2, 1f))
        val tag = ScreenLogic.tag(m, d.discs[m.id].orEmpty())
        addView(Glass.pill(this@MainActivity, tag.text, tag.tone, 11f).apply {
            setPadding(dp(this@MainActivity, 9f), dp(this@MainActivity, 3f), dp(this@MainActivity, 9f), dp(this@MainActivity, 4f))
        })
        val mp = ScreenLogic.matchPing(d.rtts[m.id].orEmpty(), d.before[m.id].orEmpty())
        addView(Glass.column(this@MainActivity).apply {
            gravity = Gravity.END
            addView(Glass.text(this@MainActivity, mp.text, 14f, if (mp.text == "—") Glass.INK else mp.color.argb, true).apply { gravity = Gravity.END }, Glass.wrap())
            if (mp.mark.isNotEmpty()) addView(Glass.text(this@MainActivity, mp.mark, 9.5f, Glass.INK3).apply { gravity = Gravity.END }, Glass.wrap())
        }, LinearLayout.LayoutParams(dp(this@MainActivity, 62f), -2))
        setOnClickListener { v -> showMenu(v, listOf(
            "ذخیره CSV این مسابقه" to { saveMatchCsv(m.id) },
            "اشتراک‌گذاری CSV این مسابقه" to { shareMatchCsv(m.id) })) }
    }

    // ------------------------------------------------------------------ CSV

    private fun saveDbCsv() {
        pendingCsv = { Exporter.databaseCsv(this) }
        @Suppress("DEPRECATION")
        startActivityForResult(Exporter.createDocumentIntent(Exporter.databaseFileName()), REQ_SAVE)
    }

    private fun shareDbCsv() = io.execute {
        val csv = Exporter.databaseCsv(this)
        ui.post { startActivity(Exporter.shareIntent(this, Exporter.databaseFileName(), csv)) }
    }

    private fun saveMatchCsv(id: Long) {
        pendingCsv = { Exporter.matchCsv(this, id) }
        io.execute {
            val name = Exporter.matchFileName(this, id)
            ui.post {
                @Suppress("DEPRECATION")
                startActivityForResult(Exporter.createDocumentIntent(name), REQ_SAVE)
            }
        }
    }

    private fun shareMatchCsv(id: Long) = io.execute {
        val csv = Exporter.matchCsv(this, id) ?: return@execute
        val name = Exporter.matchFileName(this, id)
        ui.post { startActivity(Exporter.shareIntent(this, name, csv)) }
    }

    @Deprecated("framework API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) CaptureService.start(this) else toast("بدون اجازهٔ VPN ضبط ممکن نیست")
            ui.postDelayed({ load(false) }, 600)
        }
        if (requestCode == REQ_SAVE && resultCode == RESULT_OK) {
            val uri: Uri = data?.data ?: return
            val make = pendingCsv ?: return
            io.execute {
                val text = make()
                val ok = text != null && Exporter.writeTo(this, uri, text)
                ui.post { toast(if (ok) "فایل CSV ذخیره شد" else "ذخیره نشد") }
            }
        }
    }
}
