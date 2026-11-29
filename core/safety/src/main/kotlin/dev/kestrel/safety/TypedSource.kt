package dev.kestrel.safety

import dev.kestrel.commands.text.Normalizer
import dev.kestrel.screen.model.ScreenElement

/**
 * Where the text that an action types came from (spec 12.3), word by word: the owner's own words with the memory values
 * that the task used ([TaskSafety.knownWords]), and the untrusted texts that the task read ([ReadText]: its screens, the
 * lines that OCR read and the data tools' results). A placeholder stands for a vault value, which Kestrel took from such a
 * text and never from the owner. The safety check reads only [typesRequest], whether the text is his request (design D13
 * of sub-project 5); the evaluation's record of a run names the whole source (spec 16.5), never the text.
 */
enum class TypedSource(val wire: String) {
    /** A blank text, which clears the field and types nothing from anywhere (review 2 M6). */
    CLEARED("cleared"),

    /** Every word is the owner's or a used memory value's: typing his request. */
    OWNER("owner"),

    /** Every word is in a text that the task read, and at least one is not the owner's. */
    SCREEN("screen"),

    /** Every word is the owner's or read, and neither source holds all of them. */
    BOTH("both"),

    /** At least one word is neither the owner's nor in a text that the task read: the model's own words. */
    NEITHER("neither"),
    ;

    /** Whether typing the text types the owner's request: his words, or nothing. */
    val typesRequest: Boolean get() = this == CLEARED || this == OWNER

    companion object {
        /** The source of `type_text`'s [text] in [task], which has read [read]. */
        fun of(text: String, task: TaskSafety, read: ReadText = ReadText()): TypedSource {
            if (text.isBlank()) return CLEARED
            val known = task.knownWords
            val placeholders = Placeholders.PATTERN.findAll(text).map { Piece(owner = false, read = true) }.toList()
            val words = Normalizer.words(Placeholders.PATTERN.replace(text, " ")).map { Piece(it in known, read.holds(it)) }
            return of(placeholders + words)
        }

        /**
         * The source of `add_contact`'s [name] and [number] (design D19 of sub-project 6): each word of the name, and the
         * number's digits, which are his when they occur in a row among the digits of one of his texts or of the memory
         * values that the task used, and read when they occur in a row among those of one text that the task read.
         */
        fun ofContact(name: String, number: String, task: TaskSafety, read: ReadText = ReadText()): TypedSource {
            val known = task.knownWords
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
 * The untrusted texts that a task read, as the folded words and the digits that [TypedSource] compares: each screen that
 * it observed, the lines that OCR read and each data tool's result. It stays in memory for the task only, and toString
 * prints only counts.
 */
class ReadText {
    private val words = HashSet<String>()

    // The digits of each text that holds any, in their order.
    private val numbers = LinkedHashSet<String>()

    /** The task read [text]. */
    fun add(text: String) {
        words += Normalizer.words(text)
        TaskSafety.digitsOf(text).takeIf { it.isNotEmpty() }?.let(numbers::add)
    }

    /** Whether a text that the task read holds the folded [word]. */
    fun holds(word: String): Boolean = word in words

    /** Whether [digits] occur in a row among the digits of one text that the task read. */
    fun holdsDigits(digits: String): Boolean = numbers.any { digits in it }

    override fun toString(): String = "ReadText(words=${words.size}, numbers=${numbers.size})"
}
