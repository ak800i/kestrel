package dev.kestrel.app.conversation.screen

/**
 * The Markdown of one transcript's items (spec 22.2.5; plan 8B), parsed once per text: each build of the items takes its
 * [MarkdownText] from here, so that an arriving event, a detail that loads or a toggle parses only the texts that are
 * new, and the texts that the items had keep their parse. It keeps the texts used most recently, at most [maxChars]
 * characters of them. The builds run off the main thread, and any thread may call [of]; a text is parsed outside the lock,
 * so two builds never wait for each other's parse.
 */
internal class MarkdownTexts(
    private val maxChars: Long = MAX_CHARS,
    private val parse: (String) -> MarkdownText = { MarkdownText.of(it) },
) {
    private val lock = Any()

    // In the order of their use, the least recently used first.
    private val texts = LinkedHashMap<String, MarkdownText>(INITIAL, LOAD_FACTOR, true)
    private var chars = 0L

    /** [text]'s parsed Markdown, at most [Chunks.CHARS] characters. */
    fun of(text: String): MarkdownText {
        synchronized(lock) { texts[text]?.let { return it } }
        val parsed = parse(text)
        return synchronized(lock) {
            texts[text] ?: parsed.also {
                texts[text] = it
                chars += text.length
                trim()
            }
        }
    }

    override fun toString(): String = "MarkdownTexts(texts=${synchronized(lock) { texts.size }}, chars=${synchronized(lock) { chars }})"

    // Under the lock: the least recently used texts go until the rest fit.
    private fun trim() {
        val oldest = texts.keys.iterator()
        while (chars > maxChars && oldest.hasNext()) {
            chars -= oldest.next().length
            oldest.remove()
        }
    }

    companion object {
        /** The parsed texts' bound: a million characters, many windows' worth of Kestrel's words. */
        const val MAX_CHARS = 1_000_000L

        private const val INITIAL = 64
        private const val LOAD_FACTOR = 0.75f
    }
}
