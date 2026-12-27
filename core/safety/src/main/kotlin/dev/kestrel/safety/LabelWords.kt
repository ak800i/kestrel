package dev.kestrel.safety

import dev.kestrel.commands.text.Normalizer

/**
 * The words in a label that suggest a category (design D13 of sub-project 5; spec 12.2), in English and Serbian, folded
 * by [Normalizer], which removes diacritics and writes Cyrillic in Latin letters, so "пошаљи" and "pošalji" are both
 * "posalji". A word or phrase counts only whole, as consecutive words of the label.
 */
object LabelWords {
    private val WORDS: Map<Category, List<String>> = mapOf(
        Category.SENDING to listOf(
            "send", "resend", "post", "share", "confirm", "submit", "reply", "forward", "voice message",
            "posalji", "posaljite", "objavi", "podeli", "podijeli", "podelite", "potvrdi", "potvrdite", "odgovori", "odgovorite",
            "prosledi", "prosledite",
        ),
        Category.CALLS to listOf("call", "dial", "video call", "pozovi", "pozovite", "nazovi"),
        Category.DELETING to listOf(
            "delete", "remove", "erase", "clear", "discard", "trash", "bin",
            "obrisi", "obrisite", "izbrisi", "izbrisite", "ukloni", "uklonite",
        ),
        Category.PAYMENTS to listOf(
            "pay", "payment", "buy", ORDER, "checkout", "place order", "subscribe", "purchase",
            "plati", "platite", "placanje", "kupi", "kupite", "naruci", "narucite", "pretplati",
        ),
        Category.PROTECTED to listOf(
            "install", "allow", "grant", "permit", "uninstall", "activate this device admin app",
            "instaliraj", "instalirajte", "dozvoli", "dozvolite",
        ),
    )

    /** A tap on these is checked against the typed texts before it runs (design D14): a send's words and these. */
    val SAVE_WORDS: Set<String> = setOf("save", "done", "apply", "ok", "sacuvaj", "gotovo", "primeni")

    /**
     * The words that only affirm what their dialog asks (the owner's decision of 17 December 2026): a control named by
     * them alone does what its window names, such as the delete that "Delete this note?" asks about.
     */
    val AFFIRMING: Set<String> = setOf("confirm", "submit", "potvrdi", "potvrdite")

    /**
     * The payment words that are nouns, which can name a record of a list, such as an expense "Rent payment" (plan 9B,
     * A91). Every other payment word is a verb or a call to action ("Pay", "Buy now", "Kupi", "Place order") and pays
     * wherever it stands.
     */
    val PAYMENT_RECORDS: Set<String> = setOf("payment", "placanje")

    /** The word of deleting that throws away unsaved changes when its window speaks of them ("Discard your changes?"). */
    const val DISCARD: String = "discard"

    /** A tap on these starts a share flow (design D13). */
    val SHARE_START_WORDS: Set<String> = setOf("share", "forward", "podeli", "podijeli", "prosledi")

    // Action words that suggest no category.
    private val NEUTRAL: Set<String> = setOf(
        "add", "archive", "back", "cancel", "close", "copy", "create", "download", "edit", "filter", "insert", "menu", "more options",
        "navigate up", "new", "next", "open", "paste", "play", "print", "redo", "refresh", "rename", "retry", "search", "select all",
        "settings", "skip", "sort", "undo", "upload", "dodaj", "izmeni", "nazad", "otkazi", "otvori", "pretrazi", "zatvori",
    )

    /**
     * Whether the whole of [text] is a known action word, such as "Save", "Send" or "Delete", which names a control and can
     * hold no message. A label with any other word can show one, as a suggested reply's chip does.
     */
    fun isAction(text: String?): Boolean {
        val label = Normalizer.words(text ?: return false).joinToString(" ")
        return label in SAVE_WORDS || label in NEUTRAL || WORDS.values.any { label in it }
    }

    /** The most restrictive category whose words occur in [text], or null. */
    fun categoryOf(text: String?): Category? {
        val words = Normalizer.words(text ?: return null)
        if (words.isEmpty()) return null
        return WORDS.keys.filter { found(words, it).isNotEmpty() }.maxOrNull()
    }

    /** Every category whose words occur in [text]. */
    fun categoriesOf(text: String?): Set<Category> {
        val words = Normalizer.words(text ?: return emptySet())
        return WORDS.keys.filter { found(words, it).isNotEmpty() }.toSet()
    }

    /** Whether the words of [category] in [text] are only [only], such as "Confirm" or "Discard" alone with other words. */
    fun onlyThese(text: String?, category: Category, only: Set<String>): Boolean {
        val words = Normalizer.words(text ?: return false)
        val found = found(words, category)
        return found.isNotEmpty() && found.all { it in only }
    }

    /** Whether [text] holds a word of [category], also when the words of a higher category occur too. */
    fun holds(text: String?, category: Category): Boolean {
        val words = Normalizer.words(text ?: return false)
        return found(words, category).isNotEmpty()
    }

    /** Whether [text] holds one of [words] (folded words or phrases) as whole words. */
    fun holdsWord(text: String?, words: Set<String>): Boolean {
        val folded = Normalizer.words(text ?: return false)
        return words.any { holds(folded, it) }
    }

    // The words and phrases of [category] that [words] hold, read in their label: an "order" beside a word of sorting, such
    // as "Sort order" or "Ascending order", names how a list is ordered and pays nothing (plan 9B, A88).
    private fun found(words: List<String>, category: Category): List<String> =
        WORDS[category].orEmpty().filter { holds(words, it) && !(it == ORDER && SORTING.any { sorting -> holds(words, sorting) }) }

    private const val ORDER = "order"
    private val SORTING = setOf("sort", "sorting", "sorted", "ascending", "descending", "reverse", "alphabetical")

    private fun holds(words: List<String>, phrase: String): Boolean {
        val parts = phrase.split(' ')
        if (parts.size > words.size) return false
        return (0..words.size - parts.size).any { start -> parts.indices.all { words[start + it] == parts[it] } }
    }
}
