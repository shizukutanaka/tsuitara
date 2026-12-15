package dev.tsuitara.data

import java.math.BigDecimal
import java.math.BigInteger

object MiniJson {
    private const val MAX_DEPTH = 64

    fun parse(input: String): Any? {
        val parser = Parser(input)
        val value = parser.parseValue()
        parser.skipWhitespace()
        if (!parser.atEnd()) throw IllegalArgumentException("Unexpected trailing JSON at offset ${parser.position}")
        return value
    }

    fun stringify(value: Any?): String {
        val out = StringBuilder()
        writeValue(out, value)
        return out.toString()
    }

    private fun writeValue(out: StringBuilder, value: Any?, depth: Int = 0) {
        if (depth >= MAX_DEPTH) throw IllegalArgumentException("JSON nesting too deep")
        when (value) {
            null -> out.append("null")
            is String -> writeString(out, value)
            is Boolean -> out.append(if (value) "true" else "false")
            is Int, is Long, is BigInteger -> out.append(value.toString())
            is BigDecimal -> out.append(value.toString())
            is Float, is Double -> {
                val number = (value as Number).toDouble()
                if (!number.isFinite()) throw IllegalArgumentException("JSON numbers must be finite")
                out.append(value.toString())
            }
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((key, child) in value) {
                    if (key !is String) throw IllegalArgumentException("JSON object keys must be strings")
                    if (!first) out.append(',')
                    first = false
                    writeString(out, key)
                    out.append(':')
                    writeValue(out, child, depth + 1)
                }
                out.append('}')
            }
            is List<*> -> {
                out.append('[')
                value.forEachIndexed { index, child ->
                    if (index > 0) out.append(',')
                    writeValue(out, child, depth + 1)
                }
                out.append(']')
            }
            else -> throw IllegalArgumentException("Unsupported JSON value: ${value.javaClass.name}")
        }
    }

    private fun writeString(out: StringBuilder, value: String) {
        out.append('"')
        var index = 0
        while (index < value.length) {
            val ch = value[index]
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> when {
                    ch < ' ' -> writeUnicodeEscape(out, ch)
                    Character.isHighSurrogate(ch) -> {
                        if (index + 1 < value.length && Character.isLowSurrogate(value[index + 1])) {
                            out.append(ch).append(value[index + 1])
                            index++
                        } else {
                            writeUnicodeEscape(out, ch)
                        }
                    }
                    Character.isLowSurrogate(ch) -> writeUnicodeEscape(out, ch)
                    else -> out.append(ch)
                }
            }
            index++
        }
        out.append('"')
    }

    private fun writeUnicodeEscape(out: StringBuilder, ch: Char) {
        out.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
    }

    private class Parser(private val input: String) {
        var position: Int = 0
            private set

        fun atEnd(): Boolean = position >= input.length

        fun skipWhitespace() {
            while (position < input.length && input[position].isWhitespace()) position++
        }

        fun parseValue(depth: Int = 0): Any? {
            if (depth >= MAX_DEPTH) fail("JSON nesting too deep")
            skipWhitespace()
            if (atEnd()) fail("Unexpected end of JSON")
            return when (input[position]) {
                '{' -> parseObject(depth + 1)
                '[' -> parseArray(depth + 1)
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> fail("Unexpected JSON character")
            }
        }

        private fun parseObject(depth: Int): Map<String, Any?> {
            expect('{')
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (consume('}')) return result
            while (true) {
                skipWhitespace()
                if (atEnd() || input[position] != '"') fail("Expected object key")
                val key = parseString()
                skipWhitespace()
                expect(':')
                result[key] = parseValue(depth)
                skipWhitespace()
                if (consume('}')) return result
                expect(',')
            }
        }

        private fun parseArray(depth: Int): List<Any?> {
            expect('[')
            val result = mutableListOf<Any?>()
            skipWhitespace()
            if (consume(']')) return result
            while (true) {
                result.add(parseValue(depth))
                skipWhitespace()
                if (consume(']')) return result
                expect(',')
            }
        }

        private fun parseString(): String {
            expect('"')
            val out = StringBuilder()
            while (!atEnd()) {
                when (val ch = input[position++]) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (atEnd()) fail("Unterminated escape")
                        when (val escaped = input[position++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (position + 4 > input.length) fail("Short unicode escape")
                                val hex = input.substring(position, position + 4)
                                out.append(hex.toIntOrNull(16)?.toChar() ?: fail("Bad unicode escape"))
                                position += 4
                            }
                            else -> fail("Unsupported escape: $escaped")
                        }
                    }
                    else -> {
                        if (ch < ' ') fail("Unescaped control character in string")
                        out.append(ch)
                    }
                }
            }
            fail("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = position
            consume('-')
            if (atEnd() || !input[position].isDigit()) fail("Bad number")
            if (input[position] == '0') {
                position++
                if (!atEnd() && input[position].isDigit()) fail("Leading zero in number")
            } else {
                while (!atEnd() && input[position].isDigit()) position++
            }
            var floating = false
            if (!atEnd() && input[position] == '.') {
                floating = true
                position++
                if (atEnd() || !input[position].isDigit()) fail("Missing digits after decimal point")
                while (!atEnd() && input[position].isDigit()) position++
            }
            if (!atEnd() && (input[position] == 'e' || input[position] == 'E')) {
                floating = true
                position++
                if (!atEnd() && (input[position] == '+' || input[position] == '-')) position++
                if (atEnd() || !input[position].isDigit()) fail("Missing exponent digits")
                while (!atEnd() && input[position].isDigit()) position++
            }
            val text = input.substring(start, position)
            return if (floating) {
                try {
                    val decimal = BigDecimal(text)
                    if (text.startsWith("-") && decimal.compareTo(BigDecimal.ZERO) == 0) -0.0 else decimal
                } catch (_: NumberFormatException) {
                    fail("Bad floating point number")
                }
            } else {
                text.toLongOrNull() ?: BigInteger(text)
            }
        }

        private fun <T> parseLiteral(literal: String, value: T): T {
            if (!input.startsWith(literal, position)) fail("Expected $literal")
            position += literal.length
            return value
        }

        private fun expect(ch: Char) {
            if (atEnd() || input[position] != ch) fail("Expected '$ch'")
            position++
        }

        private fun consume(ch: Char): Boolean {
            if (!atEnd() && input[position] == ch) {
                position++
                return true
            }
            return false
        }

        private fun fail(message: String): Nothing =
            throw IllegalArgumentException("$message at offset $position")
    }
}
