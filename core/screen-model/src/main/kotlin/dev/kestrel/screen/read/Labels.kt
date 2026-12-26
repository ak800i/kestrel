package dev.kestrel.screen.read

/** How Kestrel names elements (design spec, sections 9.2 and 9.4). */
object Labels {
    private const val MAX_LENGTH = 80
    private val whitespace = Regex("\\s+")
    private val camelHump = Regex("(?<=[a-z0-9])(?=[A-Z])")
    private val genericWords = setOf(
        "btn", "button", "fab", "ib", "ic", "icon", "image", "img", "imageview", "iv", "layout", "text", "textview", "tv", "view",
    )

    private val lineBreak = Regex("\r\n|[\n\r\u2028\u2029]")

    /** Collapses runs of whitespace into one space, or returns null for blank text. */
    fun clean(text: CharSequence?): String? = text?.toString()?.replace(whitespace, " ")?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * An element's text with its line breaks kept, each as "\n" (CR LF, CR, U+2028 and U+2029 alike), so that the lines of a
     * note or a table stay apart (plan 9B, A79: a note's records ran together); each line's other whitespace collapses into
     * one space and is trimmed, and empty lines at the start and the end go. Null for blank text.
     */
    fun text(text: CharSequence?): String? = lines(text)?.trim('\n')?.takeIf { it.isNotBlank() }

    /**
     * A field's value (plan 9B, A85): its text as [text] reads it, but with the line breaks at its start and its end, which
     * are part of what the field holds, as the line break that ends a note is. Null for blank text.
     */
    fun value(text: CharSequence?): String? = lines(text)?.takeIf { it.isNotBlank() }

    private fun lines(text: CharSequence?): String? =
        text?.toString()?.split(lineBreak)?.joinToString("\n") { it.replace(whitespace, " ").trim() }

    /** Joins texts found inside an element into one label of at most 80 characters. */
    fun join(pieces: List<String>): String? = clean(pieces.joinToString(" "))?.let { shorten(it, MAX_LENGTH) }?.trimEnd()

    /**
     * Returns the first [maxLength] UTF-16 units of [text], or one fewer when the cut would split a character that
     * takes two units, such as most emoji. Half a character turns into "?" when the text is saved, and a saved key
     * would then no longer match.
     */
    fun shorten(text: String, maxLength: Int): String {
        if (text.length <= maxLength) return text
        return text.substring(0, if (text[maxLength - 1].isHighSurrogate()) maxLength - 1 else maxLength)
    }

    /** Derives a name from a view ID: `dev.app:id/compose_button` becomes "compose", and `btnSendMessage` "send message". */
    fun suggestedName(viewId: String?): String? {
        val name = viewId?.substringAfter(":id/") ?: return null
        val words = name.split('_', '-', '.')
            .flatMap { it.split(camelHump) }
            .map { it.lowercase() }
            .filter { it.isNotEmpty() && it !in genericWords && !it.all(Char::isDigit) }
        return words.joinToString(" ").ifEmpty { null }
    }
}
