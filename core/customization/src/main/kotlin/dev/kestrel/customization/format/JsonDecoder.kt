package dev.kestrel.customization.format

import kotlin.math.abs

/** A JSON scalar as a reader decodes it (spec 22.3.3). toString prints only its kind and length. */
internal sealed interface JsonScalar {
    /** A string, its escapes read. */
    data class Text(val text: String) : JsonScalar {
        override fun toString(): String = "Text(${text.length} chars)"
    }

    /** A number as the digits that a reader decodes: its plain form without an exponent, when that form stays small. */
    data class Number(val digits: String) : JsonScalar {
        override fun toString(): String = "Number(${digits.length} chars)"
    }

    /** `true`, `false` or `null`, as written. */
    data class Literal(val word: String) : JsonScalar
}

/** What [JsonDecoder] reads from a text, one node at a time in the text's order. */
internal interface JsonSink {
    /** An object ([mapping]) or an array opens. */
    fun open(mapping: Boolean)

    /** The innermost object ([mapping]) or array closes. */
    fun close(mapping: Boolean)

    /** An object member's key, its escapes read; its value follows. */
    fun key(key: String)

    fun scalar(value: JsonScalar)
}

/**
 * The one strict JSON reader of a skill folder's files (RFC 8259; spec 22.3.3; plan 8F): what the write gate reads
 * ([JsonValues]) and what enters a prompt ([SkillFileText]) are the same decoded nodes. It reads in one pass without
 * building a tree, so that a duplicate key hides none of its values and no nesting overflows a stack.
 */
internal object JsonDecoder {
    // Beyond this exponent a number's digits are no secret's, and its plain form could be huge: it stays as written.
    private const val PLAIN_SCALE = 1_000
    private val NUMBER = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")

    /**
     * [text]'s nodes into [sink], and how many escapes decode to a character which the source does not show (`\u`, `\b`,
     * `\f`); null when [text] is no JSON, after which [sink] holds only part of it and must be dropped.
     */
    fun read(text: String, sink: JsonSink): Int? = try {
        Reader(text, sink).read()
    } catch (e: NotJson) {
        null
    }

    private class NotJson : Exception()

    // What the reader expects next.
    private enum class Expect { VALUE, FIRST_VALUE_OR_END, FIRST_KEY_OR_END, KEY, COLON, NEXT_OR_END }

    private class Reader(private val text: String, private val sink: JsonSink) {
        private var at = 0

        // Whether each open node is an object.
        private val frames = ArrayList<Boolean>()
        private var escapes = 0

        fun read(): Int {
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
                            if (frames.last()) Expect.KEY else Expect.VALUE
                        }
                        '}', ']' -> close()
                        else -> throw NotJson()
                    }
                }
                done = frames.isEmpty() && expect == Expect.NEXT_OR_END
            }
            if (!done) throw NotJson()
            return escapes
        }

        // A value at [char]: a scalar, or an object or an array that opens.
        private fun value(char: Char): Expect = when (char) {
            '{', '[' -> {
                val mapping = char == '{'
                frames += mapping
                sink.open(mapping)
                at++
                if (mapping) Expect.FIRST_KEY_OR_END else Expect.FIRST_VALUE_OR_END
            }
            '"' -> scalar(JsonScalar.Text(string()))
            't' -> literal("true")
            'f' -> literal("false")
            'n' -> literal("null")
            else -> scalar(JsonScalar.Number(number()))
        }

        private fun key(char: Char): Expect {
            if (char != '"') throw NotJson()
            sink.key(string())
            return Expect.COLON
        }

        private fun scalar(value: JsonScalar): Expect {
            sink.scalar(value)
            return Expect.NEXT_OR_END
        }

        private fun literal(word: String): Expect {
            if (!text.startsWith(word, at)) throw NotJson()
            at += word.length
            return scalar(JsonScalar.Literal(word))
        }

        private fun close(): Expect {
            val mapping = frames.removeLastOrNull() ?: throw NotJson()
            if (text[at] != (if (mapping) '}' else ']')) throw NotJson()
            at++
            sink.close(mapping)
            return Expect.NEXT_OR_END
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
