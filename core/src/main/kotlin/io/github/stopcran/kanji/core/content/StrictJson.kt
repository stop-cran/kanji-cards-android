package io.github.stopcran.kanji.core.content

import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.ByteBuffer

/**
 * RFC 8259 JSON reader for package contract files (#68): rejects duplicate object keys at any depth, non-standard
 * constants (NaN, Infinity), comments, trailing commas, a byte-order mark and invalid UTF-8. Numbers keep their source
 * text so that only integer syntax counts as an integer, matching the reference consumer's `type(value) is int`.
 */
internal object StrictJson {
    sealed interface Value
    data class Obj(val fields: Map<String, Value>) : Value
    data class Arr(val items: List<Value>) : Value
    data class Str(val value: String) : Value
    data class Num(val text: String) : Value {
        /** The value if written as an integer that fits a Long; null for fractions, exponents or overflow. */
        val integer: Long? get() = if (text.any { it == '.' || it == 'e' || it == 'E' }) null else text.toLongOrNull()
    }
    data class Bool(val value: Boolean) : Value
    data object Null : Value

    private const val MAX_DEPTH = 64

    fun parse(bytes: ByteArray, what: String): Value {
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            throw ContentException("$what is not valid UTF-8", e)
        }
        val reader = Reader(text, what)
        val value = reader.value(0)
        reader.end()
        return value
    }

    private class Reader(private val s: String, private val what: String) {
        private var i = 0

        fun end() {
            skipWhitespace()
            if (i != s.length) fail("unexpected trailing data")
        }

        fun value(depth: Int): Value {
            if (depth > MAX_DEPTH) fail("nesting is too deep")
            skipWhitespace()
            if (i >= s.length) fail("unexpected end")
            return when (s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> Str(string())
                't' -> literal("true", Bool(true))
                'f' -> literal("false", Bool(false))
                'n' -> literal("null", Null)
                else -> number()
            }
        }

        private fun obj(depth: Int): Obj {
            i++
            val fields = LinkedHashMap<String, Value>()
            skipWhitespace()
            if (peek() == '}') {
                i++
                return Obj(fields)
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') fail("expected a field name")
                val key = string()
                skipWhitespace()
                expect(':')
                if (fields.put(key, value(depth + 1)) != null) fail("duplicate field '$key'")
                skipWhitespace()
                when (next()) {
                    ',' -> continue
                    '}' -> return Obj(fields)
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        private fun arr(depth: Int): Arr {
            i++
            val items = ArrayList<Value>()
            skipWhitespace()
            if (peek() == ']') {
                i++
                return Arr(items)
            }
            while (true) {
                items += value(depth + 1)
                skipWhitespace()
                when (next()) {
                    ',' -> continue
                    ']' -> return Arr(items)
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        private fun string(): String {
            i++
            val out = StringBuilder()
            while (true) {
                val c = next()
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> out.append(escape())
                    c < ' ' -> fail("control character in string")
                    else -> out.append(c)
                }
            }
        }

        private fun escape(): Char = when (val c = next()) {
            '"', '\\', '/' -> c
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                if (i + HEX_DIGITS > s.length) fail("truncated escape")
                val hex = s.substring(i, i + HEX_DIGITS)
                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) fail("invalid escape")
                i += HEX_DIGITS
                hex.toInt(HEX_RADIX).toChar()
            }
            else -> fail("invalid escape")
        }

        private fun number(): Num {
            val start = i
            if (peek() == '-') i++
            when {
                peek() == '0' -> i++
                peek() in '1'..'9' -> digits()
                else -> fail("unexpected character")
            }
            if (peek() == '.') {
                i++
                if (peek() !in '0'..'9') fail("invalid number")
                digits()
            }
            if (peek() == 'e' || peek() == 'E') {
                i++
                if (peek() == '+' || peek() == '-') i++
                if (peek() !in '0'..'9') fail("invalid number")
                digits()
            }
            return Num(s.substring(start, i))
        }

        private fun digits() {
            while (peek() in '0'..'9') i++
        }

        private fun <T : Value> literal(word: String, value: T): T {
            if (!s.startsWith(word, i)) fail("unexpected character")
            i += word.length
            return value
        }

        private fun skipWhitespace() {
            while (i < s.length && s[i] in JSON_WHITESPACE) i++
        }

        private fun peek(): Char = if (i < s.length) s[i] else END

        private fun next(): Char {
            if (i >= s.length) fail("unexpected end")
            return s[i++]
        }

        private fun expect(c: Char) {
            if (next() != c) fail("expected '$c'")
        }

        private fun fail(message: String): Nothing = throw ContentException("$what: invalid JSON at offset $i: $message")

        private companion object {
            const val END = '\u0000'
            const val JSON_WHITESPACE = " \t\n\r"
            const val HEX_DIGITS = 4
            const val HEX_RADIX = 16
        }
    }
}
