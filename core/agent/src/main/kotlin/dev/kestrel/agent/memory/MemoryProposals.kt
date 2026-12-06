package dev.kestrel.agent.memory

import dev.kestrel.commands.text.Normalizer

/** A memory entry that a verified task admitted (spec 22.8.1; plan 8H): its [line] as `finish` gave it. toString prints its length. */
class MemoryDraft(val line: String) {
    override fun toString(): String = "MemoryDraft(line=${line.length})"
}

/**
 * The owner-words rule of a memory proposal (spec 22.8.1 and 12.3; plan 8H, "Changes to the design" 14): `finish`'s entry
 * is kept only when each of its words, folded as the typing rule folds them ([Normalizer.words]), is among the owner's
 * words of this command or the words of a contact name that `find_contact` returned for a query of his words only. An
 * entry's form is no word: an alias's separator (`→` or `->`) and its value's leading `contact`, the form that
 * `TaskMemory.alias` reads, and a fact's ` = ` (the fold reads every separator as a space). An entry without a word is
 * kept by no rule.
 */
object MemoryProposals {
    private const val CONTACT = "contact"
    private val ALIAS = Regex("""\s+(?:→|->)\s+""")

    /** The entries of [entries] whose words are all in [words] (folded) or in a name of [contacts], once each. */
    fun admitted(entries: List<String>, words: Set<String>, contacts: List<String>): List<MemoryDraft> {
        val his = words + contacts.flatMap(Normalizer::words)
        return entries.map { it.trim().removePrefix("- ").trim() }.distinct()
            .filter { entry -> wordsOf(entry).let { it.isNotEmpty() && his.containsAll(it) } }
            .map(::MemoryDraft)
    }

    // An entry's own words, folded: an alias's key and its value without the leading `contact`, or every word of a fact or
    // a note.
    private fun wordsOf(entry: String): List<String> {
        val separator = ALIAS.find(entry) ?: return Normalizer.words(entry)
        val value = Normalizer.words(entry.substring(separator.range.last + 1))
        return Normalizer.words(entry.substring(0, separator.range.first)) + if (value.firstOrNull() == CONTACT) value.drop(1) else value
    }
}
