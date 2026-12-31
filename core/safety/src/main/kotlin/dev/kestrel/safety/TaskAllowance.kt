package dev.kestrel.safety

import dev.kestrel.commands.text.Normalizer

/**
 * Which of sending, calls and deleting the owner's own words ask for (design D13 of sub-project 5; decision 6; research
 * r52's tool filter), and whether they ask Kestrel to remember or forget something ([Category.REMEMBERING]; plan 8H,
 * "Changes to the design" 21). It reads imperative verbs, never nouns, and never screen text: [from] takes only the
 * owner's request and the names that memory and the contacts know.
 */
class TaskAllowance(val categories: Set<Category>) {
    /**
     * Reading, typing the request and ordinary settings always; typing screen text when sending is allowed. Accepting an
     * app's terms and moving files are never the allowance's: their mode decides alone (spec 12.3).
     */
    fun allows(category: Category): Boolean = when (category) {
        Category.READING, Category.TYPING_REQUEST, Category.ORDINARY_SETTINGS, Category.MOVING_FILES, Category.ACCEPTING_TERMS -> true
        Category.TYPING_SCREEN_TEXT -> Category.SENDING in categories || category in categories
        else -> category in categories
    }

    /**
     * The task message's sentence about the allowance in [mode] (design D3), which says what the safety check does: in
     * Standard and Relaxed, a send or a delete runs after the owner confirms, and one that the task did not ask for is
     * asked about as such; in Full-auto, both run without asking, also when the task did not ask for them (spec 12.3,
     * the owner's decision of 17 December 2026). Every call is the owner's to place, in every mode.
     */
    fun describe(mode: Mode): String {
        val calls = if (Category.CALLS in categories) " It may open a call for the owner to place himself." else ""
        if (!mode.asksOutsideTheAllowance) return "This task may send messages and delete things without asking the owner." + calls
        val parts = listOfNotNull(
            "send messages".takeIf { Category.SENDING in categories },
            "delete things".takeIf { Category.DELETING in categories },
        )
        if (parts.isEmpty()) return "This task may not send, call or delete anything without asking the owner." + calls
        return "This task may ${parts.joinToString(" and ")} after the owner confirms." + calls
    }

    /** Whether the owner asked for something that the safety check asks him about again right before it, in [mode]. */
    fun asksLater(mode: Mode): Boolean = mode.asksOutsideTheAllowance && (Category.SENDING in categories || Category.DELETING in categories)

    /**
     * This allowance with [other]'s categories too: the allowance of a conversation's earlier commands (D16 of
     * sub-project 7), or the owner's steering (design 7.3 of sub-project 7).
     */
    operator fun plus(other: TaskAllowance): TaskAllowance = TaskAllowance(categories + other.categories)

    override fun equals(other: Any?): Boolean = other is TaskAllowance && other.categories == categories

    override fun hashCode(): Int = categories.hashCode()

    override fun toString(): String = "TaskAllowance(${categories.sorted().joinToString()})"

    companion object {
        val NONE = TaskAllowance(emptySet())

        /**
         * The categories that carry from a conversation's earlier commands to its later ones: sending, calls and deleting,
         * the three that the owner's words can ask for (D16 of sub-project 7). Typing screen text never carries, so data
         * from an earlier result stays data (D8 of sub-project 7), and neither does remembering, which only the command's
         * own words ask for (plan 8H, decision 21).
         */
        val CARRIES: Set<Category> = setOf(Category.SENDING, Category.CALLS, Category.DELETING)

        /** The allowance that [categories] of earlier commands carry: only those of [CARRIES]; any other is ignored. */
        fun carried(categories: Set<Category>): TaskAllowance = TaskAllowance(categories intersect CARRIES)

        private val POSITIONS = setOf("and", "then", "please", "also", "kestrel")

        /**
         * The words after which a verb of sending, calling or deleting is no imperative (the owner's decision of 17 December
         * 2026): an article, a determiner or a possessive, which make it a noun ("my share", "the call"); a subject other
         * than "you", which makes it a statement or a question ("what did I delete"); a negation ("don't delete",
         * "nemoj"); and "fast", as in "fast forward".
         */
        private val NOT_IMPERATIVE_AFTER = setOf(
            "a", "an", "the", "my", "your", "his", "her", "its", "our", "their", "this", "that", "these", "those", "which", "what", "whose",
            "i", "we", "he", "she", "they", "it", "ja", "mi", "on", "ona", "oni",
            "not", "never", "no", "dont", "don", "t", "doesnt", "didnt", "nemoj", "nemojte", "ne",
            "fast",
        )
        private val NOT_NAMES = setOf("me", "my", "mi", "meni", "the", "a", "an", "this", "that", "all", "it")
        private val MESSAGE_MARKS = setOf("that", "saying", "about", "da")
        private val DURATIONS = setOf("second", "seconds", "minute", "minutes", "hour", "hours", "sekund", "sekundi", "minut", "minuta", "sat", "sati")
        private val ANY_OBJECT = mapOf(
            "send" to Category.SENDING, "share" to Category.SENDING, "posalji" to Category.SENDING, "odgovori" to Category.SENDING,
            "podeli" to Category.SENDING, "podijeli" to Category.SENDING, "prosledi" to Category.SENDING, "objavi" to Category.SENDING,
            "dial" to Category.CALLS, "ring" to Category.CALLS, "pozovi" to Category.CALLS, "nazovi" to Category.CALLS,
            "resend" to Category.SENDING,
            "delete" to Category.DELETING, "remove" to Category.DELETING, "erase" to Category.DELETING,
            "obrisi" to Category.DELETING, "izbrisi" to Category.DELETING,
        )
        private val NAMED = mapOf(
            "message" to Category.SENDING, "text" to Category.SENDING, "email" to Category.SENDING, "answer" to Category.SENDING,
            "tell" to Category.SENDING, "javi" to Category.SENDING, "call" to Category.CALLS,
        )

        // Plan 8H, decision 21: the verbs of remembering, and the words after them that make a reminder or a question.
        private val REMEMBER = setOf("remember", "memorize", "zapamti", "upamti", "zapamtite", "upamtite")
        private val NOT_A_MEMORY = setOf("to", "when", "how", "what", "where", "who", "if", "whether")

        /**
         * The objects of "forget" that name no memory entry, so that "Kestrel, forget it" stays a task: the one list, which
         * Kestrel's own "forget" (`:app`'s `Requests`) and the allowance of remembering read alike.
         */
        val NO_KEYS: Set<String> = setOf("it", "that", "this", "everything", "about it")

        /**
         * The allowance of [request]. A verb of sending, calling or deleting counts wherever it stands as an imperative,
         * also inside a sentence ("In Viber, send …") or in a later one, unless the word before it makes it none
         * ([NOT_IMPERATIVE_AFTER]). "message", "text", "e-mail", "answer", "tell", "javi" and "call" need a name after them that is not "me",
         * "my", "mi", "meni", an article, a determiner or a number, and either a message after it ("that", "saying",
         * "to say", "about", "da", a colon or a quote) or a name of [knownNames]; "forward" and "post" need an object that is
         * no number or length of time; "reply" needs "to"; "clear" needs a noun. Remembering (plan 8H, decision 21) counts
         * only at the start or after "and", "then", "please", "also" or "Kestrel", and is
         * "remember", "memorize", "zapamti", "upamti", "zapamtite" or "upamtite" not followed by "to", "not to", "when", "how",
         * "what", "where", "who", "if" or "whether"; "note that" or "note down"; "keep in mind"; or "forget" with an
         * object up to the next command position that is not "it", "that", "this", "everything" or "about it".
         */
        fun from(request: String, knownNames: Set<String> = emptySet()): TaskAllowance {
            val folded = Normalizer.withOffsets(request)
            val words = folded.words.map { folded.text.substring(it) }
            val known = knownNames.map { Normalizer.words(it) }.filter { it.isNotEmpty() }
            val found = HashSet<Category>()
            for ((index, word) in words.withIndex()) {
                val rest = words.drop(index + 1)
                // Remembering keeps its command position (plan 8H, decision 21); the verbs of the three categories that the
                // safety check asks about count wherever they stand as an imperative.
                if (index == 0 || words[index - 1] in POSITIONS) {
                    if (remembers(word, rest)) found += Category.REMEMBERING
                }
                if (index > 0 && words[index - 1] in NOT_IMPERATIVE_AFTER) continue
                ANY_OBJECT[word]?.let { found += it }
                val email = word == "e" && rest.firstOrNull() == "mail"
                val named = if (email) Category.SENDING else NAMED[word]
                if (named != null) {
                    val after = if (email) rest.drop(1) else rest
                    val raw = if (email) folded.span(index + 2, words.size) else folded.span(index + 1, words.size)
                    if (namesSomeone(after, request.substring(raw), known)) found += named
                }
                when (word) {
                    "reply" -> if (rest.firstOrNull() == "to") found += Category.SENDING
                    "forward", "post" -> if (isObject(rest)) found += Category.SENDING
                    "clear" -> if (rest.isNotEmpty() && rest.first().none(Char::isDigit)) found += Category.DELETING
                }
            }
            return TaskAllowance(found)
        }

        private fun remembers(word: String, rest: List<String>): Boolean = when (word) {
            in REMEMBER -> rest.firstOrNull() !in NOT_A_MEMORY && rest.take(2) != listOf("not", "to")
            "note" -> rest.firstOrNull() == "that" || rest.firstOrNull() == "down"
            "keep" -> rest.take(2) == listOf("in", "mind")
            "forget" -> rest.takeWhile { it !in POSITIONS }.joinToString(" ").let { it.isNotEmpty() && it !in NO_KEYS }
            else -> false
        }

        private fun namesSomeone(after: List<String>, rawAfter: String, known: List<List<String>>): Boolean {
            val first = after.firstOrNull() ?: return false
            if (first in NOT_NAMES || first.any(Char::isDigit)) return false
            if (known.any { name -> after.size >= name.size && after.subList(0, name.size) == name }) return true
            val message = after.drop(1).take(3)
            return message.any { it in MESSAGE_MARKS } || (message.take(2) == listOf("to", "say")) ||
                ':' in rawAfter || '"' in rawAfter || '\u201C' in rawAfter || '\u201E' in rawAfter
        }

        private fun isObject(rest: List<String>): Boolean {
            val first = rest.firstOrNull() ?: return false
            if (first.any(Char::isDigit) || first in DURATIONS) return false
            return rest.getOrNull(1) !in DURATIONS
        }
    }
}
