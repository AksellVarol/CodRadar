package com.aksell.codradar.geo

import com.aksell.codradar.engine.AsnTable
import com.aksell.codradar.engine.Ipv4
import java.net.HttpURLConnection
import java.net.URL

/**
 * Optional online lookup through ip-api.com (free, no key, HTTP only, 45 req/min).
 * Only called for IPs the offline data cannot place; results are cached in the database.
 * The app is not inside its own VPN (only CoD is), so this goes over the real network.
 */
object OnlineGeo {
    const val FIELDS = "status,message,country,city,as,query"

    fun url(ip: String) = "http://ip-api.com/json/$ip?fields=$FIELDS"

    /** Parses an ip-api JSON answer; null when status != success. */
    fun parse(json: String): Location? {
        val m = try { MiniJson.parse(json) as? Map<*, *> } catch (e: IllegalArgumentException) { null } ?: return null
        if (m["status"] != "success") return null
        val country = (m["country"] as? String).orEmpty()
        val city = (m["city"] as? String).orEmpty()
        if (country.isEmpty() && city.isEmpty()) return null
        return Location(country, city, Location.Source.ONLINE, AsnTable.asnOf(m["as"] as? String))
    }

    /** Blocking network call; call off the main thread. */
    fun fetch(ip: String, timeoutMs: Int = 5000): Location? {
        if (!Ipv4.isValid(ip) || Ipv4.isPrivate(ip)) return null
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url(ip)).openConnection() as HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            if (conn.responseCode != 200) null
            else parse(conn.inputStream.bufferedReader().use { it.readText() })
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
