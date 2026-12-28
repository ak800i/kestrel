package dev.kestrel.agent.loop

/**
 * How a long text is read in pages (plan 9B, A78 and A79; D55): the one rule of `look_closer` and of a tool's long text. A
 * page of a text of lines ends at the end of its last whole line, and the next page begins with the next line, so that no
 * line, such as a record of a table, is split; a page that holds no line break is cut, and the next one begins [OVERLAP]
 * characters before the cut, so that the model can join the pages.
 */
internal object TextPages {
    const val OVERLAP = 100

    /** The characters from [from] to before [end]; the next page starts at [next], which is the text's length after the last page. */
    class Page(val from: Int, val end: Int, val next: Int)

    /** The page of at most [size] characters of [text] that starts at [from]. */
    fun at(text: String, from: Int, size: Int): Page {
        val limit = safe(text, minOf(text.length, from + size))
        val lineEnd = text.lastIndexOf('\n', limit - 1).takeIf { limit < text.length && it >= from }
        val end = lineEnd?.plus(1) ?: limit
        val next = when {
            end >= text.length -> text.length
            lineEnd != null -> end
            else -> safe(text, end - OVERLAP)
        }
        return Page(from, end, next)
    }

    /** Every page of [text], in its order; an empty text has one. */
    fun all(text: String, size: Int): List<Page> =
        generateSequence(at(text, 0, size)) { page -> if (page.next < text.length) at(text, page.next, size) else null }.toList()

    /** [index] moved back off the second half of a surrogate pair, so that a cut never splits a character. */
    fun safe(text: String, index: Int): Int = if (index in 1 until text.length && text[index].isLowSurrogate()) index - 1 else index
}
