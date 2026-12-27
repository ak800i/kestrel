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

    private val LINK = Regex("""\b(?:https?://|www\.)\S*[^\s.,;:!?'")\]]""")
    private val ELEMENT = Regex("""\s*\[\d+]""")
    private val STEP = Regex("""\s*\(steps? \d[^)]*\)""", RegexOption.IGNORE_CASE)
    private val DOTS = Regex("""\.{2,}|…\.+""")
    private val REPEATED = Regex("""([!?,;:])\1+""")
    private val SPACES = Regex("""\s+""")
    private const val PAUSES = ".,;:!?…"
}
