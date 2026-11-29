package dev.kestrel.safety

import dev.kestrel.commands.text.Normalizer
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenTree

/**
 * An e-mail's recipient field (design D14 of sub-project 5): To, or a copy, Cc or Bcc. [of] is the one rule that tells
 * such a field, which the safety check, the e-mail's question, the self-chat rule and the agent's opening of a collapsed
 * Cc and Bcc (`EmailCopies`) all read.
 */
enum class RecipientField(val word: String) {
    TO("to"),
    CC("cc"),
    BCC("bcc"),
    ;

    val isCopy: Boolean get() = this != TO

    companion object {
        /** The field whose [word] is [name], in small letters, such as a `mailto:` link's parameter; null for any other. */
        fun named(name: String?): RecipientField? = entries.firstOrNull { it.word == name }

        /**
         * The recipient field that [element] is: an editable field whose view ID, or else whose hint (or label), folds
         * (spec 9.6) to To, Cc or Bcc; null for any other element.
         */
        fun of(element: ScreenElement): RecipientField? {
            if (!element.editable) return null
            return listOf(ScreenTree.idName(element.viewId), element.hint ?: element.label)
                .firstNotNullOfOrNull { name -> name?.let { named(Normalizer.normalize(it)) } }
        }
    }
}

/**
 * The addresses and names in the text of an e-mail's recipient fields (design D14 of sub-project 5), as the model reads
 * the text, without its hidden characters ([Normalizer.visible]). The self-chat rule and the e-mail's question read the
 * fields by this one rule. The text splits into parts at commas and semicolons, and each part into tokens at separators
 * ([Normalizer.isSpace]). A token with "@" is an address only as a whole, also inside "<" and ">", so that
 * "x\u02C6me@d.org" or "x!me@d.org" never yields "me@d.org"; any other token holds a name when it has letters other than
 * the fields' words To, Cc and Bcc.
 */
internal object EmailRecipients {
    val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val NOT_LETTERS = Regex("[^\\p{L}]+")

    /** A part between commas or semicolons: its whole [addresses], and whether it holds a name ([named]). */
    class Part(val addresses: List<String>, val named: Boolean)

    /** The parts of [text], or null when a token with "@" is no whole address. */
    fun parts(text: String): List<Part>? = Normalizer.visible(text).split(',', ';').map { part ->
        val addresses = mutableListOf<String>()
        var named = false
        for (token in tokens(part)) {
            if ('@' in token) {
                addresses += token.removeSurrounding("<", ">").takeIf { EMAIL.matches(it) } ?: return null
            } else if (token.split(NOT_LETTERS).any { it.isNotEmpty() && RecipientField.named(it.lowercase()) == null }) {
                named = true
            }
        }
        Part(addresses, named)
    }

    private fun tokens(part: String): List<String> = buildList {
        val token = StringBuilder()
        for (char in part + ' ') {
            if (!Normalizer.isSpace(char)) {
                token.append(char)
            } else if (token.isNotEmpty()) {
                add(token.toString())
                token.clear()
            }
        }
    }
}
