package dev.kestrel.agent

/**
 * Text as Kestrel says it aloud (spec 8.4): what a listener can't use goes, such as a link's address or the number of an
 * element. The transcript keeps the text as it was written, and a question that asks for a yes to exact words never passes
 * here, because the owner must hear those words.
 */
object EarText {
    fun of(text: String): String {
        val spoken = withoutReferences(text.replace(LINK, "a link")).replace(DOTS, ".").replace(REPEATED, "$1")
        return spoken.lines().map { it.trim().replace(SPACES, " ") }.filter { it.isNotEmpty() }
            .fold("") { said, line -> if (said.isEmpty()) line else said + (if (said.last() in PAUSES) " " else ", ") + line }
    }

    /** [text] without the numbers of elements and steps, "[12]" and "(step 4)", which Markdown would otherwise read as its own. */
    fun withoutReferences(text: String): String = text.replace(ELEMENT, "").replace(STEP, "")

    /** [text] with each quoted span of more than [longerThan] words as "the text", so that no message's body is read out. */
    fun withoutQuotes(text: String, longerThan: Int = QUOTED_WORDS): String = QUOTES.fold(text) { said, quote ->
        quote.replace(said) { if (it.value.split(SPACES).size > longerThan) "the text" else it.value }
    }

    /** How many quoted words progress may name, as a field's or a list's label has. */
    const val QUOTED_WORDS = 4

    private val LINK = Regex("""\b(?:https?://|www\.)\S*[^\s.,;:!?'")\]]""")
    private val ELEMENT = Regex("""\s*\[\d+]""")
    private val STEP = Regex("""\s*\(steps? \d[^)]*\)""", RegexOption.IGNORE_CASE)
    private val DOTS = Regex("""\.{2,}|…\.+""")
    private val REPEATED = Regex("""([!?,;:])\1+""")
    private val SPACES = Regex("""\s+""")
    private const val PAUSES = ".,;:!?…"

    // Double, curly and single quotes, each to its end or, when the text was cut, to the text's; an apostrophe inside a
    // word is no quote.
    private val QUOTES = listOf(
        Regex("\"[^\"]*(?:\"|$)"),
        Regex("“[^”]*(?:”|$)"),
        Regex("""(?<![\p{L}\p{N}])'.*?(?:'(?![\p{L}\p{N}])|$)"""),
        Regex("""(?<![\p{L}\p{N}])‘.*?(?:’(?![\p{L}\p{N}])|$)"""),
    )
}
