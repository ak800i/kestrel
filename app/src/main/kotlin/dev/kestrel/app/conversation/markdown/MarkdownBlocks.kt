package dev.kestrel.app.conversation.markdown

import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.html.entities.Entities
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser

/**
 * A run of inline text with its marks: [bold], [italic], [code], and the web address that a tap asks to open ([link]).
 * toString prints only lengths.
 */
internal data class Span(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false, val link: String? = null) {
    override fun toString(): String = "Span(text=${text.length}, bold=$bold, italic=$italic, code=$code, link=${link?.length})"
}

/** One block of the model's Markdown as Kestrel draws it (spec 22.2.5; plan 8B). toString prints only kinds and counts. */
internal sealed interface Block {
    data class Paragraph(val spans: List<Span>) : Block {
        override fun toString(): String = "Paragraph(spans=${spans.size})"
    }

    data class Heading(val level: Int, val spans: List<Span>) : Block {
        override fun toString(): String = "Heading(level=$level, spans=${spans.size})"
    }

    data class Quote(val blocks: List<Block>) : Block {
        override fun toString(): String = "Quote(blocks=${blocks.size})"
    }

    /** A list: numbered from [start] when [ordered], else bulleted; each item is blocks of its own. */
    data class ListBlock(val ordered: Boolean, val start: Int, val items: List<List<Block>>) : Block {
        override fun toString(): String = "ListBlock(ordered=$ordered, items=${items.size})"
    }

    data class Code(val text: String) : Block {
        override fun toString(): String = "Code(text=${text.length})"
    }

    /** A table's [header] and [rows], each a list of cells, each cell a list of spans. */
    data class Table(val header: List<List<Span>>, val rows: List<List<List<Span>>>) : Block {
        override fun toString(): String = "Table(columns=${header.size}, rows=${rows.size})"
    }

    data object Rule : Block
}

/**
 * The model's Markdown (spec 22.2.5; plan 8B): CommonMark with GitHub's tables, parsed by JetBrains' parser into Kestrel's
 * own [Block]s, which Kestrel draws itself. It draws no image (an image shows its words) and no HTML (which stays text), so
 * that rendering never fetches anything; only a web address is a link ([isWeb]), and any other target shows as text.
 * [plain] is the same text without its marks, for speech.
 */
internal object MarkdownBlocks {
    private val flavour = GFMFlavourDescriptor()

    private val HEADINGS = mapOf(
        MarkdownElementTypes.ATX_1 to 1, MarkdownElementTypes.ATX_2 to 2, MarkdownElementTypes.ATX_3 to 3,
        MarkdownElementTypes.ATX_4 to 4, MarkdownElementTypes.ATX_5 to 5, MarkdownElementTypes.ATX_6 to 6,
        MarkdownElementTypes.SETEXT_1 to 1, MarkdownElementTypes.SETEXT_2 to 2,
    )

    // The markers of a heading, a quote, a list item and a fence, which are no words.
    private val MARKERS = setOf(
        MarkdownTokenTypes.ATX_HEADER, MarkdownTokenTypes.SETEXT_1, MarkdownTokenTypes.SETEXT_2, MarkdownTokenTypes.BLOCK_QUOTE,
        MarkdownTokenTypes.LIST_BULLET, MarkdownTokenTypes.LIST_NUMBER,
    )

    // The marks of the text whose spans are being made.
    private data class Marks(val bold: Boolean = false, val italic: Boolean = false, val link: String? = null) {
        fun span(text: String, code: Boolean = false) = Span(text, bold, italic, code, link)
    }

    fun parse(text: String): List<Block> = blocks(tree(text).children, text)

    /** [text]'s words without the Markdown's marks: each block on a line of its own, a numbered item with its number. */
    fun plain(text: String): String = lines(parse(text)).joinToString("\n")

    /** Whether [address] is a web address, the only kind that a link on Kestrel's screen opens (spec 22.2.5). */
    fun isWeb(address: String): Boolean {
        val scheme = address.substringBefore(':', missingDelimiterValue = "").lowercase()
        return scheme == "https" || scheme == "http"
    }

    private fun tree(markdown: CharSequence): ASTNode =
        MarkdownParser(flavour, cancellationToken = CancellationToken.NonCancellable).buildMarkdownTreeFromString(markdown)

    private fun blocks(nodes: List<ASTNode>, text: String): List<Block> = nodes.mapNotNull { block(it, text) }

    // Every other node of a block's level is no block: line ends, white space, link definitions and markers.
    private fun block(node: ASTNode, text: String): Block? {
        HEADINGS[node.type]?.let { level -> return Block.Heading(level, trimmed(spans(node.children, text, Marks()))) }
        return when (node.type) {
            MarkdownElementTypes.PARAGRAPH -> Block.Paragraph(trimmed(spans(node.children, text, Marks())))
            MarkdownElementTypes.BLOCK_QUOTE -> Block.Quote(blocks(node.children, text))
            MarkdownElementTypes.UNORDERED_LIST -> Block.ListBlock(ordered = false, start = 1, items = items(node, text))
            MarkdownElementTypes.ORDERED_LIST -> Block.ListBlock(ordered = true, start = start(node, text), items = items(node, text))
            MarkdownElementTypes.CODE_FENCE -> Block.Code(fenced(node, text))
            MarkdownElementTypes.CODE_BLOCK -> Block.Code(indented(node, text))
            // HTML is never drawn: it stays its own text.
            MarkdownElementTypes.HTML_BLOCK -> Block.Paragraph(listOf(Span(node.getTextInNode(text).toString().trimEnd())))
            MarkdownTokenTypes.HORIZONTAL_RULE -> Block.Rule
            GFMElementTypes.TABLE -> table(node, text)
            else -> null
        }
    }

    private fun items(list: ASTNode, text: String): List<List<Block>> =
        list.children.filter { it.type == MarkdownElementTypes.LIST_ITEM }.map { blocks(it.children, text) }

    private fun start(list: ASTNode, text: String): Int =
        list.children.firstOrNull { it.type == MarkdownElementTypes.LIST_ITEM }?.children
            ?.firstOrNull { it.type == MarkdownTokenTypes.LIST_NUMBER }?.getTextInNode(text)?.takeWhile(Char::isDigit)?.toString()?.toIntOrNull() ?: 1

    // The lines between the fence's first line and its end.
    private fun fenced(node: ASTNode, text: String): String =
        node.children.dropWhile { it.type != MarkdownTokenTypes.EOL }.drop(1).takeWhile { it.type != MarkdownTokenTypes.CODE_FENCE_END }
            .joinToString("") { if (it.type == MarkdownTokenTypes.EOL) "\n" else it.getTextInNode(text) }.trimEnd('\n')

    // An indented block's lines, without the four spaces of their indent.
    private fun indented(node: ASTNode, text: String): String =
        node.children.joinToString("") { if (it.type == MarkdownTokenTypes.EOL) "\n" else it.getTextInNode(text).toString().removePrefix(INDENT) }.trimEnd('\n')

    private fun table(node: ASTNode, text: String): Block.Table {
        fun cells(row: ASTNode) = row.children.filter { it.type == GFMTokenTypes.CELL }.map { trimmed(spans(it.children, text, Marks())) }
        val header = node.children.firstOrNull { it.type == GFMElementTypes.HEADER }?.let(::cells).orEmpty()
        return Block.Table(header, node.children.filter { it.type == GFMElementTypes.ROW }.map(::cells))
    }

    private fun spans(nodes: List<ASTNode>, text: String, marks: Marks): List<Span> = merged(nodes.flatMap { span(it, text, marks) })

    private fun span(node: ASTNode, text: String, marks: Marks): List<Span> = when (node.type) {
        MarkdownElementTypes.EMPH -> spans(node.children.drop(1).dropLast(1), text, marks.copy(italic = true))
        MarkdownElementTypes.STRONG -> spans(node.children.drop(2).dropLast(2), text, marks.copy(bold = true))
        MarkdownElementTypes.CODE_SPAN -> listOf(marks.span(codeSpan(node, text), code = true))
        MarkdownElementTypes.INLINE_LINK -> {
            val target = node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_DESTINATION }?.getTextInNode(text)?.toString()?.removeSurrounding("<", ">")?.let(::literal)
            spans(linkText(node), text, marks.copy(link = target?.takeIf(::isWeb)))
        }
        // A reference link's definition is not kept, and an image shows only its words: Kestrel draws no image.
        MarkdownElementTypes.FULL_REFERENCE_LINK, MarkdownElementTypes.SHORT_REFERENCE_LINK -> spans(linkText(node), text, marks)
        MarkdownElementTypes.IMAGE -> node.children.firstOrNull { it.children.isNotEmpty() }?.let { spans(linkText(it), text, marks.copy(link = null)) }.orEmpty()
        MarkdownElementTypes.AUTOLINK -> {
            val target = node.children.firstOrNull { it.type == MarkdownTokenTypes.AUTOLINK }?.getTextInNode(text)?.toString().orEmpty()
            listOf(marks.copy(link = target.takeIf(::isWeb)).span(target))
        }
        GFMTokenTypes.GFM_AUTOLINK -> node.getTextInNode(text).toString().let { listOf(marks.copy(link = it.takeIf(::isWeb)).span(it)) }
        MarkdownTokenTypes.EOL -> listOf(marks.span(" "))
        MarkdownTokenTypes.HARD_LINE_BREAK -> listOf(marks.span("\n"))
        // HTML is never drawn: an inline tag stays its own text, as it was written.
        MarkdownTokenTypes.HTML_TAG -> listOf(marks.span(node.getTextInNode(text).toString()))
        in MARKERS -> emptyList()
        else -> if (node.children.isEmpty()) {
            listOf(marks.span(literal(node.getTextInNode(text))))
        } else {
            spans(node.children, text, marks)
        }
    }

    // The characters that a text means (CommonMark): an escaped punctuation mark as itself, and an entity or a numeric
    // character reference as its character; an unknown name stays as written, and an invalid number is U+FFFD. The
    // parser's own EntityConverter writes HTML, which would turn "<" into "&lt;", so Kestrel resolves them itself.
    private fun literal(raw: CharSequence): String = REFERENCE.replace(raw) { match ->
        val (escaped, decimal, hex) = match.destructured
        when {
            escaped.isNotEmpty() -> escaped
            decimal.isNotEmpty() -> character(decimal.toInt())
            hex.isNotEmpty() -> character(hex.toInt(16))
            else -> Entities.map[match.value]?.let(::character) ?: match.value
        }
    }

    private fun character(code: Int): String =
        if (code == 0 || !Character.isValidCodePoint(code) || code in Char.MIN_SURROGATE.code..Char.MAX_SURROGATE.code) {
            REPLACEMENT
        } else {
            String(Character.toChars(code))
        }

    private val REFERENCE = Regex("""\\([!-/:-@\[-`{-~])|&#([0-9]{1,7});|&#[xX]([0-9a-fA-F]{1,6});|&[A-Za-z][A-Za-z0-9]*;""")

    private const val REPLACEMENT = "\uFFFD"

    // The words of a link's text, without its brackets.
    private fun linkText(link: ASTNode): List<ASTNode> =
        link.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT }?.children?.drop(1)?.dropLast(1).orEmpty()

    // A code span's text without its backticks, and without one space at each end when both ends have one (CommonMark).
    private fun codeSpan(node: ASTNode, text: String): String {
        val inner = node.children.drop(1).dropLast(1).joinToString("") { it.getTextInNode(text) }
        return if (inner.length > 2 && inner.startsWith(' ') && inner.endsWith(' ')) inner.substring(1, inner.length - 1) else inner
    }

    // Neighbouring spans with the same marks become one, so that a text is one span however the parser cut it.
    private fun merged(spans: List<Span>): List<Span> = spans.fold(mutableListOf()) { kept, span ->
        val last = kept.lastOrNull()
        if (last != null && last.copy(text = "") == span.copy(text = "")) kept[kept.lastIndex] = last.copy(text = last.text + span.text) else if (span.text.isNotEmpty()) kept += span
        kept
    }

    // A block's spans without the white space at its ends.
    private fun trimmed(spans: List<Span>): List<Span> {
        if (spans.isEmpty()) return spans
        val edges = spans.toMutableList()
        edges[0] = edges[0].copy(text = edges[0].text.trimStart())
        edges[edges.lastIndex] = edges[edges.lastIndex].copy(text = edges[edges.lastIndex].text.trimEnd())
        return edges.filter { it.text.isNotEmpty() }
    }

    private fun lines(blocks: List<Block>): List<String> = blocks.flatMap { block ->
        when (block) {
            is Block.Paragraph -> listOf(words(block.spans))
            is Block.Heading -> listOf(words(block.spans))
            is Block.Quote -> lines(block.blocks)
            is Block.ListBlock -> block.items.flatMapIndexed { index, item ->
                lines(item).mapIndexed { line, words -> if (block.ordered && line == 0) "${block.start + index}. $words" else words }
            }
            is Block.Code -> listOf(block.text)
            is Block.Table -> (listOf(block.header) + block.rows).map { row -> row.joinToString(", ") { words(it) } }
            Block.Rule -> emptyList()
        }
    }

    private fun words(spans: List<Span>): String = spans.joinToString("") { it.text }

    private const val INDENT = "    "
}
