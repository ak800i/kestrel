package dev.kestrel.agent.observe

/**
 * The untrusted texts that a [Quoting] quoted (spec 16.5), each kept in the form in which it stands in a request until a
 * text that goes to the model holds that form: only then has the model read it. A text that was quoted but never sent,
 * such as a line of a records block that its budget left out or a label of a line that the observation's cap cut, is
 * never read. It stays in memory only, and toString prints only a count.
 */
class QuotedTexts {
    // Each quoted text as it stands in a request, with marks when datamarking is on, to the same text without them.
    private val waiting = LinkedHashMap<String, String>()

    internal fun add(shown: String, escaped: String) {
        waiting[shown] = escaped
    }

    /** The quoted texts that [sent], a text that goes to the model, holds, without marks; they are no longer kept. */
    fun sent(sent: String): List<String> {
        val held = waiting.filterKeys { it in sent }
        held.keys.forEach(waiting::remove)
        return held.values.toList()
    }

    override fun toString(): String = "QuotedTexts(waiting=${waiting.size})"
}
