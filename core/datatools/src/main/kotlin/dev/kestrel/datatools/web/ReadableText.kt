package dev.kestrel.datatools.web

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeFilter
import org.jsoup.select.NodeFilter.FilterResult
import org.jsoup.select.NodeTraversor
import java.nio.charset.Charset

/** A link of a page: its words, and the `https` address without its fragment. */
data class PageLink(val text: String, val address: String)

/**
 * What a reader sees of a web page: its [title], its [text] with one line for each heading, paragraph, list item and
 * table row, and its first links. [hasScripts] says that scripts may write more of the page. All of it is the web's own
 * text, uncut and not redacted.
 */
class ReadablePage(val title: String, val text: String, val links: List<PageLink>, val hasScripts: Boolean)

/**
 * Gives the readable text of a page (web research plan, decision 4). It leaves out scripts, styles, navigation, form
 * fields and what the page hides, and takes the page's `main`, else its only `article`, and its whole body when there is
 * neither or it shows no text. It keeps the other text of a `form`, because some sites put the whole page into one.
 *
 * One rule, [isLeftOut], decides what a page shows, and every text of the result comes from a walk that obeys it
 * ([PageLines]): the title, the lines and the links' labels.
 */
object ReadableText {
    const val MAX_LINKS = 30

    /** [charset] is the one that the server named; without it the page's own bytes and tags decide. */
    fun ofHtml(body: ByteArray, charset: Charset?, address: String): ReadablePage {
        val document = Jsoup.parse(body.inputStream(), charset?.name(), address)
        fun read(root: Element) = PageLines(address.withoutFragment()).also { NodeTraversor.filter(it, root) }
        val content = content(document)?.let(::read)?.takeIf { it.text().isNotEmpty() } ?: read(document.body())
        return ReadablePage(
            title = shown(document.head()) { it.normalName() == "title" }.firstOrNull()?.let { read(it).text() }.orEmpty(),
            text = content.text(),
            links = content.links.map { (address, text) -> PageLink(text, address) },
            hasScripts = document.selectFirst("script:not([type*=json])") != null,
        )
    }

    /** Plain text, Markdown, JSON or XML, as it is. */
    fun ofText(body: ByteArray, charset: Charset?): ReadablePage =
        ReadablePage(title = "", String(body, charset ?: Charsets.UTF_8).removePrefix("\uFEFF"), links = emptyList(), hasScripts = false)

    private fun content(document: Document): Element? =
        shown(document.body()) { it.normalName() == "main" || it.attr("role") == "main" }.firstOrNull()
            ?: shown(document.body()) { it.normalName() == "article" }.singleOrNull()

    /** The elements under [root] that the page shows and that match, without those inside another one that does. */
    private fun shown(root: Element, matches: (Element) -> Boolean): List<Element> {
        val found = mutableListOf<Element>()
        val finder = NodeFilter { node, _ ->
            when {
                node !is Element -> FilterResult.CONTINUE
                isLeftOut(node) -> FilterResult.SKIP_ENTIRELY
                matches(node) -> FilterResult.SKIP_CHILDREN.also { found.add(node) }
                else -> FilterResult.CONTINUE
            }
        }
        NodeTraversor.filter(finder, root)
        return found
    }
}

private val LEFT_OUT = setOf(
    "script", "style", "noscript", "template", "nav", "button", "input", "select", "textarea", "label", "datalist",
    "iframe", "object", "audio", "video", "canvas", "svg",
)
private val HIDING_STYLE = Regex("(display\\s*:\\s*none|visibility\\s*:\\s*hidden)", RegexOption.IGNORE_CASE)

private fun isLeftOut(element: Element): Boolean {
    val name = element.normalName()
    return name in LEFT_OUT || element.hasAttr("hidden") || element.attr("role") == "navigation" ||
        (name == "dialog" && !element.hasAttr("open")) || HIDING_STYLE.containsMatchIn(element.attr("style"))
}

private fun String.withoutFragment(): String = substringBefore('#')

/** Writes the lines of a page as jsoup walks through it, without recursion, so that deep nesting costs no stack. */
private class PageLines(private val page: String) : NodeFilter {
    /** The labels of the links by their address, as the first link with a visible label gives them. */
    val links = LinkedHashMap<String, String>()

    // The links that the walk is in, with the words that it has written since each began. The innermost one gets them.
    private val openLinks = ArrayDeque<OpenLink>()

    private val lines = StringBuilder()
    private val line = StringBuilder()

    // What the next line starts with: a heading's marks or a list item's bullet.
    private var marker = ""
    private var preformatted = 0

    // The number of the last item of each open list, and null for a list without numbers.
    private val lists = ArrayDeque<Int?>()

    // The cells so far of each open table row, counted from the last line break in it.
    private val rows = ArrayDeque<Int>()

    fun text(): String {
        endLine()
        return lines.trimEnd().toString()
    }

    override fun head(node: Node, depth: Int): FilterResult {
        when {
            node is TextNode -> write(node.wholeText)
            node is Element && isLeftOut(node) -> return FilterResult.SKIP_ENTIRELY
            node is Element -> open(node)
        }
        return FilterResult.CONTINUE
    }

    override fun tail(node: Node, depth: Int): FilterResult {
        if (node is Element) close(node)
        return FilterResult.CONTINUE
    }

    private fun open(element: Element) {
        when (val name = element.normalName()) {
            "h1", "h2", "h3", "h4", "h5", "h6" -> startLine("#".repeat(name.last().digitToInt()) + " ")
            "ul", "ol" -> {
                endLine()
                lists += if (name == "ol") 0 else null
            }
            "li" -> startLine(bullet())
            "table" -> endLine()
            "tr" -> {
                endLine()
                rows += 0
            }
            "td", "th" -> if (rows.isNotEmpty()) {
                if (rows.last() > 0) line.append(CELL_END)
                partLabel()
                rows[rows.lastIndex]++
            }
            "pre" -> {
                endLine()
                preformatted++
            }
            "br" -> endBlock()
            "a" -> openLinks += OpenLink(element.absUrl("href").withoutFragment())
            else -> if (element.isBlock) endBlock()
        }
    }

    private fun close(element: Element) {
        when (element.normalName()) {
            "h1", "h2", "h3", "h4", "h5", "h6", "li" -> startLine("")
            "ul", "ol" -> {
                endLine()
                lists.removeLast()
            }
            "tr" -> {
                endLine()
                rows.removeLast()
            }
            "pre" -> {
                endLine()
                preformatted--
            }
            "a" -> addLink(openLinks.removeLast())
            "td", "th", "br" -> Unit
            else -> if (element.isBlock) endBlock()
        }
    }

    private fun bullet(): String {
        val number = lists.lastOrNull()?.let { it + 1 }
        if (number != null) lists[lists.lastIndex] = number
        val indent = "  ".repeat((lists.size - 1).coerceIn(0, MAX_INDENTS))
        return indent + if (number == null) "- " else "$number. "
    }

    private fun addLink(link: OpenLink) {
        val label = link.label.trim().toString()
        val wanted = link.address.startsWith("https://") && link.address != page && label.isNotEmpty()
        if (wanted && links.size < ReadableText.MAX_LINKS) links.putIfAbsent(link.address, label)
    }

    private fun write(text: String) {
        for (char in text) {
            when {
                char in INVISIBLE -> Unit
                char.isWhitespace() -> {
                    partLabel()
                    when {
                        preformatted == 0 -> line.partWords()
                        char == '\n' -> endLine()
                        else -> line.append(char)
                    }
                }
                else -> {
                    line.append(char)
                    openLinks.lastOrNull()?.label?.append(char)
                }
            }
        }
    }

    private fun partLabel() {
        openLinks.lastOrNull()?.label?.partWords()
    }

    private fun StringBuilder.partWords() {
        if (isNotEmpty() && !last().isWhitespace()) append(' ')
    }

    /** The end of a paragraph or another block, which only parts the words inside a table's cell. */
    private fun endBlock() = if (rows.isNotEmpty() && rows.last() > 0) write(" ") else endLine()

    private fun startLine(marker: String) {
        endLine()
        this.marker = marker
    }

    private fun endLine() {
        partLabel()
        if (line.any { !it.isWhitespace() && it != '|' }) {
            lines.append(marker).append(if (preformatted > 0) line.trimEnd() else line.trim()).append('\n')
            marker = ""
            rows.indices.forEach { rows[it] = 0 }
        }
        line.clear()
    }

    private class OpenLink(val address: String) {
        val label = StringBuilder()
    }

    private companion object {
        const val CELL_END = " | "
        const val MAX_INDENTS = 4

        // The soft hyphen, the zero-width space and the byte-order mark, which split a word for a search.
        const val INVISIBLE = "\u00AD\u200B\uFEFF"
    }
}
