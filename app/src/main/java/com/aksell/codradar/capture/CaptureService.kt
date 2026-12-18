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
    }

    private var tun: ParcelFileDescriptor? = null
    private var loopThread: Thread? = null
    private var ticker: ScheduledExecutorService? = null
    private var pings: PingScheduler? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null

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

        lateinit var eng: Engine
        val ps = PingScheduler(this, matchIdFor = { ip -> eng.activeMatchId(ip) })
        eng = Engine(this, ps)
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
            t.scheduleWithFixedDelay({
                try { eng.onDump(System.currentTimeMillis(), FlowDump.parse(NativeCapture.nativeDump())) }
                catch (e: Throwable) { Log.w(TAG, "tick failed", e) }
            }, 1, 1, TimeUnit.SECONDS)
        }
        watchDns()
        Widgets.refresh(this)
        Log.i(TAG, "capture started, dns=$dns")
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

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "ضبط", NotificationManager.IMPORTANCE_LOW))
        val stopPi = PendingIntent.getService(this, 1, Intent(this, CaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val openPi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("CodRadar")
            .setContentText("در حال ضبط ترافیک کالاف دیوتی")
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "توقف", stopPi).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIF_ID, n)
    }
}
