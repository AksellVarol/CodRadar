package com.aksell.codradar

import com.aksell.codradar.db.MatchRow
import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.engine.AsnTable
import com.aksell.codradar.geo.Backfill
import com.aksell.codradar.geo.Location
import com.aksell.codradar.geo.LocationLookup
import com.aksell.codradar.geo.OnlineGeo
import com.aksell.codradar.ui.Places
import com.aksell.codradar.widget.WidgetLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v0.1.1: offline inference, online provider parsing/fallback, backfill, responsive compact widget. */
class GeoV011Test {
    private fun asset(name: String) = listOf("src/main/assets/$name", "app/src/main/assets/$name").map { File(it) }.first { it.exists() }.readText()

    private val asns = AsnTable.parse(asset("asn_prefixes.txt"))
    private val asnOf: (String) -> String? = { ip -> asns.lookup(ip)?.asn }
    private val allKnown = LocationLookup.parseKnown(asset("codm_servers.json"))

    /** Ali's 5 new Frankfurt match servers (phone test 2026-12-18), all AS132203. */
    private val ali5 = listOf("43.157.34.221", "43.131.54.63", "43.157.97.77", "162.62.127.64", "43.157.56.250")
    /** The bundled list as it was in v0.1.0 (without those 5). */
    private val v010Known = allKnown - ali5.toSet()
    private val FRA = "Frankfurt am Main"

    // ------------------------------------------------------------------ inference

    @Test fun aliFiveAreExactInBundledAsset() {
        val lk = LocationLookup(allKnown, asnOf = asnOf)
        for (ip in ali5) {
            val l = lk.lookup(ip)!!
            assertEquals(ip, FRA, l.city); assertEquals("Germany", l.country); assertEquals(Location.Source.EXACT, l.source)
        }
    }

    @Test fun aliFiveAreInferredFromV010DataAlone() {
        val lk = LocationLookup(v010Known, asnOf = asnOf)
        for (ip in ali5) {
            val l = lk.lookup(ip)
            assertNotNull("v0.1.0 data must place $ip offline", l)
            assertEquals(ip, FRA, l!!.city)
            assertEquals(ip, Location.Source.INFERRED, l.source)
            assertEquals("AS132203", l.asn)
            assertTrue(l.isApprox)
        }
    }

    @Test fun narrowestBlockSplitsAMixedSlash16() {
        // 43.157.0.0/16 holds Frankfurt (low half) and São Paulo (high half): the /17 decides.
        val lk = LocationLookup(v010Known, asnOf = asnOf)
        assertEquals(FRA, lk.lookup("43.157.38.43")!!.city)
        assertEquals("São Paulo", lk.lookup("43.157.170.9")!!.city)
        // 43.166.85.124 (a probe in Ali's DB): nearest same-ASN neighbour block is São Paulo (ip-api agrees)
        assertEquals("São Paulo", lk.lookup("43.166.85.124")!!.city)
    }

    @Test fun slash24WinsAndIsSubnet() {
        val lk = LocationLookup(v010Known, asnOf = asnOf)
        val l = lk.lookup("98.98.143.7")!!
        assertEquals("London", l.city); assertEquals(Location.Source.SUBNET, l.source)
        assertFalse(lk.needsOnline("98.98.143.7"))
    }

    @Test fun differentAsnIsNotInferred() {
        val known = mapOf("44.20.1.1" to ("Germany" to FRA))
        val lk = LocationLookup(known, asnOf = { ip -> if (ip == "44.20.1.1") "AS1" else "AS2" })
        assertNull(lk.lookup("44.20.200.1"))
        val same = LocationLookup(known, asnOf = { "AS1" })
        assertEquals(Location.Source.INFERRED, same.lookup("44.20.200.1")!!.source)
        assertNull("no ASN for the target -> no wide inference", LocationLookup(known, asnOf = { ip -> if (ip == "44.20.1.1") "AS1" else null }).lookup("44.20.200.1"))
    }

    @Test fun ambiguousNarrowestBlockStaysUnknown() {
        val known = mapOf("50.1.1.1" to ("A" to "X"), "50.1.2.1" to ("B" to "Y"))
        val lk = LocationLookup(known, asnOf = { "AS9" })
        assertEquals("Y", lk.lookup("50.1.3.1")!!.city)   // its /23 holds only 50.1.2.1
        assertNull(lk.lookup("50.1.4.1"))                  // its /21 (first block with candidates) holds both
        assertNull(lk.lookup("50.1.200.1"))     // first block with candidates (/16) is ambiguous too
        assertNull("outside the /16", lk.lookup("50.2.1.1"))
        assertNull("private", lk.lookup("10.0.0.1"))
    }

    @Test fun learnedOnlineAnswersFeedInference() {
        val lk = LocationLookup(emptyMap(), asnOf = { "AS132203" })
        assertNull(lk.lookup("142.86.4.200"))
        assertTrue(lk.needsOnline("142.86.4.200"))
        lk.learn("142.86.4.143", Location("United States", "Santa Clara", Location.Source.ONLINE, "AS132203"))
        val l = lk.lookup("142.86.4.200")!!
        assertEquals("Santa Clara", l.city); assertEquals(Location.Source.SUBNET, l.source)
        lk.learn("142.86.9.9", Location("X", "Y", Location.Source.INFERRED))   // guesses are never learned
        assertEquals("Santa Clara", lk.lookup("142.86.9.10")!!.city)
    }

    @Test fun cachedOnlineBeatsInferenceAndInferredStillAsksOnline() {
        val cached = Location("Germany", FRA, Location.Source.ONLINE, "AS132203")
        val lk = LocationLookup(v010Known, { ip -> if (ip == "43.131.54.63") cached else null }, asnOf)
        assertEquals(Location.Source.ONLINE, lk.lookup("43.131.54.63")!!.source)
        assertFalse(lk.needsOnline("43.131.54.63"))
        assertTrue("an inferred guess is refined online", lk.needsOnline("43.157.97.77"))
        assertTrue(lk.needsOnline("142.86.4.143"))
    }

    // ------------------------------------------------------------------ providers

    @Test fun ipWhoIsParsing() {
        val j = """{"ip":"43.157.34.221","success":true,"type":"IPv4","country":"Germany","country_code":"DE","city":"Frankfurt am Main",
            "connection":{"asn":132203,"org":"6 COLLYER QUAY","isp":"Shenzhen Tencent Computer Systems Company Limited"},"flag":{"emoji":"\ud83c\udde9\ud83c\uddea"}}"""
        val l = OnlineGeo.parseIpWhois(j, "43.157.34.221")!!
        assertEquals("Germany", l.country); assertEquals(FRA, l.city); assertEquals("AS132203", l.asn); assertEquals(Location.Source.ONLINE, l.source)
        assertNull("answer for another IP", OnlineGeo.parseIpWhois(j, "1.2.3.4"))
        assertNull(OnlineGeo.parseIpWhois("""{"ip":"10.0.0.1","success":false,"message":"Reserved range"}""", "10.0.0.1"))
        assertEquals("São Paulo", OnlineGeo.parseIpWhois("""{"ip":"43.166.85.124","success":true,"country":"Brazil","city":"Sao Paulo","connection":{"asn":132203}}""", "43.166.85.124")!!.city)
    }

    @Test fun ipInfoParsing() {
        val j = """{  "ip": "162.62.127.64",  "city": "Frankfurt am Main",  "region": "Hesse",  "country": "DE",  "loc": "50.1155,8.6842",
            "org": "AS132203 Tencent Building, Kejizhongyi Avenue",  "postal": "60306",  "timezone": "Europe/Berlin",  "readme": "https://ipinfo.io/missingauth"}"""
        val l = OnlineGeo.parseIpInfo(j, "162.62.127.64")!!
        assertEquals("Germany", l.country); assertEquals(FRA, l.city); assertEquals("AS132203", l.asn)
        assertEquals("United States", OnlineGeo.parseIpInfo("""{"ip":"142.86.4.143","city":"Santa Clara","country":"US","org":"AS132203 x"}""", "142.86.4.143")!!.country)
        assertNull(OnlineGeo.parseIpInfo("""{"ip":"10.0.0.1","bogon":true}""", "10.0.0.1"))
        assertNull(OnlineGeo.parseIpInfo("""{"error":{"title":"Wrong ip"}}""", "1.2.3.4"))
    }

    @Test fun ipApiParsingAndTamperedBodies() {
        val ok = """{"status":"success","country":"Germany","city":"Frankfurt am Main","as":"AS132203 Tencent Building, Kejizhongyi Avenue","query":"43.131.54.63"}"""
        assertEquals(FRA, OnlineGeo.parseIpApi(ok, "43.131.54.63")!!.city)
        assertNull("query mismatch", OnlineGeo.parseIpApi(ok, "43.131.54.64"))
        val blockPage = """<html><head><meta http-equiv="Content-Type" content="text/html; charset=windows-1256"><title>M3-6</title></head><body><iframe src="http://10.10.34.34?type=Invalid Site" style="width: 100%; height: 100%"></iframe></body></html>"""
        for (p in OnlineGeo.Provider.values()) {
            assertNull(OnlineGeo.parse(p, blockPage, "43.131.54.63"))
            assertNull(OnlineGeo.parse(p, "", "43.131.54.63"))
            assertNull(OnlineGeo.parse(p, "{}", "43.131.54.63"))
        }
        assertTrue(OnlineGeo.url(OnlineGeo.Provider.IPWHOIS, "1.2.3.4").startsWith("https://"))
        assertTrue(OnlineGeo.url(OnlineGeo.Provider.IPINFO, "1.2.3.4") == "https://ipinfo.io/1.2.3.4/json")
        assertEquals("v0.1.2: HTTPS providers only", listOf(OnlineGeo.Provider.IPWHOIS, OnlineGeo.Provider.IPINFO), OnlineGeo.ORDER)
        for (p in OnlineGeo.ORDER) assertTrue(OnlineGeo.url(p, "1.2.3.4").startsWith("https://"))
    }

    @Test fun countryCodes() {
        assertEquals("Germany", OnlineGeo.countryName("DE"))
        assertEquals("United States", OnlineGeo.countryName("us"))
        assertEquals("United Kingdom", OnlineGeo.countryName("GB"))
        assertEquals("France", OnlineGeo.countryName("FR"))
        assertEquals("Germany", OnlineGeo.countryName("Germany"))
    }

    @Test fun resolveFallsBackInOrder() {
        val calls = ArrayList<String>()
        val r = OnlineGeo.resolve("43.157.56.250", { url ->
            calls += url
            when {
                url.contains("ipwho.is") -> null                                            // blocked
                url.contains("ipinfo.io") -> """{"ip":"43.157.56.250","city":"Frankfurt am Main","country":"DE","org":"AS132203 Tencent"}"""
                else -> error("ip-api must not be reached")
            }
        }, { error("no sleep needed") })!!
        assertEquals(OnlineGeo.Provider.IPINFO, r.second)
        assertEquals(FRA, r.first.city)
        assertEquals(2, calls.size)
    }

    @Test fun resolveRetriesTwiceWithBackoff() {
        val sleeps = ArrayList<Long>()
        var calls = 0
        assertNull(OnlineGeo.resolve("43.157.97.77", { calls++; "<html>blocked</html>" }, { sleeps += it }))
        assertEquals(6, calls)                       // 2 providers x (1 try + 2 retries)
        assertEquals(listOf(2_000L, 6_000L), sleeps)

        var n = 0
        val r = OnlineGeo.resolve("43.157.97.77", { url ->
            n++
            if (n <= 2) throw java.io.IOException("timeout")                 // first round: all fail
            if (url.startsWith("https://ipinfo.io/")) """{"ip":"43.157.97.77","city":"Frankfurt am Main","country":"DE","org":"AS132203 T"}""" else null
        }, { })
        assertEquals(OnlineGeo.Provider.IPINFO, r!!.second)
        assertNull("private IPs never go online", OnlineGeo.resolve("192.168.1.1", { error("no") }, { }))
    }

    // ------------------------------------------------------------------ backfill (Ali's DB export 2026-12-18 07:05)

    private fun srv(ip: String, role: String, country: String?, city: String?, src: String?, asn: String? = "AS132203") =
        ServerRow(ip, role, country, city, src, asn, null, 0, 0, null, null, if (role == "match") 1 else 0, 7900, 100.0, 0, null)

    private fun match(id: Long, ip: String, country: String? = null, city: String? = null, src: String? = null) =
        MatchRow(id, ip, 7900, 0, 1, 1, 0, 0, 0, 0, 1, 0, 0, 0, "HIGH", "ended", null, "k$id", country, city, src)

    private val aliServers = listOf(
        srv("43.131.16.59", "match", "Germany", FRA, "exact"),
        srv("98.98.97.58", "probe", "United States", "Chicago", "subnet24", "AS21859"),
        srv("43.157.38.43", "probe", null, null, null),
        srv("43.166.85.124", "probe", null, null, null),
        srv("142.86.4.143", "probe", null, null, null, null),
    ) + ali5.map { srv(it, "match", null, null, null) }

    @Test fun backfillFillsAliFiveFromBundledData() {
        val lk = LocationLookup(allKnown, asnOf = asnOf)
        val fixes = Backfill.servers(aliServers, lk).associateBy { it.ip }
        for (ip in ali5) { assertEquals(FRA, fixes[ip]!!.loc.city); assertEquals(Location.Source.EXACT, fixes[ip]!!.loc.source) }
        assertEquals(FRA, fixes["43.157.38.43"]!!.loc.city)
        assertEquals(Location.Source.INFERRED, fixes["43.157.38.43"]!!.loc.source)
        assertEquals("AS132203", fixes["43.157.38.43"]!!.loc.asn)
        assertNull("unknown /16 stays for the online lookup", fixes["142.86.4.143"])
        assertNull("existing exact row untouched", fixes["43.131.16.59"])
        assertNull("subnet24 guess kept when nothing better", fixes["98.98.97.58"])
    }

    @Test fun backfillWorksWithV010DataToo() {
        val fixes = Backfill.servers(aliServers, LocationLookup(v010Known, asnOf = asnOf)).associateBy { it.ip }
        for (ip in ali5) { assertEquals(FRA, fixes[ip]!!.loc.city); assertEquals(Location.Source.INFERRED, fixes[ip]!!.loc.source) }
    }

    @Test fun guessUpgradedOnlyByExactAnswer() {
        val rows = listOf(srv("43.157.97.77", "match", "Germany", FRA, "inferred"))
        assertTrue(Backfill.servers(rows, LocationLookup(v010Known, asnOf = asnOf)).isEmpty())
        val up = Backfill.servers(rows, LocationLookup(allKnown, asnOf = asnOf))
        assertEquals(Location.Source.EXACT, up.single().loc.source)
    }

    @Test fun matchRowsTakeTheirServersLocation() {
        val lk = LocationLookup(allKnown, asnOf = asnOf)
        val after = Backfill.apply(aliServers, Backfill.servers(aliServers, lk)).associateBy { it.ip }
        val matches = ali5.mapIndexed { i, ip -> match(5L - i, ip) } +
            match(9, "43.131.16.59", "Germany", FRA, "exact") +        // already filled: untouched
            match(10, "142.86.4.143") +                                   // server still unknown: nothing to copy
            match(11, "43.157.97.77", "Germany", FRA, "inferred")         // guess upgraded to the exact server value
        val fixes = Backfill.matches(matches, after).associateBy { it.matchId }
        assertEquals(setOf(1L, 2L, 3L, 4L, 5L, 11L), fixes.keys)
        fixes.values.forEach { assertEquals("Germany", it.country); assertEquals(FRA, it.city); assertEquals("exact", it.source) }
        // nothing is removed: every server row is still there
        assertEquals(aliServers.map { it.ip }, Backfill.apply(aliServers, emptyList()).map { it.ip })
    }

    @Test fun matchPlacePrefersServerThenMatchCopy() {
        val m = match(1, "1.2.3.4", "Germany", FRA, "inferred")
        assertEquals(FRA, Backfill.place(m, srv("1.2.3.4", "match", null, null, null)).city)
        assertEquals("London", Backfill.place(m, srv("1.2.3.4", "match", "United Kingdom", "London", "exact")).city)
        assertEquals(FRA, Backfill.place(m, null).city)
    }

    // ------------------------------------------------------------------ UI

    @Test fun approxPlacesGetATilde() {
        assertEquals("فرانکفورت", Places.city(FRA, "Germany", "exact"))
        assertEquals("فرانکفورت", Places.city(FRA, "Germany", "online"))
        assertEquals("~فرانکفورت", Places.city(FRA, "Germany", "inferred"))
        assertEquals("~لندن", Places.city("London", "United Kingdom", "subnet24"))
        assertEquals("؟", Places.city(null, null, "inferred"))
    }

    @Test fun compactRowsFillTheHeight() {
        assertEquals(1, WidgetLogic.compactRowsFor(60f))
        for (n in 1..WidgetLogic.COMPACT_MAX_ROWS) {
            assertEquals(n, WidgetLogic.compactRowsFor(WidgetLogic.compactHeightFor(n)))
            assertEquals(n, WidgetLogic.compactRowsFor(WidgetLogic.compactHeightFor(n + 1) - 1f))
        }
        // Ali's 4x3 (~258 dp tall): 5 rows instead of 3 (v0.1.0 left half the widget empty)
        assertEquals(5, WidgetLogic.compactRowsFor(258f))
        assertEquals(3, WidgetLogic.compactRowsFor(172f))
        assertEquals(7, WidgetLogic.compactRowsFor(344f))
        assertEquals(WidgetLogic.COMPACT_MAX_ROWS, WidgetLogic.compactRowsFor(2000f))
        val rows = (1..15).map { WidgetLogic.Row("ip$it", "", "", null, "—", WidgetLogic.PingColor.GREY, false, false, 1, "") }
        val (top, more) = WidgetLogic.compact(rows, 5)
        assertEquals(5, top.size); assertEquals(10, more)
        assertEquals(0, WidgetLogic.compact(rows.take(3), 5).second)
    }

    @Test fun widgetPingColoursAreNetWatchTones() {
        assertEquals(0xFF5DE2AE.toInt(), WidgetLogic.pingColor(60.0).widgetArgb)
        assertEquals(0xFFF4C76A.toInt(), WidgetLogic.pingColor(100.0).widgetArgb)
        assertEquals(0xFFFB8B84.toInt(), WidgetLogic.pingColor(150.0).widgetArgb)
    }
}
