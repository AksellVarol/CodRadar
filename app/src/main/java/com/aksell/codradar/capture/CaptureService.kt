package com.aksell.codradar.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import com.aksell.codradar.ui.MainActivity
import com.aksell.codradar.widget.Widgets
import com.aksell.codradar.db.CodDb
import com.aksell.codradar.engine.Bundled
import com.aksell.codradar.engine.Engine
import com.aksell.codradar.engine.GeoResolver
import com.aksell.codradar.engine.FlowDump
import com.aksell.codradar.ping.PingScheduler
import java.net.Inet4Address
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Local VPN that captures only Call of Duty Mobile (addAllowedApplication) and forwards
 * its traffic through the native zdtun-based loop. CodRadar's own sockets (pings, geo)
 * stay outside the tunnel.
 */
class CaptureService : VpnService() {
    companion object {
        const val TAG = "CodRadar"
        const val COD_PACKAGE = "com.activision.callofduty.shooter"
        const val ACTION_START = "com.aksell.codradar.START"
        const val ACTION_STOP = "com.aksell.codradar.STOP"
        const val VPN_ADDRESS = "10.215.173.1"
        const val VPN_DNS = "10.215.173.2"
        /** IPv6 tunnel address (ULA), added with a ::/0 route only when the real network has IPv6 (v0.1.2). */
        const val VPN_ADDRESS6 = "fd00:2:fd00:1:fd00:1:fd00:1"
        const val MTU = 1500
        const val FALLBACK_DNS = "8.8.8.8"
        private const val CHANNEL = "capture"
        private const val NOTIF_ID = 1

        @Volatile var running = false
            private set
        @Volatile var lastError: String? = null
        @Volatile var engine: Engine? = null
            private set

        fun start(ctx: Context) {
            val i = Intent(ctx, CaptureService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, CaptureService::class.java).setAction(ACTION_STOP))
        }

        /** What the Live card and the notification show for the session in progress (null = no match). */
        fun liveInfo(ctx: Context, eng: Engine): NotifText.Live? {
            val sess = eng.openSessions().maxByOrNull { it.startMs } ?: return null
            val db = CodDb.get(ctx)
            val srv = db.server(sess.serverIp)
            val shown = inMatchPing(ctx, sess.serverIp, sess.startMs)
            return NotifText.Live(com.aksell.codradar.ui.Places.flag(srv?.country),
                com.aksell.codradar.ui.Places.city(srv?.city, srv?.country, srv?.locSource), sess.serverIp, sess.port,
                !sess.confirmed, shown, sess.bytesOut, sess.bytesIn)
        }

        /**
         * The ping shown during a match for [ip] (Live card + notification), read only from the
         * database: no packet is sent. Neighbour pings (v0.1.4) are only looked up when the server
         * has neither a game probe in this match nor an out-of-match ping of its own.
         */
        fun inMatchPing(ctx: Context, ip: String, anchorMs: Long,
                        lastOut: com.aksell.codradar.db.PingRow? = null): com.aksell.codradar.ui.LivePing.Shown {
            val db = CodDb.get(ctx)
            val passive = db.passivePing(ip, anchorMs)
            val own = lastOut ?: db.recentPings(ip, 5).firstOrNull { it.rttMs != null }
            if (passive?.rttMs != null || own?.rttMs != null) return com.aksell.codradar.ui.LivePing.choose(true, passive, own)
            val (range, city) = try {
                com.aksell.codradar.ui.LivePing.neighbours(ip, db.server(ip), db.servers(),
                    com.aksell.codradar.engine.Bundled.geoRanges(ctx).rangeOf(ip), anchorMs, System.currentTimeMillis()
                ) { peer, since -> db.outOfMatchSamples(peer, since) }
            } catch (e: Exception) { null to null }
            return com.aksell.codradar.ui.LivePing.choose(true, passive, own, range, city)
        }

        /** The capture notification; [expanded] null = no match info yet (collapsed text only). */
        fun notification(ctx: Context, expanded: NotifText.Expanded?): Notification {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "ضبط", NotificationManager.IMPORTANCE_LOW))
            val stopPi = PendingIntent.getService(ctx, 1, Intent(ctx, CaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
            val openPi = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val b = Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle(NotifText.TITLE)
                .setContentText(NotifText.COLLAPSED)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPi)
                .addAction(Notification.Action.Builder(null, "توقف", stopPi).build())
            if (expanded != null) b.setStyle(Notification.BigTextStyle().setBigContentTitle(expanded.title).bigText(expanded.text))
            return b.build()
        }
    }

    private var tun: ParcelFileDescriptor? = null
    private var loopThread: Thread? = null
    private var ticker: ScheduledExecutorService? = null
    private var pings: PingScheduler? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var ipv6 = false
    private var lastNotif: NotifText.Expanded? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat()
        if (!running) startCapture()
        return START_STICKY
    }

    private fun startCapture() {
        lastError = null
        try {
            packageManager.getPackageInfo(COD_PACKAGE, 0)
        } catch (e: PackageManager.NameNotFoundException) {
            fail("کالاف دیوتی موبایل روی گوشی نصب نیست")
            return
        }

        val dns = systemDns() ?: FALLBACK_DNS
        val builder = Builder()
            .setSession("CodRadar")
            .setMtu(MTU)
            .addAddress(VPN_ADDRESS, 30)
            .addRoute("0.0.0.0", 1)
            .addRoute("128.0.0.0", 1)
            .addDnsServer(VPN_DNS)
            .setConfigureIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        if (realNetworkHasIpv6()) {
            // v0.1.2: capture CoD's IPv6 too (it would otherwise bypass the tunnel). Only when the real
            // network can carry it, so CoD never waits on IPv6 that cannot leave the phone.
            try { builder.addAddress(VPN_ADDRESS6, 128); builder.addRoute("::", 0); ipv6 = true } catch (e: Exception) { Log.w(TAG, "ipv6", e) }
        }
        builder.addAllowedApplication(COD_PACKAGE)
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)

        val fd = try { builder.establish() } catch (e: Exception) { null }
        if (fd == null) {
            fail("VPN راه نیفتاد (اجازه داده نشده یا VPN دیگری روشن است)")
            return
        }
        tun = fd

        val db = CodDb.get(this)
        Bundled.seed(this)
        db.closeStaleMatches()
        GeoResolver.start(this)

        val eng = Engine(this)
        // out-of-match pings only: nothing is sent while a match session is open (Ali, 2026-12-19)
        val ps = PingScheduler(this, matchActive = { eng.matchSessionOpen })
        engine = eng
        pings = ps
        ps.start()

        running = true
        val tunFd = fd.fd
        loopThread = Thread({
            try { Process.setThreadPriority(-16) } catch (e: Exception) { try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY) } catch (e2: Exception) { } }
            val rv = try { NativeCapture.nativeRun(this, tunFd, VPN_DNS, dns, MTU) } catch (e: Throwable) { Log.e(TAG, "native loop", e); -99 }
            Log.i(TAG, "native loop exited rv=$rv")
            if (running) { lastError = "ضبط ناگهان متوقف شد ($rv)"; android.os.Handler(mainLooper).post { stopCapture(); stopSelf() } }
        }, "codradar-tun").also { it.start() }

        ticker = Executors.newSingleThreadScheduledExecutor().also { t ->
            var n = 0L
            t.scheduleWithFixedDelay({
                try { eng.onDump(System.currentTimeMillis(), FlowDump.parse(NativeCapture.nativeDump())) }
                catch (e: Throwable) { Log.w(TAG, "tick failed", e) }
                if (n++ % 3 == 0L) try { updateNotification(eng) } catch (e: Throwable) { Log.w(TAG, "notif", e) }
            }, 1, 1, TimeUnit.SECONDS)
        }
        watchDns()
        Widgets.refresh(this)
        Log.i(TAG, "capture started, dns=$dns ipv6=$ipv6")
    }

    private fun stopCapture() {
        if (!running && tun == null) return
        running = false
        NativeCapture.nativeStop()
        loopThread?.join(2000)
        loopThread = null
        ticker?.shutdownNow()
        ticker = null
        engine?.let { e ->
            try { e.onDump(System.currentTimeMillis(), FlowDump.parse(NativeCapture.nativeDump())) } catch (t: Throwable) { }
            e.shutdown(System.currentTimeMillis())
        }
        engine = null
        pings?.stop()
        pings = null
        netCallback?.let { cb -> try { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) } catch (e: Exception) { } }
        netCallback = null
        try { tun?.close() } catch (e: Exception) { }
        tun = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        Widgets.refresh(this)
        Log.i(TAG, "capture stopped")
    }

    override fun onRevoke() {
        lastError = "VPN قطع شد (شاید VPN دیگری روشن شد)"
        stopCapture()
        stopSelf()
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    private fun fail(msg: String) {
        Log.e(TAG, msg)
        lastError = msg
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** First IPv4 DNS server of the real (non-VPN) default network. */
    private fun systemDns(): String? {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return null
        val nets = listOfNotNull(cm.activeNetwork) + @Suppress("DEPRECATION") cm.allNetworks.toList()
        for (n in nets) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
            dnsOf(cm.getLinkProperties(n))?.let { return it }
        }
        return null
    }

    private fun dnsOf(lp: LinkProperties?): String? =
        lp?.dnsServers?.firstOrNull { it is Inet4Address }?.hostAddress

    private fun watchDns() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                val caps = cm.getNetworkCapabilities(network) ?: return
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return
                dnsOf(lp)?.let { NativeCapture.nativeSetDnsServer(it) }
            }
        }
        try {
            cm.registerDefaultNetworkCallback(cb)
            netCallback = cb
        } catch (e: Exception) { Log.w(TAG, "network callback", e) }
    }

    /** Expanded notification: the current match server live (every ~3 s, only when it changed). */
    private fun updateNotification(eng: Engine) {
        if (!running) return
        val e = NotifText.expanded(liveInfo(this, eng))
        if (e == lastNotif) return
        lastNotif = e
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(this, e))
    }

    /** True when the real (non-VPN) default network has a global IPv6 address and an IPv6 default route. */
    private fun realNetworkHasIpv6(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false
        @Suppress("DEPRECATION")
        for (n in listOfNotNull(cm.activeNetwork) + cm.allNetworks.toList()) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            val lp = cm.getLinkProperties(n) ?: continue
            val global = lp.linkAddresses.any { a -> a.address is java.net.Inet6Address && !a.address.isLinkLocalAddress && !a.address.isSiteLocalAddress &&
                !a.address.isLoopbackAddress && ((a.address.address[0].toInt() and 0xFE) != 0xFC) }
            val route = lp.routes.any { r -> r.isDefaultRoute && r.destination.address is java.net.Inet6Address }
            return global && route
        }
        return false
    }

    private fun startForegroundCompat() {
        val n = notification(this, NotifText.expanded(null))
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIF_ID, n)
    }
}
