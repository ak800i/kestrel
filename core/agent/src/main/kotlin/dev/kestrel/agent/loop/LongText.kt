package dev.kestrel.agent.loop

import dev.kestrel.agent.DataResultText
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.safety.Redactor

/**
 * A tool's long text for the model (D55; spec 11.5), kept for the round. The whole text is cleaned and redacted before
 * anything is cut, so that no cut hides a part of a secret from the redactor. Its first [LIMIT] characters are read in
 * pages of [PAGE] characters ([TextPages]), each quoted as one untrusted text.
 *
 * The pages are places in the text before its redaction, set once, so no page ever starts elsewhere. Each page is redacted
 * when it is read, over the whole kept text, so that a value that the round learned to be secret after an earlier page is
 * hidden from then on, also where it lies across a page's end, and no line moves. The redaction reads the text alone and not beside the
 * result's title: a title such as "PIN codes" is near no number of a long text, and would hide every year in it.
 */
internal class LongText(private val result: DataResult.Text, private val redactor: Redactor, private val quoting: Quoting) {
    private val text: String
    private val pages: List<TextPages.Page>
    private val cut: Boolean

    init {
        val whole = quoting.clean(result.text)
        val end = TextPages.safe(whole, minOf(whole.length, LIMIT))
        // What follows the last page shows whether a secret goes on there.
        val kept = redactor.placed(whole).after(minOf(whole.length, end + MARGIN))
        text = whole.take(kept)
        pages = TextPages.all(whole.take(end), PAGE)
        cut = result.cut || end < whole.length
    }

    /** How many pages the text has. */
    val size: Int get() = pages.size

    /** Why a page past the end cannot be read. */
    val lastPage: String get() = if (size == 1) "the text has only 1 page" else "the text has only $size pages"

    /** Page [number], from 1, as the result of [tool], or null when the text has none. Only the first page names the result's items. */
    fun page(number: Int, tool: String): Redacted? {
        val page = pages.getOrNull(number - 1) ?: return null
        val name = result.header.fixed
        val header = DataLine("page $number of $size · $name", result.header.fields)
        val lines = listOfNotNull(
            DataResultText.line(header, redactor, quoting),
            quoting.quoteWhole(redactor.placed(text).part(page.from, page.end)),
            "$tool with $name and page ${number + 1} reads on.".takeIf { number < size },
            BEGINNING.takeIf { cut },
            result.note,
        )
        val items = if (number == 1) result.items.map { DataResultText.line(it, redactor, quoting) } else emptyList()
        return Redacted.kestrel((lines + listOfNotNull(LINKS.takeIf { items.isNotEmpty() }) + items).joinToString("\n"))
    }

    override fun toString(): String = "LongText(chars=${text.length}, pages=$size)"

    companion object {
        const val PAGE = 8_000
        const val LIMIT = 40_000
        private const val MARGIN = 1_000
        const val BEGINNING = "These pages hold only the beginning of a longer text."
        private const val LINKS = "Its links:"
    }
}
