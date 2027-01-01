package com.corejbh.pocketcorelite.archive

import java.io.IOException

/**
 * Just enough JSON for the answers of a web service: objects become maps, arrays
 * lists, numbers and words strings. Android's own parser does not exist in plain
 * unit tests, and these answers are small.
 */
internal object Json {
    fun parse(text: String): Any? {
        val reader = Reader(text)
        val value = reader.value(0)
        reader.space()
        if (reader.at < text.length) reader.fail()
        return value
    }

    /** The object in [body], or an empty one when the body is something else. */
    fun fields(body: ByteArray): Map<*, *> = try {
        parse(String(body, Charsets.UTF_8)) as? Map<*, *> ?: emptyMap<String, Any?>()
    } catch (error: IOException) {
        emptyMap<String, Any?>()
    }

    fun quote(text: String): String = buildString {
        append('"')
        for (c in text) when {
            c == '"' || c == '\\' -> append('\\').append(c)
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }

    private class Reader(val text: String) {
        var at = 0

        fun fail(): Nothing = throw IOException("not valid JSON at $at")

        fun space() {
            while (at < text.length && text[at] in " \t\r\n") at++
        }

        private fun next(): Char = if (at < text.length) text[at++] else fail()

        fun value(depth: Int): Any? {
            if (depth > 50) fail()
            space()
            return when (if (at < text.length) text[at] else fail()) {
                '{' -> {
                    at++
                    val map = LinkedHashMap<String, Any?>()
                    while (true) {
                        space()
                        val c = next()
                        if (c == '}' && map.isEmpty()) break
                        if (c != '"') fail()
                        val key = string()
                        space()
                        if (next() != ':') fail()
                        map[key] = value(depth + 1)
                        space()
                        when (next()) {
                            ',' -> continue
                            '}' -> break
                            else -> fail()
                        }
                    }
                    map
                }
                '[' -> {
                    at++
                    val list = ArrayList<Any?>()
                    space()
                    if (at < text.length && text[at] == ']') at++ else while (true) {
                        list.add(value(depth + 1))
                        space()
                        when (next()) {
                            ',' -> continue
                            ']' -> break
                            else -> fail()
                        }
                    }
                    list
                }
                '"' -> {
                    at++
                    string()
                }
                else -> {
                    val start = at
                    while (at < text.length && (text[at].isLetterOrDigit() || text[at] in "+-.")) at++
                    if (at == start) fail()
                    text.substring(start, at).takeIf { it != "null" }
                }
            }
        }

        private fun string(): String = buildString {
            while (true) {
                when (val c = next()) {
                    '"' -> break
                    '\\' -> when (val e = next()) {
                        'n' -> append('\n')
                        't' -> append('\t')
                        'r' -> append('\r')
                        'b' -> append('\b')
                        'f' -> append('\u000c')
                        'u' -> {
                            if (at + 4 > text.length) fail()
                            append((text.substring(at, at + 4).toIntOrNull(16) ?: fail()).toChar())
                            at += 4
                        }
                        else -> append(e)
                    }
                    else -> append(c)
                }
            }
        }
    }
}
