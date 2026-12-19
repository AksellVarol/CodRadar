package com.aksell.codradar

import com.aksell.codradar.db.DisconnectRow
import com.aksell.codradar.db.MatchRow
import com.aksell.codradar.db.PingRow
import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.export.CsvExport
import com.aksell.codradar.export.CsvWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class CsvTest {
    private val zone = ZoneId.of("Asia/Tehran")
    private val t0 = 1_797_434_460_000L // 2026-12-16 15:21:00 UTC = 18:51 Tehran

    private val server = ServerRow("98.98.143.150", "match", "United Kingdom", "London", "exact", "AS21859", null,
        t0, t0, t0, t0, 1, 7973, 72.4, t0, 69)
    private val match = MatchRow(5, "98.98.143.150", 7973, t0, t0 + 480_000, t0 + 30_000, 1000, 2000, 10, 20, 4, 3, 2, 3500,
        "HIGH", "ended", "x, \"y\"", "k")
    private val pings = listOf(PingRow(1, "98.98.143.150", t0 + 1000, 70.0, "icmp", 5), PingRow(2, "98.98.143.150", t0 + 3000, null, "icmp", 5),
        PingRow(3, "98.98.143.150", t0 + 5000, 80.0, "icmp", 5))
    private val disc = listOf(DisconnectRow(1, 5, "98.98.143.150", t0 + 120_000, "reconnect", 9000, 7973, 7974))

    @Test fun escaping() {
        assertEquals("plain", CsvWriter.escape("plain"))
        assertEquals("\"a,b\"", CsvWriter.escape("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", CsvWriter.escape("say \"hi\""))
        assertEquals("\"two\nlines\"", CsvWriter.escape("two\nlines"))
        assertEquals("", CsvWriter.escape(null))
        assertEquals("72", CsvWriter.escape(72.0))
        assertEquals("72.4", CsvWriter.escape(72.4))
        assertEquals("تهران", CsvWriter.escape("تهران"))
    }

    @Test fun rowsUseCrlf() {
        assertEquals("a,b\r\n1,\r\n", CsvWriter().row("a", "b").row(1, null).toString())
    }

    @Test fun wholeDatabaseHasAllSections() {
        val csv = CsvExport(zone).wholeDatabase(listOf(server), listOf(match), pings, disc)
        assertTrue(csv.startsWith(CsvWriter.BOM))
        val body = csv.removePrefix(CsvWriter.BOM)
        val sections = body.split("\r\n").filter { it.startsWith("# ") }
        assertEquals(listOf("# servers", "# matches", "# pings", "# disconnects"), sections)
        assertTrue(body.contains("98.98.143.150,match,United Kingdom,London,exact,AS21859,,2026-12-16 18:51:00"))
        assertTrue("match row has location joined from servers", body.contains("5,98.98.143.150,7973,United Kingdom,London,2026-12-16 18:51:00,2026-12-16 18:59:00,480,"))
        assertTrue("quoted hostname", body.contains("\"x, \"\"y\"\"\""))
        assertTrue("lost ping", body.contains("2,98.98.143.150,2026-12-16 18:51:03,lost,icmp,5,"))
        assertTrue(body.contains("1,5,98.98.143.150,2026-12-16 18:53:00,reconnect,9000,7973,7974,"))
    }

    @Test fun headerColumnCountsMatchRows() {
        val e = CsvExport(zone)
        val body = e.wholeDatabase(listOf(server), listOf(match), pings, disc).removePrefix(CsvWriter.BOM)
        val lines = body.split("\r\n")
        fun cols(l: String) = Regex(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)").split(l).size
        val serverIdx = lines.indexOf("# servers")
        assertEquals(e.serverHeader.size, cols(lines[serverIdx + 1]))
        assertEquals(e.serverHeader.size, cols(lines[serverIdx + 2]))
        val mIdx = lines.indexOf("# matches")
        assertEquals(e.matchHeader.size, cols(lines[mIdx + 2]))
    }

    @Test fun singleMatchSummary() {
        val csv = CsvExport(zone).singleMatch(match, server, pings, disc).removePrefix(CsvWriter.BOM)
        val lines = csv.split("\r\n")
        val i = lines.indexOf("# ping summary")
        assertEquals("samples,lost,min_ms,avg_ms,max_ms,median_ms", lines[i + 1])
        assertEquals("3,1,70,75,80,75", lines[i + 2])
        assertTrue(lines.contains("# disconnects"))
    }

    @Test fun fileNames() {
        assertEquals("codradar-match-5-20261216-1851.csv", CsvExport.matchFileName(match, zone))
        assertEquals("codradar-database-20261216-1851.csv", CsvExport.databaseFileName(t0, zone))
    }
}
