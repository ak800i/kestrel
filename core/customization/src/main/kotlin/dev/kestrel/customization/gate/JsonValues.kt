package dev.kestrel.customization.gate

import dev.kestrel.customization.format.ValuesRead
import kotlin.math.abs

/**
 * Every value that a reader of JSON decodes from a text (spec 22.3.3; plan 8F, "Changes to the design" 9): each string,
 * key or value, after its escapes are read, and each number as the digits that a reader decodes, as lines in the text's
 * order, each object member's key beside its value and an array's items side by side on the line of their key, as
 * [dev.kestrel.customization.format.FrontMatterValues] groups a front matter's. It reads strict JSON (RFC 8259) in one
 * pass without building a tree, so that a duplicate key hides none of its values and no nesting overflows a stack, and
 * gives [ValuesRead.Unreadable] for a text that is no JSON, so that the gate fails closed. [ValuesRead.Values.escapes]
 * counts the escapes that decode to a character which the source does not show (`\u`, `\b`, `\f`).
 */
object JsonValues {
    // Beyond this exponent a number's digits are no secret's, and its plain form could be huge: it stays as written.
    private const val PLAIN_SCALE = 1_000
    private val NUMBER = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")

    fun of(text: String): ValuesRead = try {
        Reader(text).read()
    } catch (e: NotJson) {
        ValuesRead.Unreadable
    }

    private class NotJson : Exception()

    // What the reader expects next.
    private enum class Expect { VALUE, FIRST_VALUE_OR_END, FIRST_KEY_OR_END, KEY, COLON, NEXT_OR_END }

    // One open object or array: an object's nodes are its keys and values in turn.
    private class Frame(val mapping: Boolean) {
        var key = true
    }

    private class Reader(private val text: String) {
        private var at = 0
        private val lines = mutableListOf<List<String>>()
        private var line = mutableListOf<String>()
        private val frames = ArrayList<Frame>()
        private var escapes = 0

        fun read(): ValuesRead.Values {
            var expect = Expect.VALUE
            var done = false
            while (true) {
                skipSpace()
                if (at == text.length) break
                if (done) throw NotJson()
                val char = text[at]
                expect = when (expect) {
                    Expect.VALUE -> value(char)
                    Expect.FIRST_VALUE_OR_END -> if (char == ']') close() else value(char)
                    Expect.FIRST_KEY_OR_END -> if (char == '}') close() else key(char)
                    Expect.KEY -> key(char)
                    Expect.COLON -> {
                        if (char != ':') throw NotJson()
                        at++
                        Expect.VALUE
                    }
                    Expect.NEXT_OR_END -> when (char) {
                        ',' -> {
                            at++
                            if (frames.last().mapping) Expect.KEY else Expect.VALUE
                        }
                        '}', ']' -> close()
                        else -> throw NotJson()
                    }
                }
                done = frames.isEmpty() && expect == Expect.NEXT_OR_END
            }
            if (!done) throw NotJson()
            end()
            return ValuesRead.Values(lines, escapes)
        }

        // A value at [char]: a scalar takes its place, an object or an array opens.
        private fun value(char: Char): Expect = when (char) {
            '{', '[' -> {
                val frame = frames.lastOrNull()
                // An object's own members are lines of their own; an array's items join the line of the key before it.
                if (char == '{' || frame == null || (frame.mapping && frame.key)) end()
                frames += Frame(mapping = char == '{')
                at++
                if (char == '{') Expect.FIRST_KEY_OR_END else Expect.FIRST_VALUE_OR_END
            }
            '"' -> scalar(string())
            't' -> literal("true")
            'f' -> literal("false")
            'n' -> literal("null")
            else -> scalar(number())
        }

        private fun key(char: Char): Expect {
            if (char != '"') throw NotJson()
            place(string())
            return Expect.COLON
        }

        private fun scalar(value: String?): Expect {
            place(value)
            return Expect.NEXT_OR_END
        }

        private fun literal(word: String): Expect {
            if (!text.startsWith(word, at)) throw NotJson()
            at += word.length
            return scalar(null)
        }

        private fun close(): Expect {
            val frame = frames.removeLastOrNull() ?: throw NotJson()
            if (text[at] != (if (frame.mapping) '}' else ']')) throw NotJson()
            at++
            end()
            frames.lastOrNull()?.let { if (it.mapping) it.key = !it.key }
            return Expect.NEXT_OR_END
        }

        // A node takes its slot in its frame: an object's key starts a line, and its value or an array's item joins it.
        private fun place(value: String?) {
            val frame = frames.lastOrNull()
            if (frame != null && frame.mapping && frame.key) end()
            if (value != null) line += value
            if (frame == null || (frame.mapping && !frame.key)) end()
            if (frame != null && frame.mapping) frame.key = !frame.key
        }

        private fun end() {
            if (line.isNotEmpty()) lines += line
            line = mutableListOf()
        }

        private fun skipSpace() {
            while (at < text.length && text[at] in " \t\n\r") at++
        }

        // The string at [at], its escapes read.
        private fun string(): String {
            at++
            val out = StringBuilder()
            while (true) {
                if (at >= text.length) throw NotJson()
                val char = text[at++]
                when {
                    char == '"' -> return out.toString()
                    char < ' ' -> throw NotJson()
                    char != '\\' -> out.append(char)
                    else -> out.append(escape())
                }
            }
        }

        private fun escape(): Char {
            if (at >= text.length) throw NotJson()
            return when (val char = text[at++]) {
                '"', '\\', '/' -> char
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'b' -> '\b'.also { escapes++ }
                'f' -> '\u000C'.also { escapes++ }
                'u' -> {
                    val hex = text.substring(at, minOf(at + 4, text.length))
                    if (hex.length != 4 || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) throw NotJson()
                    at += 4
                    escapes++
                    hex.toInt(16).toChar()
                }
                else -> throw NotJson()
            }
        }

        // The number at [at] as the digits that a reader decodes: a plain form without an exponent.
        private fun number(): String {
            val match = NUMBER.matchAt(text, at) ?: throw NotJson()
            at = match.range.last + 1
            val decimal = match.value.toBigDecimalOrNull() ?: return match.value
            return if (abs(decimal.scale()) <= PLAIN_SCALE) decimal.toPlainString() else match.value
        }
    }
}
