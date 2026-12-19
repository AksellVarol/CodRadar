package com.aksell.codradar.engine

/** Parses the tab separated text produced by native cr_flows_dump(). Bad lines are skipped. */
object FlowDump {
    fun parse(text: String): FlowDumpResult {
        val flows = ArrayList<FlowSnapshot>()
        val gaps = ArrayList<GapEvent>()
        val dns = ArrayList<DnsName>()
        var stats: NativeStats? = null
        val probes = ArrayList<ProbePayload>()

        for (line in text.split('\n')) {
            if (line.isEmpty()) continue
            val p = line.split('\t')
            try {
                when (p[0]) {
                    "F" -> if (p.size >= 19) flows += FlowSnapshot(
                        id = p[1].toLong(), proto = p[2].toInt(),
                        srcIp = p[3], srcPort = p[4].toInt(), dstIp = p[5], dstPort = p[6].toInt(),
                        bytesOut = p[7].toLong(), bytesIn = p[8].toLong(),
                        pktsOut = p[9].toLong(), pktsIn = p[10].toLong(),
                        firstMs = p[11].toLong(), lastMs = p[12].toLong(),
                        firstOutMs = p[13].toLong(), firstInMs = p[14].toLong(), lastInMs = p[15].toLong(),
                        maxGapMs = p[16].toLong(), closedMs = p[17].toLong(),
                        host = p[18].takeIf { it != "-" && it.isNotEmpty() },
                        sig = if (p.size >= 20) p[19].toIntOrNull() ?: 0 else 0   // v0.1.3 column
                    )
                    "G" -> if (p.size >= 4) gaps += GapEvent(p[1].toLong(), p[2].toLong(), p[3].toLong())
                    "D" -> if (p.size >= 3) dns += DnsName(p[1], p[2])
                    "P" -> if (p.size >= 5) hex(p[3])?.let { probes += ProbePayload(p[1], p[2].toInt(), it, p[4].toLong()) }
                    "S" -> if (p.size >= 5) stats = NativeStats(p[1].toLong(), p[2].toInt(), p[3].toLong(), p[4].toLong())
                }
            } catch (e: NumberFormatException) {
                // skip malformed line
            }
        }
        return FlowDumpResult(flows, gaps, dns, stats, probes)
    }

    fun hex(s: String): ByteArray? {
        if (s.length % 2 != 0 || s.isEmpty()) return null
        val out = ByteArray(s.length / 2)
        for (i in out.indices) {
            val v = s.substring(2 * i, 2 * i + 2).toIntOrNull(16) ?: return null
            out[i] = v.toByte()
        }
        return out
    }

    fun toHex(b: ByteArray): String = b.joinToString("") { String.format(java.util.Locale.US, "%02x", it.toInt() and 0xFF) }
}
