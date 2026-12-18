package com.aksell.codradar.geo

import com.aksell.codradar.engine.AsnTable
import com.aksell.codradar.engine.Ipv4
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Online location lookup for IPs the offline data cannot place; answers are cached in the database.
 * The app is not inside its own VPN (only CoD is), so this goes over the real network.
 *
 * v0.1.1: v0.1.0 only asked ip-api.com over plain HTTP, once per sighting, and swallowed every
 * failure. On Iranian mobile networks plain HTTP is filtered/hijacked (block page, non-200), so
 * nothing was ever placed. Now HTTPS providers come first, plain-HTTP ip-api is last, a whole round
 * is retried twice with backoff, and any answer whose "ip" is not the asked IP is rejected
 * (a block page or a tampered body never becomes a location).
 */
object OnlineGeo {
    enum class Provider { IPWHOIS, IPINFO, IPAPI }

    val ORDER = listOf(Provider.IPWHOIS, Provider.IPINFO, Provider.IPAPI)
    const val FIELDS = "status,message,country,city,as,query"
    val BACKOFF_MS = longArrayOf(2_000, 6_000)   // sleeps before retry 1 and retry 2

    fun url(p: Provider, ip: String) = when (p) {
        Provider.IPWHOIS -> "https://ipwho.is/$ip"
        Provider.IPINFO -> "https://ipinfo.io/$ip/json"
        Provider.IPAPI -> "http://ip-api.com/json/$ip?fields=$FIELDS"
    }

    /** ip-api URL (kept for callers/tests of v0.1.0). */
    fun url(ip: String) = url(Provider.IPAPI, ip)

    /** Parses an ip-api JSON answer; null when status != success. */
    fun parse(json: String): Location? = parseIpApi(json, null)

    fun parse(p: Provider, json: String, ip: String?): Location? = when (p) {
        Provider.IPWHOIS -> parseIpWhois(json, ip)
        Provider.IPINFO -> parseIpInfo(json, ip)
        Provider.IPAPI -> parseIpApi(json, ip)
    }

    private fun obj(json: String): Map<*, *>? =
        try { MiniJson.parse(json.trim()) as? Map<*, *> } catch (e: Exception) { null }

    private fun ipMatches(got: Any?, ip: String?) = ip == null || got == null || (got as? String)?.trim() == ip

    private fun build(country: String?, city: String?, asn: String?): Location? {
        val co = country?.trim().orEmpty()
        val ci = canonicalCity(city?.trim().orEmpty())
        if (co.isEmpty() && ci.isEmpty()) return null
        return Location(co, ci, Location.Source.ONLINE, asn)
    }

    fun parseIpApi(json: String, ip: String?): Location? {
        val m = obj(json) ?: return null
        if (m["status"] != "success" || !ipMatches(m["query"], ip)) return null
        return build(m["country"] as? String, m["city"] as? String, AsnTable.asnOf(m["as"] as? String))
    }

    /** ipwho.is: {"ip":..,"success":true,"country":"Germany","city":"Frankfurt am Main","connection":{"asn":132203}} */
    fun parseIpWhois(json: String, ip: String?): Location? {
        val m = obj(json) ?: return null
        if (m["success"] != true || !ipMatches(m["ip"], ip)) return null
        val asnNum = ((m["connection"] as? Map<*, *>)?.get("asn") as? Double)?.toLong()
        val country = (m["country"] as? String)?.takeIf { it.isNotBlank() }
            ?: (m["country_code"] as? String)?.let { countryName(it) }
        return build(country, m["city"] as? String, asnNum?.let { "AS$it" })
    }

    /** ipinfo.io: {"ip":..,"city":"Frankfurt am Main","country":"DE","org":"AS132203 Tencent ..."}; "bogon" for private IPs. */
    fun parseIpInfo(json: String, ip: String?): Location? {
        val m = obj(json) ?: return null
        if (m["bogon"] == true || m["error"] != null || m["ip"] == null || !ipMatches(m["ip"], ip)) return null
        return build((m["country"] as? String)?.let { countryName(it) }, m["city"] as? String, AsnTable.asnOf(m["org"] as? String))
    }

    // Names as ip-api spells them, so the same city never splits into two groups.
    private val COUNTRY_OVERRIDES = mapOf(
        "US" to "United States", "GB" to "United Kingdom", "AE" to "United Arab Emirates", "KR" to "South Korea",
        "HK" to "Hong Kong", "TW" to "Taiwan", "RU" to "Russia", "TR" to "Turkey", "VN" to "Vietnam",
        "DE" to "Germany", "BR" to "Brazil", "JP" to "Japan", "IN" to "India", "ZA" to "South Africa",
        "NL" to "Netherlands", "SG" to "Singapore", "IR" to "Iran", "BH" to "Bahrain", "SA" to "Saudi Arabia"
    )

    /** ISO 3166 alpha-2 -> English country name ("DE" -> "Germany"); a non-code is returned as is. */
    fun countryName(code: String): String {
        val c = code.trim()
        if (c.length != 2) return c
        val up = c.uppercase(Locale.US)
        COUNTRY_OVERRIDES[up]?.let { return it }
        val n = Locale("", up).getDisplayCountry(Locale.US)
        return if (n.isNullOrBlank() || n == up) up else n
    }

    private val CITY_ALIASES = mapOf(
        "Sao Paulo" to "São Paulo", "São Paulo" to "São Paulo", "Frankfurt" to "Frankfurt am Main",
        "Frankfurt Am Main" to "Frankfurt am Main", "Queretaro" to "Querétaro"
    )

    fun canonicalCity(city: String) = CITY_ALIASES[city] ?: city

    /**
     * One IP through the provider chain: every provider in [ORDER], and if all fail the whole
     * round again after [BACKOFF_MS] (1 try + 2 retries). [http] returns the body of a 200 answer
     * or null. Returns the location and the provider that answered, or null.
     */
    fun resolve(ip: String, http: (String) -> String?, sleep: (Long) -> Unit = { Thread.sleep(it) }): Pair<Location, Provider>? {
        if (!Ipv4.isValid(ip) || Ipv4.isPrivate(ip)) return null
        for (attempt in 0..BACKOFF_MS.size) {
            if (attempt > 0) sleep(BACKOFF_MS[attempt - 1])
            for (p in ORDER) {
                val body = try { http(url(p, ip)) } catch (e: Exception) { null } ?: continue
                parse(p, body, ip)?.let { return it to p }
            }
        }
        return null
    }

    /** Blocking GET; body of a 200 answer (max 64 KB) or null. Call off the main thread. */
    fun httpGet(url: String, timeoutMs: Int = 6000): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false          // a filter redirect is a failure, not an answer
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "CodRadar/0.1.1 (Android)")
            if (conn.responseCode != 200) null
            else conn.inputStream.use { s ->
                val buf = s.readNBytesCompat(64 * 1024)
                String(buf, Charsets.UTF_8)
            }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val b = ByteArray(8192)
        while (out.size() < max) {
            val n = read(b, 0, minOf(b.size, max - out.size()))
            if (n < 0) break
            out.write(b, 0, n)
        }
        return out.toByteArray()
    }

    /** Blocking network lookup with fallbacks and retries; call off the main thread. */
    fun fetch(ip: String): Location? = resolve(ip, { httpGet(it) })?.first
}
