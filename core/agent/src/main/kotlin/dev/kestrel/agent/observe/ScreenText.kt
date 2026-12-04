package dev.kestrel.agent.observe

import dev.kestrel.commands.text.Normalizer

/**
 * How screen text goes into a request (design D8 of sub-project 5; spec 11.3): in double quotes, escaped so that it can
 * never close its quote or start a line of its own, and cut with "…".
 */
object ScreenText {
    /** A label is cut at 80 characters. */
    const val LABEL_LIMIT = 80

    /** A field's value and a message's text are cut at 300 characters. */
    const val VALUE_LIMIT = 300

    /** A row with the text of its children is cut at 120 characters. */
    const val ROW_LIMIT = 120

    private val SHORT_CLASSES = mapOf(
        "TextView" to "Text",
        "ImageView" to "Image",
        "RecyclerView" to "List",
        "ListView" to "List",
        "GridView" to "List",
    )

    /**
     * `\` becomes `\\`, `"` becomes `\"`, every line break ([Normalizer.lineBreakAt]: LF, CR, U+2028, U+2029, and CR LF
     * as one) becomes `\n` and a tab a space; every other hidden character ([Normalizer.isHidden]: control characters, format
     * characters such as the zero-width characters, the bidirectional controls and the Unicode tags, the other
     * default-ignorable code points such as the variation selectors, private-use characters and datamarking's mark) is
     * removed, as the fold removes it.
     */
    fun escape(text: String): String {
        val out = StringBuilder(text.length + 8)
        var index = 0
        while (index < text.length) {
            val point = text.codePointAt(index)
            val lineBreak = Normalizer.lineBreakAt(text, index)
            when {
                lineBreak > 0 -> out.append("\\n")
                point == '\\'.code -> out.append("\\\\")
                point == '"'.code -> out.append("\\\"")
                point == '\t'.code -> out.append(' ')
                Normalizer.isHidden(point) -> Unit
                else -> out.appendCodePoint(point)
            }
            index += if (lineBreak > 0) lineBreak else Character.charCount(point)
        }
        return out.toString()
    }

    /** The text that [escape] made [escaped] from, but for the tabs and hidden characters that it changed: `\n` is a line
     * break, and `\\` and `\"` are their characters. */
    fun unescape(escaped: String): String {
        val out = StringBuilder(escaped.length)
        var escapedNext = false
        for (char in escaped) {
            when {
                escapedNext -> {
                    out.append(if (char == 'n') '\n' else char)
                    escapedNext = false
                }
                char == '\\' -> escapedNext = true
                else -> out.append(char)
            }
        }
        return out.toString()
    }

    /** [text] cut at [limit] characters with "…", never inside a surrogate pair. */
    fun cut(text: String, limit: Int): String {
        if (text.length <= limit) return text
        var end = limit
        if (end > 0 && Character.isHighSurrogate(text[end - 1])) end--
        return text.substring(0, end).trimEnd() + "…"
    }

    fun quote(text: String, limit: Int): String = "\"" + bare(text, limit) + "\""

    /** [text] cut at [limit] and escaped, without quotes: an app's label, which a header and a result line show unquoted. */
    fun bare(text: String, limit: Int): String = escape(cut(text, limit))

    /**
     * [text] quoted and escaped, but never cut: the owner's own words, whose length his input bounds (design 7.3 of
     * sub-project 7), and a resumed goal's notes of what Kestrel did, which a cut could make wrong (design 7.6 of
     * sub-project 7).
     */
    fun quoteWhole(text: String): String = "\"" + escape(text) + "\""

    /**
     * An estimate of the tokens that a model's tokenizer makes of [text]: characters ÷ 3.5, or ÷ 2.5 for Cyrillic
     * characters, which a tokenizer joins less often, plus one token for each of datamarking's marks
     * ([Normalizer.DATAMARK]), rounded up. A tokenizer joins a space to the word after it, so the space costs only its
     * share of that word's token; the mark, a modifier letter that no word of its vocabulary starts with, is a token of
     * its own and leaves the word's token as it was. So each mark costs a whole token more than the space that it stands
     * for, and the observation's cap, the records block's budget and the search's budget count it (spec 11.3).
     */
    fun tokens(text: String): Int {
        var cyrillic = 0
        var marks = 0
        for (char in text) {
            if (char in '\u0400'..'\u04FF') {
                cyrillic++
            } else if (char == Normalizer.DATAMARK) {
                marks++
            }
        }
        return kotlin.math.ceil((text.length - cyrillic) / 3.5 + cyrillic / 2.5 + marks).toInt()
    }

    /**
     * The class's short name in an observation: `Button`, `Text`, `List`, `View` for none. An app can give its nodes any
     * class name, so only letters, digits, `_` and `$` stay, at most 80 of them, and the name can never start a line or
     * close a quote (review 3 I1).
     */
    fun shortClass(className: String?): String {
        val simple = className?.substringAfterLast('.')?.filter { it.isLetterOrDigit() || it == '_' || it == '$' }?.take(LABEL_LIMIT)
            ?.takeIf { it.isNotEmpty() } ?: return "View"
        return SHORT_CLASSES[simple] ?: simple
    }
}
