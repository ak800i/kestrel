package dev.kestrel.screen.act

import dev.kestrel.screen.read.Labels

/** The rules by which two texts of a field count as the same. */
object FieldText {
    /** Exactly the same, except that web editors turn a space next to new words into a no-break space, or back. */
    fun same(shown: String, expected: String): Boolean = plain(shown) == plain(expected)

    /** Whether a field with the text [shown] holds the value [held] of a snapshot, whose spaces are tidied ([Labels.value]). */
    fun holds(shown: String, held: String): Boolean = Labels.value(shown).orEmpty() == Labels.value(held).orEmpty()

    /** The characters that a phone number field dials, without the spaces and brackets that it adds as it formats. */
    fun dialable(text: String): String = text.filter { it.isLetterOrDigit() || it in DIALABLE_MARKS }

    /**
     * Whether [text], as a field's node gave it, may be only the start of what the field holds: Android gives an app's views at
     * most 100,000 UTF-16 units, or one fewer where the cut would split a surrogate pair (`TextView.getTextForAccessibility`),
     * and does not say that it cut the text.
     */
    fun mayBeCut(text: String): Boolean = text.length >= SHORTEST_CUT

    private const val SHORTEST_CUT = 99_999

    internal fun plain(text: String): String = text.replace('\u00A0', ' ')

    private const val DIALABLE_MARKS = "+*#,;"
}

/**
 * What a field shows of an edit's result. Every value but [RESULT] is a change that such a field is known to make; a text
 * that none of them explains is not Kestrel's edit.
 */
internal enum class Shown {
    /** The result itself. */
    RESULT {
        override fun matches(edit: FieldEdit, shown: String) = FieldText.same(shown, edit.result)
    },

    /** A password field shows one dot for each character. */
    DOTS {
        override fun matches(edit: FieldEdit, shown: String) = shown.length == edit.result.length
    },

    /** A phone number field formats the number. */
    NUMBER {
        override fun matches(edit: FieldEdit, shown: String) = FieldText.dialable(shown) == FieldText.dialable(edit.result)
    },

    /** An editor may indent the new line that the edit started, and continue the list of the line before ([ListMarker]). */
    NEW_LINE {
        override fun matches(edit: FieldEdit, shown: String): Boolean {
            val lineStart = edit.start + edit.replacement.length
            val added = edit.addedBetween(edit.result.substring(0, lineStart), edit.result.substring(lineStart), shown) ?: return false
            return added.isBlankInLine() || ListMarker.at(edit.before.substring(0, edit.start).substringAfterLast('\n'))?.continuedBy(added) == true
        }
    },

    /** The clipboard's text, which Android does not let Kestrel read: some other text in place of the range, and all else unchanged. */
    PASTED {
        // Until the app pasted, the field shows its old text, which has the same shape while something is selected.
        override fun matches(edit: FieldEdit, shown: String) = !FieldText.same(shown, edit.before) &&
            !edit.addedBetween(edit.before.substring(0, edit.start), edit.before.substring(edit.end), shown).isNullOrEmpty()
    },
    ;

    abstract fun matches(edit: FieldEdit, shown: String): Boolean
}

private fun String.isBlankInLine(): Boolean = all { it == ' ' || it == '\t' }

/** What starts a line of a list: a bullet, or the [number] of a numbered list with the sign that follows it, as "2." or "2)". */
internal data class ListMarker(val sign: String, val number: Int? = null) {
    /** Whether [added], the start of the next line, is an indent and this list's next marker, and nothing else. */
    fun continuedBy(added: String): Boolean {
        val next = MARKER.matchEntire(added) ?: return false
        val marker = of(next)
        // An editor that leaves the numbers to a later display, as one for Markdown may, repeats the number.
        return marker == this || (number != null && marker == copy(number = number + 1))
    }

    companion object {
        // Up to 6 digits, so that every number fits.
        private val MARKER = Regex("[ \\t]*(?:([-*+\u2022\u25E6\u25AA\u2023\u2013])|(\\d{1,6})([.)]))[ \\t]+")

        /** The marker that [line] starts with, after its indent and before a space, or null. */
        fun at(line: String): ListMarker? = MARKER.matchAt(FieldText.plain(line), 0)?.let(::of)

        private fun of(match: MatchResult): ListMarker {
            val (bullet, number, sign) = match.destructured
            return if (bullet.isNotEmpty()) ListMarker(bullet) else ListMarker(sign, number.toInt())
        }
    }
}

/**
 * An edit of a field that holds [before]: [replacement] in place of its text from [start] until [end], then the selection.
 * Its one [result] is planned before the write, and [matches] judges the read-back.
 */
internal data class FieldEdit(
    val before: String,
    val start: Int,
    val end: Int,
    val replacement: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val shown: Shown = Shown.RESULT,
) {
    val result: String get() = before.substring(0, start) + replacement + before.substring(end)

    /** Whether a field that shows [text] shows this edit. */
    fun matches(text: String): Boolean = shown.matches(this, text)

    /** What [text] has between [prefix] and [suffix], or null when it does not start and end with them. */
    internal fun addedBetween(prefix: String, suffix: String, text: String): String? {
        val plain = FieldText.plain(text)
        val fits = plain.length >= prefix.length + suffix.length && plain.startsWith(FieldText.plain(prefix)) && plain.endsWith(FieldText.plain(suffix))
        return if (fits) plain.substring(prefix.length, plain.length - suffix.length) else null
    }

    override fun toString(): String = "FieldEdit(before=${before.length} characters, $start to $end, replacement=${replacement.length} characters, shown=$shown)"

    companion object {
        /**
         * The replacement of a range that was computed on [held], for a field that holds [now]; null when that is another text,
         * on which the range names other characters. A password field shows only dots, so there only the length counts.
         */
        fun replacing(
            now: String,
            held: String,
            start: Int,
            end: Int,
            replacement: String,
            selectionStart: Int = start + replacement.length,
            selectionEnd: Int = selectionStart,
            shown: Shown = Shown.RESULT,
        ): FieldEdit? {
            val same = if (shown == Shown.DOTS) now.length == held.length else FieldText.same(now, held)
            return if (same) FieldEdit(now, start, end, replacement, selectionStart, selectionEnd, shown) else null
        }

        /** [text] beside [held], a snapshot's value, at the start ([atStart]) or the end of [now]; null when that is another text. */
        fun adding(now: String, held: String, text: String, atStart: Boolean, shown: Shown = Shown.RESULT): FieldEdit? {
            if (!FieldText.holds(now, held)) return null
            val offset = if (atStart) 0 else now.length
            return FieldEdit(now, offset, offset, text, offset + text.length, offset + text.length, shown)
        }

        /** [text] in place of all of [now], which must still hold [held], a snapshot's value; null when it is another text. */
        fun whole(now: String, held: String, text: String, shown: Shown = Shown.RESULT): FieldEdit? {
            val same = if (shown == Shown.DOTS) now.length == held.length else FieldText.holds(now, held)
            return if (same) FieldEdit(now, 0, now.length, text, text.length, text.length, shown) else null
        }
    }
}
