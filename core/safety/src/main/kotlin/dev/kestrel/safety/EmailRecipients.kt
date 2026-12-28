package dev.kestrel.safety

import dev.kestrel.commands.text.Normalizer
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenTree
import java.util.Locale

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
 * The addresses and names in the text of an e-mail's recipient fields and of a `mailto:` link's recipients (design D14 of
 * sub-project 5): the one address rule, which the self-chat rule, the `mailto:` rule and the e-mail's question read. The
 * text splits into parts at commas and semicolons, and each part into tokens at separators ([Normalizer.isSpace]). A
 * token with "@" is an address only as a whole ([address]), so that "x\u02C6me@d.org" or "x!me@d.org" never yields
 * "me@d.org", and an address with a hidden character in it is none, because a mail server reads the address that the
 * field holds, not the one that a reader sees. Any other token holds a name when its visible text has letters other than
 * the fields' words To, Cc and Bcc.
 */
internal object EmailRecipients {
    val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")

    // What ends an address inside a sentence or a link, and the signs of a sentence at an address's ends.
    private val ADDRESS_ENDS = Regex("[\\s,;<>()\\[\\]\"“”„:?&=/]+")
    private const val SENTENCE_SIGNS = ".!'’*"
    private val NOT_LETTERS = Regex("[^\\p{L}]+")

    /** A part between commas or semicolons: its whole [addresses], and whether it holds a name ([named]). */
    class Part(val addresses: List<String>, val named: Boolean)

    /** The parts of [text], or null when a token with "@" is no [address]. */
    fun parts(text: String): List<Part>? = text.split(',', ';').map { part ->
        val addresses = mutableListOf<String>()
        var named = false
        for (token in tokens(part)) {
            if ('@' in token) {
                addresses += address(token) ?: return null
            } else if (Normalizer.visible(token).split(NOT_LETTERS).any { it.isNotEmpty() && RecipientField.named(it.lowercase()) == null }) {
                named = true
            }
        }
        Part(addresses, named)
    }

    /**
     * [token] as an address: the whole token, also inside "<" and ">", when it matches [EMAIL] and holds no hidden
     * character ([Normalizer.isHidden]); null otherwise.
     */
    fun address(token: String): String? =
        token.removeSurrounding("<", ">").takeIf { EMAIL.matches(it) && Normalizer.visible(it) == it }

    /**
     * The e-mail addresses that [text], a sentence or a decoded link, holds, in small letters, as whole addresses: every
     * piece with a "@" after its first character, also one that [EMAIL] does not know, so that a comparison never takes a
     * part of an address for the whole.
     */
    fun addressesIn(text: String): List<String> = Normalizer.plain(text).text.split(ADDRESS_ENDS)
        .map { it.trim { char -> char in SENTENCE_SIGNS }.lowercase(Locale.ROOT) }
        .filter { it.indexOf('@') > 0 }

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
