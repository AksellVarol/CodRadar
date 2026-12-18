package com.aksell.codradar

import com.aksell.codradar.db.CodDb
import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.engine.AsnTable
import com.aksell.codradar.engine.FlowDump
import com.aksell.codradar.engine.Ipv4
import com.aksell.codradar.geo.MiniJson
import com.aksell.codradar.ping.IcmpPacket
import com.aksell.codradar.widget.WidgetLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MiscTest {
    @Test fun flowDumpParsesAllLineTypes() {
        val text = "F\t1\t17\t10.215.173.1\t40000\t98.98.97.26\t7920\t300\t240\t3\t2\t1000\t1550\t1000\t1050\t1550\t500\t0\tmatch.example\n" +
            "F\t2\t6\t10.215.173.1\t1\t1.1.1.1\t65010\t0\t0\t0\t0\t5\t5\t0\t0\t0\t0\t9\t-\n" +
            "G\t1\t1550\t500\nD\t98.98.97.26\tmatch.example\nS\t5\t1\t0\t0\nF\tbroken\nX\tunknown\n"
        val r = FlowDump.parse(text)
        assertEquals(2, r.flows.size)
        val f = r.flows[0]
        assertEquals(7920, f.dstPort); assertEquals(300L, f.bytesOut); assertEquals(2L, f.pktsIn)
        assertEquals("match.example", f.host); assertEquals(500L, f.maxGapMs)
        assertNull(r.flows[1].host); assertTrue(r.flows[1].isClosed)
        assertEquals(500L, r.gaps.single().gapMs)
        assertEquals("match.example", r.dns.single().name)
        assertEquals(5L, r.stats!!.totalPkts)
    }

    @Test fun ipv4Helpers() {
        assertTrue(Ipv4.inCidr("43.131.16.59", "43.131.0.0/16"))
        assertFalse(Ipv4.inCidr("43.132.16.59", "43.131.0.0/16"))
        assertTrue(Ipv4.inCidr("1.2.3.4", "0.0.0.0/0"))
        assertTrue(Ipv4.inCidr("49.51.200.1", "49.51.0.0/16"))
        assertEquals("98.98.97", Ipv4.slash24("98.98.97.26"))
        assertTrue(Ipv4.sameSlash24("98.98.97.26", "98.98.97.30"))
        assertNull(Ipv4.toLong("256.1.1.1")); assertNull(Ipv4.toLong("1.2.3")); assertNull(Ipv4.toLong("a.b.c.d"))
        assertTrue(Ipv4.isPrivate("10.215.173.2")); assertFalse(Ipv4.isPrivate("98.98.97.26"))
    }

    @Test fun asnTableFromAsset() {
        val f = listOf("src/main/assets/asn_prefixes.txt", "app/src/main/assets/asn_prefixes.txt").map { File(it) }.first { it.exists() }
        val t = AsnTable.parse(f.readText())
        assertEquals(AsnTable.TENCENT, t.lookup("43.131.16.59")!!.asn)
        assertEquals(AsnTable.ZENLAYER, t.lookup("98.98.143.150")!!.asn)
        assertNull(t.lookup("8.8.8.8"))
        assertEquals("AS132203", AsnTable.asnOf("AS132203 Tencent Building"))
    }

    @Test fun miniJson() {
        val v = MiniJson.parse("""{"a":[1,2.5,-3e2],"b":{"c":"x\"y\u0041"},"d":true,"e":null}""") as Map<*, *>
        assertEquals(listOf(1.0, 2.5, -300.0), v["a"])
        assertEquals("x\"yA", (v["b"] as Map<*, *>)["c"])
        assertEquals(true, v["d"]); assertTrue(v.containsKey("e"))
        for (bad in listOf("{", "[1,", "{\"a\" 1}", "tru", "\"abc", "{} x"))
            try { MiniJson.parse(bad); throw AssertionError("should fail: $bad") } catch (e: IllegalArgumentException) { }
    }

    @Test fun icmpPacket() {
        val p = IcmpPacket.echoRequest(0x1234)
        assertEquals(8, p[0].toInt())
        assertEquals(0, IcmpPacket.checksum(p))   // a correct checksum sums to zero
        val reply = p.copyOf(); reply[0] = 0
        assertTrue(IcmpPacket.isReplyTo(reply, reply.size, 0x1234))
        assertFalse(IcmpPacket.isReplyTo(reply, reply.size, 0x1235))
        assertFalse(IcmpPacket.isReplyTo(p, p.size, 0x1234))
        assertFalse(IcmpPacket.isReplyTo(reply, 4, 0x1234))
    }

    @Test fun pingColours() {
        assertEquals(WidgetLogic.PingColor.GREEN, WidgetLogic.pingColor(79.9))
        assertEquals(WidgetLogic.PingColor.YELLOW, WidgetLogic.pingColor(80.0))
        assertEquals(WidgetLogic.PingColor.YELLOW, WidgetLogic.pingColor(120.0))
        assertEquals(WidgetLogic.PingColor.RED, WidgetLogic.pingColor(120.5))
        assertEquals(WidgetLogic.PingColor.GREY, WidgetLogic.pingColor(null))
    }

    private fun srv(ip: String, role: String, lastMatch: Long?, firstMatch: Long?, ping: Double?, pingAt: Long?, count: Int = if (lastMatch != null) 1 else 0) =
        ServerRow(ip, role, "Germany", "Frankfurt am Main", "exact", null, null, 0, 0, firstMatch, lastMatch, count, 7900, ping, pingAt, null)

    @Test fun widgetRowsListEveryMatchServer() {
        val now = 10L * 24 * 3600 * 1000
        val rows = WidgetLogic.rows(listOf(
            srv("1.1.1.1", "match", null, null, 50.0, now - 1000),
            srv("2.2.2.2", "probe", now, now, 50.0, now),
            srv("3.3.3.3", "match", now - 1000, now - 1000, 130.0, now - 1000, count = 1),
            srv("4.4.4.4", "match", now - 5 * 24 * 3600 * 1000L, now - 5 * 24 * 3600 * 1000L, 90.0, now - 7 * 3600 * 1000L, count = 9)
        ), now)
        assertEquals("probe servers are not listed; most played first", listOf("4.4.4.4", "3.3.3.3", "1.1.1.1"), rows.map { it.ip })
        assertFalse(rows[0].isNew); assertTrue(rows[1].isNew); assertFalse(rows[2].isNew)
        assertEquals(WidgetLogic.PingColor.RED, rows[1].color)
        assertEquals("stale ping is grey", WidgetLogic.PingColor.GREY, rows[0].color)
        assertEquals("—", rows[0].pingText)
        assertEquals("۵۰", rows[2].pingText)
        assertEquals("۹ بار", rows[0].playsText)
        assertEquals("فرانکفورت", rows[0].place)
        assertEquals("\uD83C\uDDE9\uD83C\uDDEA", rows[0].flag)
    }

    @Test fun widgetCurrentServerFirstAndCompactTop3() {
        val now = 10L * 24 * 3600 * 1000
        val list = (1..7).map { srv("9.9.9.$it", "match", now - it * 1000L, now - 9 * 24 * 3600 * 1000L, 60.0, now, count = 10 - it) }
        val rows = WidgetLogic.rows(list, now, currentIp = "9.9.9.5")
        assertEquals("9.9.9.5", rows[0].ip)
        assertTrue(rows[0].isCurrent)
        val (top, more) = WidgetLogic.compact(rows)
        assertEquals(3, top.size); assertEquals(4, more)
        assertEquals(0, WidgetLogic.compact(rows.take(2)).second)
    }

    @Test fun roleNeverDowngrades() {
        assertEquals("match", CodDb.strongerRole("match", "probe"))
        assertEquals("probe", CodDb.strongerRole("known", "probe"))
        assertEquals("probe", CodDb.strongerRole(null, "probe"))
    }
}
