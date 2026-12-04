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
 *
 * It also tells the evaluation's record of a run which texts the model read as untrusted (spec 16.5). A run's quoting is
 * [collecting] into its own [QuotedTexts], which keeps each untrusted text that it quotes until a text that goes to the
 * model holds it as a whole unit. [quote], [quoteWhole], [bare] and [untrusted] quote untrusted texts. A line that
 * Kestrel or the model wrote, such as a record's ledger line, its answer or a checklist's item, is data too and goes
 * through [quoteWritten], which quotes and marks it in the same way but keeps only the untrusted texts that Kestrel's own
 * line quotes inside it. The owner's words, Kestrel's own sentences and a result line's own words never go through it,
 * so none of them is ever read.
 */
class Quoting private constructor(val marked: Boolean, private val collector: QuotedTexts?) {
    constructor(marked: Boolean) : this(marked, null)

    /** This quoting, which also keeps each text that it quotes in [into]. */
    fun collecting(into: QuotedTexts): Quoting = Quoting(marked, into)

    /** [text] as the redactor and the model read it: without any hidden character, in both modes. */
    fun clean(text: String): String = Normalizer.visible(text)

    /** Untrusted [text] that is not redacted yet: cleaned, redacted by [redact], then cut at [limit], escaped, marked and quoted. */
    fun untrusted(text: String, limit: Int, redact: (String) -> String): String = quote(redact(clean(text)), limit)

    /** Untrusted text that needs no redaction or was redacted already: cleaned, cut at [limit], escaped, marked and quoted. */
    fun quote(text: String, limit: Int): String = "\"" + untrustedUnit(ScreenText.cut(clean(text), limit), quoted = true) + "\""

    /** As [quote], but never cut: an untrusted text that a cut could make wrong, such as a screen's title in a routine. */
    fun quoteWhole(text: String): String = "\"" + untrustedUnit(clean(text), quoted = true) + "\""

    /** As [quote] without the quotes, for an app's label, which a header and a result line escape without quotes. */
    fun bare(text: String, limit: Int): String = untrustedUnit(ScreenText.cut(clean(text), limit), quoted = false)

    /**
     * A line that [by] wrote, quoted as data exactly as [quote] quotes it when [limit] is set and as [quoteWhole] does when
     * it is null: cleaned, cut, escaped, marked and quoted. Kestrel's line puts each untrusted text that it holds in quotes,
     * so only those texts are kept as untrusted; nothing of a line of the model's is (spec 16.5).
     */
    fun quoteWritten(text: String, limit: Int?, by: WrittenBy): String {
        val cut = clean(text).let { if (limit == null) it else ScreenText.cut(it, limit) }
        val inner = mark(ScreenText.escape(cut))
        if (by == WrittenBy.KESTREL) {
            collector?.add(inner, quoted = true, texts = Quotes.parts(cut).filter { it.quoted }.map { ScreenText.unescape(it.text) })
        }
        return "\"" + inner + "\""
    }

    // An untrusted text that is cut already, as it goes into a request: escaped and marked, and kept by the collector as the
    // text that Kestrel quoted, before the escaping, inside quotes when it is [quoted].
    private fun untrustedUnit(cut: String, quoted: Boolean): String =
        mark(ScreenText.escape(cut)).also { collector?.add(it, quoted, listOf(cut)) }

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
    fun markQuoted(shown: String): String = Quotes.parts(shown).joinToString("") { part ->
        if (!part.quoted) {
            part.text
        } else {
            "\"" + mark(part.text).also { collector?.add(it, quoted = true, texts = listOf(ScreenText.unescape(part.text))) } + if (part.closed) "\"" else ""
        }
    }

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
            if (!space) {
                out.append(char)
            } else if (!inRun) {
                out.append(MARK)
            }
            inRun = space
        }
        return out.toString()
    }

    override fun equals(other: Any?): Boolean = other is Quoting && other.marked == marked && other.collector === collector

    override fun hashCode(): Int = marked.hashCode()

    override fun toString(): String = "Quoting(marked=$marked, collecting=${collector != null})"

    companion object {
        /** Datamarking's mark, U+02C6 MODIFIER LETTER CIRCUMFLEX ACCENT, a hidden character that the safety check's fold deletes. */
        const val MARK = Normalizer.DATAMARK

        val OFF = Quoting(marked = false)
    }
}
