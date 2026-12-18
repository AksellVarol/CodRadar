package com.aksell.codradar

import com.aksell.codradar.geo.Location
import com.aksell.codradar.geo.LocationLookup
import com.aksell.codradar.geo.OnlineGeo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocationLookupTest {
    private val json = """{"United Kingdom|London": ["98.98.143.150", "193.118.33.38"],
        "Germany|Frankfurt am Main": ["43.131.16.59"], "Brazil|S\u00e3o Paulo": ["43.157.149.119"],
        "A|X": ["7.7.7.1"], "B|Y": ["7.7.7.2"]}"""
    private val known = LocationLookup.parseKnown(json)

    @Test fun exactMatch() {
        val l = LocationLookup(known).lookup("98.98.143.150")!!
        assertEquals("London", l.city)
        assertEquals("United Kingdom", l.country)
        assertEquals(Location.Source.EXACT, l.source)
    }

    @Test fun unicodeCity() {
        assertEquals("São Paulo", LocationLookup(known).lookup("43.157.149.119")!!.city)
    }

    @Test fun sameSlash24IsInferred() {
        val l = LocationLookup(known).lookup("98.98.143.7")!!
        assertEquals("London", l.city)
        assertEquals(Location.Source.SUBNET, l.source)
    }

    @Test fun ambiguousSlash24IsNotUsed() {
        assertNull(LocationLookup(known).lookup("7.7.7.9"))
    }

    @Test fun cacheIsLastResort() {
        val cached = Location("Japan", "Tokyo", Location.Source.ONLINE, "AS132203")
        val lk = LocationLookup(known, cached = { ip -> if (ip == "150.109.1.1") cached else null })
        assertEquals(cached, lk.lookup("150.109.1.1"))
        assertFalse(lk.needsOnline("150.109.1.1"))
        assertTrue(lk.needsOnline("9.9.9.9"))
        assertFalse("private never goes online", lk.needsOnline("10.0.0.1"))
        assertFalse(lk.needsOnline("not-an-ip"))
    }

    @Test fun onlineAnswerParsing() {
        val ok = OnlineGeo.parse("""{"status":"success","country":"Germany","city":"Frankfurt am Main","as":"AS132203 Tencent Building, Kejizhongyi Avenue","query":"43.131.16.59"}""")!!
        assertEquals("Frankfurt am Main", ok.city)
        assertEquals("AS132203", ok.asn)
        assertEquals(Location.Source.ONLINE, ok.source)
        assertNull(OnlineGeo.parse("""{"status":"fail","message":"private range","query":"10.0.0.1"}"""))
        assertNull(OnlineGeo.parse("garbage"))
        assertTrue(OnlineGeo.url("1.2.3.4").startsWith("http://ip-api.com/json/1.2.3.4?fields="))
    }

    @Test fun bundledAssetParsesAndCoversKnownMatchServers() {
        val f = listOf("src/main/assets/codm_servers.json", "app/src/main/assets/codm_servers.json").map { File(it) }.first { it.exists() }
        val all = LocationLookup.parseKnown(f.readText())
        assertTrue("at least 122 known IPs", all.size >= 122)
        val lk = LocationLookup(all)
        assertEquals("Chicago", lk.lookup("98.98.97.26")!!.city)
        assertEquals("Frankfurt am Main", lk.lookup("161.120.214.133")!!.city)
        assertEquals("Dubai", lk.lookup("128.14.7.142")!!.city)
    }
}
