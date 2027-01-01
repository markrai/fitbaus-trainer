// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

internal class HistoryFormatException(message: String) : IllegalArgumentException(message)

internal fun historyRequire(ok: Boolean, message: String) {
    if (!ok) throw HistoryFormatException(message)
}

internal object HistoryJson {
    fun parse(bytes: ByteArray): Any? {
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw HistoryFormatException("Invalid UTF-8")
        }
        return Parser(text).parse()
    }

    private class Parser(private val text: String) {
        private var at = 0

        fun parse(): Any? {
            val value = value(0)
            space()
            historyRequire(at == text.length, "Trailing JSON content")
            return value
        }

        private fun space() {
            while (at < text.length) {
                when (text[at]) {
                    ' ', '\t', '\r', '\n' -> at++
                    else -> return
                }
            }
        }

        private fun take(c: Char): Boolean {
            space()
            if (at >= text.length || text[at] != c) return false
            at++
            return true
        }

        private fun expect(c: Char) {
            historyRequire(take(c), "Invalid JSON punctuation")
        }

        private fun value(depth: Int): Any? {
            historyRequire(depth <= 64, "JSON nesting limit exceeded")
            space()
            historyRequire(at < text.length, "Unexpected end of JSON")
            return when (text[at]) {
                '{' -> {
                    at++
                    val map = linkedMapOf<String, Any?>()
                    if (!take('}')) {
                        do {
                            space()
                            val key = string()
                            historyRequire(!map.containsKey(key), "Duplicate JSON property")
                            expect(':')
                            map[key] = value(depth + 1)
                        } while (take(','))
                        expect('}')
                    }
                    map
                }
                '[' -> {
                    at++
                    val list = ArrayList<Any?>()
                    if (!take(']')) {
                        do { list.add(value(depth + 1)) } while (take(','))
                        expect(']')
                    }
                    list
                }
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                '-', in '0'..'9' -> number()
                else -> throw HistoryFormatException("Invalid JSON token")
            }
        }

        private fun literal(token: String, result: Any?): Any? {
            historyRequire(text.startsWith(token, at), "Invalid JSON literal")
            at += token.length
            return result
        }

        private fun string(): String {
            historyRequire(at < text.length && text[at++] == '"', "Expected JSON string")
            val start = at
            while (at < text.length) {
                val c = text[at++]
                if (c == '"') return text.substring(start, at - 1)
                if (c < ' ') throw HistoryFormatException("Unescaped JSON control character")
                if (c == '\\') {
                    val out = StringBuilder().append(text, start, at - 1)
                    at--
                    return escapedString(out)
                }
            }
            throw HistoryFormatException("Unterminated JSON string")
        }

        private fun escapedString(out: StringBuilder): String {
            while (at < text.length) {
                val c = text[at++]
                if (c == '"') return out.toString()
                if (c < ' ') throw HistoryFormatException("Unescaped JSON control character")
                if (c != '\\') {
                    out.append(c)
                    continue
                }
                historyRequire(at < text.length, "Incomplete JSON escape")
                when (val escaped = text[at++]) {
                    '"', '\\', '/' -> out.append(escaped)
                    'b' -> out.append('\b')
                    'f' -> out.append('\u000c')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    'u' -> {
                        historyRequire(at + 4 <= text.length, "Incomplete Unicode escape")
                        val hex = text.substring(at, at + 4)
                        historyRequire(hex.all { it in "0123456789abcdefABCDEF" }, "Invalid Unicode escape")
                        out.append(hex.toInt(16).toChar())
                        at += 4
                    }
                    else -> throw HistoryFormatException("Invalid JSON escape")
                }
            }
            throw HistoryFormatException("Unterminated JSON string")
        }

        private fun digit(): Boolean = at < text.length && text[at] in '0'..'9'

        private fun digits() {
            historyRequire(digit(), "Missing JSON digits")
            while (digit()) at++
        }

        private fun number(): Number {
            val start = at
            if (text[at] == '-') at++
            historyRequire(digit(), "Invalid JSON number")
            if (text[at] == '0') at++ else digits()
            var integer = true
            if (at < text.length && text[at] == '.') {
                integer = false
                at++
                digits()
            }
            if (at < text.length && text[at] in "eE") {
                integer = false
                at++
                if (at < text.length && text[at] in "+-") at++
                digits()
            }
            val token = text.substring(start, at)
            if (integer) token.toLongOrNull()?.let { return it }
            val parsed = token.toDoubleOrNull()
            historyRequire(parsed != null && parsed.isFinite(), "Non-finite JSON number")
            return requireNotNull(parsed)
        }
    }
}

internal fun Any?.historyObject(): Map<*, *> =
    this as? Map<*, *> ?: throw HistoryFormatException("Expected JSON object")

internal fun Any?.historyArray(): List<*> =
    this as? List<*> ?: throw HistoryFormatException("Expected JSON array")

internal fun Any?.historyString(): String =
    (this as? String)?.takeIf { it.isNotBlank() } ?: throw HistoryFormatException("Expected nonempty string")

internal fun Any?.historySecond(): Long =
    (this as? Long)?.takeIf { it in 0..9007199254740991L }
        ?: throw HistoryFormatException("Invalid integer key or count")
