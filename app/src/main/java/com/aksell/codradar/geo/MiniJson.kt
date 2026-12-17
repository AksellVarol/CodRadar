package com.aksell.codradar.geo

/**
 * Minimal JSON reader (objects, arrays, strings, numbers, true/false/null) in pure Kotlin.
 * Used instead of org.json so the parsing code runs in plain JVM unit tests.
 * Objects -> LinkedHashMap<String, Any?>, arrays -> List<Any?>, numbers -> Double.
 */
class MiniJson private constructor(private val s: String) {
    private var i = 0

    companion object {
        fun parse(text: String): Any? {
            val p = MiniJson(text)
            p.ws()
            val v = p.value()
            p.ws()
            if (p.i != p.s.length) throw IllegalArgumentException("trailing data at ${p.i}")
            return v
        }
    }

    private fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }

    private fun value(): Any? {
        ws()
        if (i >= s.length) throw IllegalArgumentException("unexpected end")
        return when (s[i]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> str()
            't' -> lit("true", true)
            'f' -> lit("false", false)
            'n' -> lit("null", null)
            else -> num()
        }
    }

    private fun lit(w: String, v: Any?): Any? {
        if (!s.startsWith(w, i)) throw IllegalArgumentException("bad literal at $i")
        i += w.length
        return v
    }

    private fun num(): Double {
        val st = i
        while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
        return s.substring(st, i).toDoubleOrNull() ?: throw IllegalArgumentException("bad number at $st")
    }

    private fun str(): String {
        i++ // "
        val sb = StringBuilder()
        while (true) {
            if (i >= s.length) throw IllegalArgumentException("unterminated string")
            val c = s[i++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (i >= s.length) throw IllegalArgumentException("bad escape")
                    when (val e = s[i++]) {
                        'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000C')
                        'u' -> {
                            if (i + 4 > s.length) throw IllegalArgumentException("bad unicode escape")
                            sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4
                        }
                        else -> sb.append(e)
                    }
                }
                else -> sb.append(c)
            }
        }
    }

    private fun arr(): List<Any?> {
        i++
        val l = ArrayList<Any?>()
        ws()
        if (i < s.length && s[i] == ']') { i++; return l }
        while (true) {
            l += value(); ws()
            if (i >= s.length) throw IllegalArgumentException("unterminated array")
            when (s[i++]) { ',' -> continue; ']' -> return l; else -> throw IllegalArgumentException("bad array at ${i - 1}") }
        }
    }

    private fun obj(): Map<String, Any?> {
        i++
        val m = LinkedHashMap<String, Any?>()
        ws()
        if (i < s.length && s[i] == '}') { i++; return m }
        while (true) {
            ws()
            if (i >= s.length || s[i] != '"') throw IllegalArgumentException("expected key at $i")
            val k = str(); ws()
            if (i >= s.length || s[i++] != ':') throw IllegalArgumentException("expected : at ${i - 1}")
            m[k] = value(); ws()
            if (i >= s.length) throw IllegalArgumentException("unterminated object")
            when (s[i++]) { ',' -> continue; '}' -> return m; else -> throw IllegalArgumentException("bad object at ${i - 1}") }
        }
    }
}
