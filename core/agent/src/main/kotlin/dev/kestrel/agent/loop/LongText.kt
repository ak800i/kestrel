package dev.kestrel.agent.loop

import dev.kestrel.agent.DataResultText
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.safety.Redactor

/**
 * A tool's long text for the model (D55; spec 11.5). The whole text is cleaned and redacted before anything is cut, so that
 * no cut hides a part of a secret from the redactor. Then its first [LIMIT] characters are read in pages of [PAGE]
 * characters ([TextPages]), each quoted as one untrusted text. The redaction reads the text alone and not beside the
 * result's title: a title such as "PIN codes" is near no number of a long text, and would hide every year in it.
 */
internal class LongText(private val result: DataResult.Text, private val redactor: Redactor, private val quoting: Quoting) {
    private val whole = redactor.redact(quoting.clean(result.text))
    private val text = whole.take(TextPages.safe(whole, minOf(whole.length, LIMIT)))
    private val pages = TextPages.all(text, PAGE)

    /** How many pages the text has. */
    val size: Int get() = pages.size

    /** Page [number], from 1, as the result of [tool], or null when the text has none. Only the first page names the result's items. */
    fun page(number: Int, tool: String): Redacted? {
        val page = pages.getOrNull(number - 1) ?: return null
        val name = result.header.fixed
        val header = DataLine("page $number of $size · $name", result.header.fields)
        val lines = listOfNotNull(
            DataResultText.line(header, redactor, quoting),
            quoting.quoteWhole(text.substring(page.from, page.end)),
            "$tool with $name and page ${number + 1} reads on.".takeIf { number < size },
            BEGINNING.takeIf { result.cut || text.length < whole.length },
        )
        val items = if (number == 1) result.items.map { DataResultText.line(it, redactor, quoting) } else emptyList()
        return Redacted.kestrel((lines + listOfNotNull(LINKS.takeIf { items.isNotEmpty() }) + items).joinToString("\n"))
    }

    override fun toString(): String = "LongText(chars=${text.length}, pages=$size)"

    companion object {
        const val PAGE = 8_000
        const val LIMIT = 40_000
        const val BEGINNING = "These pages hold only the beginning of a longer text."
        private const val LINKS = "Its links:"
    }
}
