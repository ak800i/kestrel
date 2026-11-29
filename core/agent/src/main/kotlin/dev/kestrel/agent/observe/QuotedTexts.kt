package dev.kestrel.agent.observe

/**
 * The untrusted texts that a [Quoting] quoted (spec 16.5), kept by the unit in which each stands in a request until a text
 * that goes to the model holds that unit: only then has the model read them. A unit is what datamarking marks as one
 * ([Quotes]): a quoted text is a whole quote of the sent text, and an app's label, which stands unquoted, a run of words
 * outside every quote, never inside the owner's quoted words. A text that was quoted but never sent, such as a line of a
 * records block that its budget left out or a label of a line that the observation's cap cut, is never read. Each unit
 * keeps the texts as Kestrel quoted them, before the escaping, so that no escape joins two words. It stays in memory only,
 * and toString prints only a count.
 */
class QuotedTexts {
    private data class Unit(val shown: String, val quoted: Boolean)

    // Each unit as it stands in a request, with marks when datamarking is on, to the untrusted texts that it holds.
    private val waiting = LinkedHashMap<Unit, LinkedHashSet<String>>()

    internal fun add(shown: String, quoted: Boolean, texts: List<String>) {
        if (texts.none { it.isNotBlank() }) return
        waiting.getOrPut(Unit(shown, quoted)) { LinkedHashSet() } += texts
    }

    /** The untrusted texts of the units that [sent], a text that goes to the model, holds; they are no longer kept. */
    fun sent(sent: String): List<String> {
        val parts = Quotes.parts(sent)
        val quotes = parts.filter { it.quoted }.mapTo(HashSet()) { it.text }
        val outside = parts.filterNot { it.quoted }.map { it.text }
        val held = waiting.keys.filter { unit -> if (unit.quoted) unit.shown in quotes else outside.any { holdsWords(it, unit.shown) } }
        return held.flatMap { waiting.remove(it).orEmpty() }.distinct()
    }

    // Whether [text] holds [words] with no letter or digit right before or after them.
    private fun holdsWords(text: String, words: String): Boolean {
        var from = text.indexOf(words)
        while (from >= 0) {
            val end = from + words.length
            if ((from == 0 || !text[from - 1].isLetterOrDigit()) && (end == text.length || !text[end].isLetterOrDigit())) return true
            from = text.indexOf(words, from + 1)
        }
        return false
    }

    override fun toString(): String = "QuotedTexts(waiting=${waiting.size})"
}
