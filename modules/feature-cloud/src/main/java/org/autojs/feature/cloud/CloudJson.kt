package org.autojs.feature.cloud

/**
 * Minimal JSON parse/stringify for the cloud-control wire protocol.
 * Pure JVM, no Android / third-party dependency (same rationale as
 * HidJson in feature-hid: ticking cloud must not add library size),
 * so the protocol layer is unit-testable on the JVM.
 *
 * Parsed values: Map<String, Any?> / List<Any?> / String / Double /
 * Boolean / null. Numbers keep Double precision; protocol fields that
 * need exact longs (ts, timeoutMs, expireAt) are read via [longOf]
 * which is exact for values below 2^53 (epoch ms and durations are).
 */
object CloudJson {

    class ParseException(message: String) : Exception(message)

    fun parse(text: String): Any? {
        val cursor = Cursor(text)
        val value = cursor.readValue()
        cursor.skipWs()
        if (!cursor.atEnd()) throw ParseException("trailing characters at ${cursor.pos}")
        return value
    }

    fun parseObject(text: String): Map<String, Any?> {
        val value = parse(text)
        @Suppress("UNCHECKED_CAST")
        return value as? Map<String, Any?>
            ?: throw ParseException("root is not a JSON object")
    }

    fun stringify(value: Any?): String = buildString { appendValue(value) }

    private fun StringBuilder.appendValue(value: Any?) {
        when (value) {
            null -> append("null")
            is String -> append(quote(value))
            is Boolean -> append(value.toString())
            is Int, is Long, is Short, is Byte -> append(value.toString())
            is Double -> append(
                when {
                    value.isNaN() || value.isInfinite() -> "null"
                    value == value.toLong().toDouble() && kotlin.math.abs(value) < 1e15 ->
                        value.toLong().toString()
                    else -> value.toString()
                },
            )
            is Float -> appendValue(value.toDouble())
            is Number -> append(value.toString())
            is Map<*, *> -> {
                append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) append(',')
                    first = false
                    append(quote(k.toString())).append(':')
                    appendValue(v)
                }
                append('}')
            }
            is Iterable<*> -> {
                append('[')
                var first = true
                for (item in value) {
                    if (!first) append(',')
                    first = false
                    appendValue(item)
                }
                append(']')
            }
            is Array<*> -> appendValue(value.asList())
            else -> append(quote(value.toString()))
        }
    }

    fun quote(value: String): String = buildString(value.length + 2) {
        append('"')
        for (c in value) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
    }

    // ---- typed accessors over parsed objects ---------------------------

    fun stringOf(map: Map<String, Any?>, key: String): String? = map[key] as? String

    fun longOf(map: Map<String, Any?>, key: String): Long? =
        (map[key] as? Number)?.toLong()

    fun doubleOf(map: Map<String, Any?>, key: String): Double? =
        (map[key] as? Number)?.toDouble()

    fun booleanOf(map: Map<String, Any?>, key: String): Boolean? = map[key] as? Boolean

    @Suppress("UNCHECKED_CAST")
    fun objectOf(map: Map<String, Any?>, key: String): Map<String, Any?>? =
        map[key] as? Map<String, Any?>

    fun stringListOf(map: Map<String, Any?>, key: String): List<String> =
        (map[key] as? List<*>)?.mapNotNull { it as? String } ?: emptyList()

    private class Cursor(private val text: String) {
        var pos: Int = 0
            private set

        fun atEnd(): Boolean = pos >= text.length

        fun skipWs() {
            while (pos < text.length && text[pos].isWhitespace()) pos++
        }

        private fun fail(message: String): Nothing =
            throw ParseException("$message at $pos")

        fun readValue(): Any? {
            skipWs()
            if (atEnd()) fail("unexpected end of input")
            return when (text[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> readNumber()
            }
        }

        private fun readLiteral(literal: String, value: Any?): Any? {
            if (!text.regionMatches(pos, literal, 0, literal.length)) {
                fail("invalid literal, expected $literal")
            }
            pos += literal.length
            return value
        }

        private fun readObject(): Map<String, Any?> {
            pos++ // {
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (!atEnd() && text[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWs()
                if (atEnd() || text[pos] != '"') fail("expected object key")
                val key = readString()
                skipWs()
                if (atEnd() || text[pos] != ':') fail("expected ':'")
                pos++
                map[key] = readValue()
                skipWs()
                if (atEnd()) fail("unterminated object")
                when (text[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        private fun readArray(): List<Any?> {
            pos++ // [
            val list = ArrayList<Any?>()
            skipWs()
            if (!atEnd() && text[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list += readValue()
                skipWs()
                if (atEnd()) fail("unterminated array")
                when (text[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        private fun readString(): String {
            pos++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) fail("unterminated string")
                val c = text[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (atEnd()) fail("unterminated escape")
                        when (val e = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) fail("bad \\u escape")
                                val hex = text.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: fail("bad \\u escape")
                                pos += 4
                                // Surrogate pair: combine when followed by \uDC00-\uDFFF.
                                if (code in 0xD800..0xDBFF &&
                                    pos + 6 <= text.length &&
                                    text[pos] == '\\' && text[pos + 1] == 'u'
                                ) {
                                    val low = text.substring(pos + 2, pos + 6).toIntOrNull(16)
                                    if (low != null && low in 0xDC00..0xDFFF) {
                                        pos += 6
                                        sb.appendCodePoint(
                                            0x10000 + ((code - 0xD800) shl 10) + (low - 0xDC00),
                                        )
                                    } else {
                                        sb.append(code.toChar())
                                    }
                                } else {
                                    sb.append(code.toChar())
                                }
                            }
                            else -> fail("invalid escape \\$e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun readNumber(): Double {
            val start = pos
            if (!atEnd() && text[pos] == '-') pos++
            while (!atEnd() && text[pos].isDigit()) pos++
            if (!atEnd() && text[pos] == '.') {
                pos++
                while (!atEnd() && text[pos].isDigit()) pos++
            }
            if (!atEnd() && (text[pos] == 'e' || text[pos] == 'E')) {
                pos++
                if (!atEnd() && (text[pos] == '+' || text[pos] == '-')) pos++
                while (!atEnd() && text[pos].isDigit()) pos++
            }
            if (pos == start) fail("invalid value")
            return text.substring(start, pos).toDoubleOrNull()
                ?: fail("invalid number")
        }
    }
}
