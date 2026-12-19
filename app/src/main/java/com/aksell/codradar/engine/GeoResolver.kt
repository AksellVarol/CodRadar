package com.aksell.codradar.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import com.aksell.codradar.db.CodDb
import com.aksell.codradar.geo.Backfill
import com.aksell.codradar.geo.Location
import com.aksell.codradar.geo.LocationLookup
import com.aksell.codradar.geo.OnlineGeo
import com.aksell.codradar.widget.Widgets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Process-wide location filling (v0.1.1):
 *  - [start] (app start, capture start): backfills every server/match row with an empty location
 *    from offline data (exact, /24, same-ASN block inference), then looks the rest up online;
 *  - a default-network callback re-runs the unresolved ones whenever the network changes;
 *  - [ensure] (engine, per new server): offline at once, online in the background.
 * One background thread; online calls are spaced >= 1.5 s apart. Failures are left for the next
 * start / network change, never retried in a tight loop.
 */
object GeoResolver {
    private const val TAG = "CodRadar.geo"
    private val exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "codradar-geo").apply { isDaemon = true } }
    private val queued = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var lk: LocationLookup? = null
    @Volatile private var watching = false
    @Volatile private var lastNetwork: Network? = null
    @Volatile private var lastOnlineMs = 0L
    @Volatile var onlineEnabled = true

    fun lookup(ctx: Context): LocationLookup = lk ?: synchronized(this) {
        lk ?: run {
            val app = ctx.applicationContext
            val db = CodDb.get(app)
            val asns = Bundled.asnTable(app)
            val l = LocationLookup(Bundled.knownServers(app), { ip -> db.cachedGeo(ip) }, { ip -> asns.lookup(ip)?.asn }, Bundled.geoRanges(app))
            try { db.allCachedGeo().forEach { (ip, loc) -> l.learn(ip, loc) } } catch (e: Exception) { Log.w(TAG, "cache", e) }
            lk = l
            l
        }
    }

    /** App or capture start: backfill now, then online for what is still unknown; watch the network. */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        watchNetwork(app)
        exec.execute { runCatching { backfillNow(app) }.onFailure { Log.w(TAG, "backfill", it) }; resolvePending(app) }
    }

    /** Offline backfill of servers and matches with an empty location. Returns rows changed. Blocking. */
    fun backfillNow(ctx: Context): Int {
        val db = CodDb.get(ctx)
        val l = lookup(ctx)
        val servers = db.servers()
        val sFix = Backfill.servers(servers, l)
        val after = Backfill.apply(servers, sFix).associateBy { it.ip }
        val mFix = Backfill.matches(db.matches(), after)
        if (sFix.isEmpty() && mFix.isEmpty()) return 0
        db.tx {
            sFix.forEach { db.setLocation(it.ip, it.loc) }
            mFix.forEach { db.setMatchLocation(it.matchId, it.country, it.city, it.source) }
        }
        Log.i(TAG, "backfill: ${sFix.size} servers, ${mFix.size} matches")
        Widgets.refresh(ctx)
        return sFix.size + mFix.size
    }

    /** A server was just seen: place it offline now; queue an online lookup if still needed. */
    fun ensure(ctx: Context, ip: String) {
        val db = CodDb.get(ctx)
        val l = lookup(ctx)
        val row = db.server(ip)
        val hasLoc = row != null && (!row.country.isNullOrBlank() || !row.city.isNullOrBlank())
        if (!hasLoc) l.lookup(ip)?.let { db.setLocation(ip, it) }
        if (onlineEnabled && l.needsOnline(ip) && queued.add(ip)) exec.execute { try { online(ctx, ip) } finally { queued.remove(ip) } }
    }

    /** Online lookups for every server still without a location (or with only a wide-block guess). */
    private fun resolvePending(ctx: Context) {
        if (!onlineEnabled) return
        val l = lookup(ctx)
        val db = CodDb.get(ctx)
        val todo = db.servers().filter { s ->
            (s.country.isNullOrBlank() && s.city.isNullOrBlank()) || s.locSource == Location.Source.INFERRED.code ||
                s.locSource == Location.Source.SUBNET.code
        }.map { it.ip }.filter { l.needsOnline(it) }
        for (ip in todo) {
            if (!queued.add(ip)) continue
            try { online(ctx, ip) } finally { queued.remove(ip) }
        }
    }

    private fun online(ctx: Context, ip: String) {
        val wait = 1500 - (System.currentTimeMillis() - lastOnlineMs)
        if (wait > 0) Thread.sleep(wait)
        val r = OnlineGeo.resolve(ip, { url -> lastOnlineMs = System.currentTimeMillis(); OnlineGeo.httpGet(url) })
        if (r == null) { Log.i(TAG, "online lookup failed for $ip (will retry on next start / network change)"); return }
        val (loc, provider) = r
        val db = CodDb.get(ctx)
        db.putGeo(ip, loc, System.currentTimeMillis())
        db.setLocation(ip, loc)
        lookup(ctx).learn(ip, loc)
        Log.i(TAG, "online $ip -> ${loc.label} via $provider")
        Widgets.refresh(ctx)
    }

    private fun watchNetwork(app: Context) {
        if (watching) return
        synchronized(this) {
            if (watching) return
            val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val prev = lastNetwork
                    lastNetwork = network
                    if (prev != null && prev != network)  // a real change (the first call is the current network)
                        exec.schedule({ runCatching { backfillNow(app) }; resolvePending(app) }, 3, TimeUnit.SECONDS)
                }
            }
            try { cm.registerDefaultNetworkCallback(cb); watching = true } catch (e: Exception) { Log.w(TAG, "network callback", e) }
        }
    }
}
