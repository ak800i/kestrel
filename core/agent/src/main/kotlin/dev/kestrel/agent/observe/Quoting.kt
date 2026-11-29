package dev.kestrel.agent.observe

import dev.kestrel.commands.text.Normalizer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * How untrusted text goes into a request (design D13 of sub-project 6; spec 11.3): every quoted text that is not the
 * owner's own words, which come from the screen, a notification, an SMS, a contact, a calendar, an e-mail, a web page, the
 * model's own earlier texts or Kestrel's earlier notes. It always quotes through [ScreenText]. Every hidden character
 * ([Normalizer.isHidden]: zero-width characters, bidirectional controls, tags, control characters and [MARK]) is removed
 * from the text first, in both modes, before the redactor reads it, so that the redactor, the safety rules' fold and the
 * model see the same characters and no text can fake the mark. With [marked] off, this is the one difference from
 * [ScreenText]'s quoting of the raw text, and it shows only where a hidden character stood. With [marked] on
 * (datamarking), after the redaction, the cut and the escaping, every run of separators ([Normalizer.isSpace]:
 * whitespace and the blanks that show as spaces) becomes one [MARK]. The owner's own words never go through it
 * (`OwnerLines` quotes them). Two texts of the model's own stay unmarked and do not go through it, as spec 11.3 says:
 * `StepResult`'s detail, which is not quoted, and a recorded routine step's typed text and arguments in the routine
 * maker's request, which the reply's value must match as the model wrote them. Marks exist only in what goes to the
 * model: a marked text that leaves a request for the owner, the activity log, a record or memory goes through [unmarked].
 */
data class Quoting(val marked: Boolean) {
    /** [text] as the redactor and the model read it: without any hidden character, in both modes. */
    fun clean(text: String): String = Normalizer.visible(text)

    /** Untrusted [text] that is not redacted yet: cleaned, redacted by [redact], then cut at [limit], escaped, marked and quoted. */
    fun untrusted(text: String, limit: Int, redact: (String) -> String): String = quote(redact(clean(text)), limit)

    /** Untrusted text that needs no redaction or was redacted already: cleaned, cut at [limit], escaped, marked and quoted. */
    fun quote(text: String, limit: Int): String = mark(ScreenText.quote(clean(text), limit))

    /** As [quote], but never cut: Kestrel's notes of what it did, which a cut could make wrong (`ScreenText.quoteWhole`). */
    fun quoteWhole(text: String): String = mark(ScreenText.quoteWhole(clean(text)))

    /** As [quote] without the quotes, for an app's label, which a header and a result line escape without quotes. */
    fun bare(text: String, limit: Int): String = mark(ScreenText.bare(clean(text), limit))

    /**
     * [text] with each [MARK] as one space when marking is on: the form of a marked text outside a request. A mark stands
     * only for a run of separators, so this is the text with each such run as one space. Without marking [text] stays as it
     * is.
     */
    fun unmarked(text: String): String = if (marked) text.replace(MARK, ' ') else text

    /**
     * The model's [arguments] with each [MARK] in every string, also inside arrays and objects, as one space when marking
     * is on: the model sometimes copies marked text, and Kestrel never types, speaks, compares or stores a mark. A run of
     * marks becomes a run of spaces, because a field's text must stay as the model wrote it. Without marking they stay as
     * they are, a mark of the model's own included.
     */
    fun unmarkedArguments(arguments: JsonObject): JsonObject = if (marked) unmarkedJson(arguments) as JsonObject else arguments

    /**
     * [shown], a label that an observation quoted and escaped already and that a routine recorded without marks, with every
     * run of separators inside its quotes as one [MARK] when marking is on, by the rule of every other quoted text. Its
     * words outside the quotes, such as `id`, are Kestrel's own, and it is never escaped again.
     */
    fun markQuoted(shown: String): String {
        if (!marked) return shown
        val out = StringBuilder(shown.length)
        var start = 0
        var quoted = false
        var escaped = false
        shown.forEachIndexed { index, char ->
            when {
                escaped -> escaped = false
                char == '\\' -> escaped = true
                char == '"' -> {
                    out.append(segment(shown.substring(start, index), quoted)).append('"')
                    quoted = !quoted
                    start = index + 1
                }
            }
        }
        return out.append(segment(shown.substring(start), quoted)).toString()
    }

    private fun segment(text: String, quoted: Boolean): String = if (quoted) mark(text) else text

    private fun unmarkedJson(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.mapValues { (_, value) -> unmarkedJson(value) })
        is JsonArray -> JsonArray(element.map(::unmarkedJson))
        is JsonPrimitive -> if (element.isString && MARK in element.content) JsonPrimitive(element.content.replace(MARK, ' ')) else element
    }

    // Every run of separators becomes one mark.
    private fun mark(text: String): String {
        if (!marked) return text
        val out = StringBuilder(text.length)
        var inRun = false
        for (char in text) {
            val space = Normalizer.isSpace(char)
            if (!space) out.append(char) else if (!inRun) out.append(MARK)
            inRun = space
        }
        return out.toString()
    }

    companion object {
        /** Datamarking's mark, U+02C6 MODIFIER LETTER CIRCUMFLEX ACCENT, a hidden character that the safety check's fold deletes. */
        const val MARK = Normalizer.DATAMARK

        val OFF = Quoting(marked = false)
    }
}
