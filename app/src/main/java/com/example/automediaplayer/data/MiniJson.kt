package com.example.automediaplayer.data

/**
 * v0.9.8 · 极简 JSON 解析器（纯 JVM，不依赖 org.json）。
 *
 * 为什么不用 `org.json`：电台清单的解析需要能在普通 JVM 单测里跑，
 * 而 Android 单元测试里的 `org.json` 是空桩（调用即抛异常）。这里只实现
 * RFC 8259 的子集，足够解析 assets 中的电台清单与自定义电台偏好：
 * 对象 / 数组 / 字符串（含 `\"`、`\\`、`\n`、`\uXXXX` 转义）/ 数字 / true / false / null。
 *
 * 解析结果：Map<String, Any?>、List<Any?>、String、Double、Boolean、null。
 * 非法输入统一抛 [IllegalArgumentException]，由调用方回退为空列表。
 */
internal object MiniJson {

    fun parse(text: String): Any? = Reader(text).parseDocument()

    private class Reader(private val text: String) {
        private var index = 0

        fun parseDocument(): Any? {
            skipWhitespace()
            val value = readValue()
            skipWhitespace()
            if (index != text.length) fail("unexpected trailing content")
            return value
        }

        private fun readValue(): Any? {
            skipWhitespace()
            if (index >= text.length) fail("unexpected end of input")
            return when (val c = text[index]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> if (c == '-' || c in '0'..'9') readNumber() else fail("unexpected '$c'")
            }
        }

        private fun readObject(): Map<String, Any?> {
            expect('{')
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                index++
                return map
            }
            while (true) {
                skipWhitespace()
                val key = readString()
                skipWhitespace()
                expect(':')
                map[key] = readValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    '}' -> {
                        index++
                        return map
                    }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        private fun readArray(): List<Any?> {
            expect('[')
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                index++
                return list
            }
            while (true) {
                list.add(readValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    ']' -> {
                        index++
                        return list
                    }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        private fun readString(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                if (index >= text.length) fail("unterminated string")
                val c = text[index++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (index >= text.length) fail("unterminated escape")
                        when (val escaped = text[index++]) {
                            '"', '\\', '/' -> sb.append(escaped)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> sb.append(readUnicodeEscape())
                            else -> fail("bad escape \\$escaped")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun readUnicodeEscape(): Char {
            if (index + 4 > text.length) fail("bad unicode escape")
            var code = 0
            repeat(4) {
                val digit = Character.digit(text[index++], 16)
                if (digit < 0) fail("bad unicode escape")
                code = code * 16 + digit
            }
            return code.toChar()
        }

        private fun readNumber(): Double {
            val start = index
            if (peek() == '-') index++
            while (index < text.length && (text[index].isDigit() || text[index] in ".eE+-")) index++
            return text.substring(start, index).toDoubleOrNull() ?: fail("bad number")
        }

        private fun readLiteral(literal: String, value: Any?): Any? {
            if (!text.startsWith(literal, index)) fail("expected $literal")
            index += literal.length
            return value
        }

        private fun skipWhitespace() {
            while (index < text.length && text[index].isWhitespace()) index++
        }

        private fun peek(): Char = if (index < text.length) text[index] else fail("unexpected end")

        private fun expect(c: Char) {
            if (peek() != c) fail("expected '$c'")
            index++
        }

        private fun fail(message: String): Nothing =
            throw IllegalArgumentException("MiniJson: $message at $index")
    }
}
