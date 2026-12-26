package dev.kestrel.safety

import dev.kestrel.commands.text.Normalizer
import dev.kestrel.screen.model.ScreenElement

/**
 * Where the text that an action types came from (spec 12.3), word by word: the owner's own words with the memory values
 * that the task used ([TaskSafety.knownWords]), and the untrusted texts that went to the model ([ReadText]). Kestrel's own
 * sentences, such as the task message's date, a result line's words or a record's ledger line, and the model's earlier
 * words, such as a record's answer, are neither. A placeholder stands for a vault value,
 * which Kestrel took from an untrusted text and never from the owner. The safety check reads only [typesRequest], whether
 * the text is his request (design D13 of sub-project 5), so a text from any other source asks in standard mode; the
 * evaluation's record of a run names the whole source (spec 16.5), never the text.
 */
enum class TypedSource(val wire: String) {
    /** A blank text, which clears the field and types nothing from anywhere (review 2 M6). */
    CLEARED("cleared"),

    /** Every word is the owner's or a used memory value's: typing his request. */
    OWNER("owner"),

    /** Every word is in an untrusted text that went to the model, and at least one is not the owner's. */
    SCREEN("screen"),

    /** Every word is the owner's or in an untrusted text, and neither source holds all of them. */
    BOTH("both"),

    /** At least one word is neither the owner's nor in an untrusted text: the model's own, which may repeat Kestrel's. */
    NEITHER("neither"),
    ;

    /** Whether typing the text types the owner's request: his words, or nothing. */
    val typesRequest: Boolean get() = this == CLEARED || this == OWNER

    companion object {
        /** The source of `type_text`'s [text] in [task], by its owner's words and its untrusted texts ([TaskSafety.read]). */
        fun of(text: String, task: TaskSafety): TypedSource {
            if (text.isBlank()) return CLEARED
            val known = task.knownWords
            val read = task.read
            val placeholders = Placeholders.PATTERN.findAll(text).map { Piece(owner = false, read = true) }.toList()
            val words = Normalizer.words(Placeholders.PATTERN.replace(text, " ")).map { Piece(it in known, read.holds(it)) }
            return of(placeholders + words)
        }

        /**
         * The source of `add_contact`'s [name] and [number] (design D19 of sub-project 6): each word of the name, and the
         * number's digits, which are his when they occur in a row among the digits of one of his texts or of the memory
         * values that the task used, and read when they occur in a row among those of one of its untrusted texts.
         */
        fun ofContact(name: String, number: String, task: TaskSafety): TypedSource {
            val known = task.knownWords
            val read = task.read
            val words = Normalizer.words(name).map { Piece(it in known, read.holds(it)) }.ifEmpty { listOf(Piece(owner = false, read = false)) }
            val digits = TaskSafety.digitsOf(number)
            val his = task.owner.digits + task.memoryValues.map(TaskSafety::digitsOf)
            val numbered = Piece(digits.isNotEmpty() && his.any { digits in it }, digits.isNotEmpty() && read.holdsDigits(digits))
            return of(words + numbered)
        }

        private fun of(pieces: List<Piece>): TypedSource = when {
            pieces.isEmpty() -> NEITHER
            pieces.all { it.owner } -> OWNER
            pieces.all { it.read } -> SCREEN
            pieces.all { it.owner || it.read } -> BOTH
            else -> NEITHER
        }
    }

    // One word, placeholder or number of a typed text, and the sources that hold it.
    private class Piece(val owner: Boolean, val read: Boolean)
}

/**
 * The kind of field that an action types into, for the evaluation's record (spec 16.5): a search, URL or address field,
 * which composes no message ([ContextRules.notMessageField], the rule that a compose screen reads), or any other field.
 */
enum class FieldKind(val wire: String) {
    SEARCH("search"),
    MESSAGE("message"),
    ;

    companion object {
        fun of(element: ScreenElement): FieldKind = if (ContextRules.notMessageField(element)) SEARCH else MESSAGE
    }
}

/**
 * The untrusted texts that went to the model in a task's requests, as the folded words and the digits that [TypedSource]
 * compares: each untrusted text that the run's quoting quoted into them (spec 11.3 and 16.5), which are the screens'
 * labels, values and titles, the lines that OCR read, the data tools' fields, the apps' labels, the route notes' labels,
 * and inside the records block and a resumed goal's message the texts that Kestrel's own lines quote, such as a data
 * note's values and a ledger line's labels. The owner's words, Kestrel's own sentences, the model's earlier words (its
 * answers, its questions, its checklist's items) and a result line's own words are never among them. It stays in memory
 * for the task only ([TaskSafety.read]), and toString prints only counts.
 */
class ReadText private constructor(
    private val words: Set<String>,
    // The digits of each text that holds any, in their order.
    private val numbers: Set<String>,
) {
    /** These texts and the untrusted [texts] that went to the model too. */
    operator fun plus(texts: Collection<String>): ReadText = ReadText(
        words + texts.flatMap(Normalizer::words),
        numbers + texts.map(TaskSafety::digitsOf).filter { it.isNotEmpty() },
    )

    /** Whether an untrusted text holds the folded [word]. */
    fun holds(word: String): Boolean = word in words

    /** Whether [digits] occur in a row among the digits of one untrusted text. */
    fun holdsDigits(digits: String): Boolean = numbers.any { digits in it }

    internal fun recordWords(): Set<String> = words

    internal fun recordNumbers(): Set<String> = numbers

    override fun equals(other: Any?): Boolean = other is ReadText && other.words == words && other.numbers == numbers

    override fun hashCode(): Int = words.hashCode() * 31 + numbers.hashCode()

    override fun toString(): String = "ReadText(words=${words.size}, numbers=${numbers.size})"

    companion object {
        /** No text went to the model yet. */
        val NONE = ReadText(emptySet(), emptySet())

        internal fun restore(words: Set<String>, numbers: Set<String>): ReadText = ReadText(words, numbers)
    }
}
