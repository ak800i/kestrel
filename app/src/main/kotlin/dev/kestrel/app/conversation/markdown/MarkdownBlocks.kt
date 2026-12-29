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
    /**
     * The deepest nesting that Kestrel walks, of quotes and lists in each other and of inline marks in each other. The
     * parser accepts thousands of levels; a part nested deeper shows as its plain text, so that no depth of the model's text
     * can exhaust a thread's stack, in this walk or in the composables that draw its blocks.
     */
    const val MAX_DEPTH = 16

    private val flavour = GFMFlavourDescriptor()

    private val HEADINGS = mapOf(
        MarkdownElementTypes.ATX_1 to 1, MarkdownElementTypes.ATX_2 to 2, MarkdownElementTypes.ATX_3 to 3,
        MarkdownElementTypes.ATX_4 to 4, MarkdownElementTypes.ATX_5 to 5, MarkdownElementTypes.ATX_6 to 6,
        MarkdownElementTypes.SETEXT_1 to 1, MarkdownElementTypes.SETEXT_2 to 2,
    )

    // The blocks that hold blocks, whose nesting MAX_DEPTH bounds.
    private val CONTAINERS = setOf(MarkdownElementTypes.BLOCK_QUOTE, MarkdownElementTypes.UNORDERED_LIST, MarkdownElementTypes.ORDERED_LIST)

    // The markers of a heading, a quote, a list item and a fence, which are no words.
    private val MARKERS = setOf(
        MarkdownTokenTypes.ATX_HEADER, MarkdownTokenTypes.SETEXT_1, MarkdownTokenTypes.SETEXT_2, MarkdownTokenTypes.BLOCK_QUOTE,
        MarkdownTokenTypes.LIST_BULLET, MarkdownTokenTypes.LIST_NUMBER,
    )

    private val WEB_SCHEMES = listOf("https://", "http://")

    // The kinds of character that could hide, reorder or break the address that the owner reads (spec 22.2.5).
    private val HIDDEN_TYPES = setOf(Character.CONTROL, Character.FORMAT, Character.PRIVATE_USE, Character.SURROGATE, Character.UNASSIGNED)

    fun parse(text: String): List<Block> = Walk(text).blocks(tree(text).children, depth = 0)

    /** [text]'s words without the Markdown's marks: each block on a line of its own, a numbered item with its number. */
    fun plain(text: String): String = lines(parse(text)).joinToString("\n")

    /**
     * Whether [address] is a web address, the only kind that a link on Kestrel's screen opens (spec 22.2.5): `http` or
     * `https` with `//` and a host, and no white space, control, format (such as U+202E), private, unassigned or lone
     * surrogate character, so that the address that the owner is shown is the one that opens.
     */
    fun isWeb(address: String): Boolean = host(address) != null

    /** The site that the web address [address] opens, such as "www.example.org", or null when it is none ([isWeb]); a browser reads a backslash as a slash. */
    fun host(address: String): String? {
        if (address.codePoints().anyMatch { hidden(it) }) return null
        val scheme = WEB_SCHEMES.firstOrNull { address.startsWith(it, ignoreCase = true) } ?: return null
        val hostAndPort = address.substring(scheme.length).takeWhile { it !in "/\\?#" }.substringAfterLast('@')
        val host = if (hostAndPort.startsWith('[')) hostAndPort.substring(1).substringBefore(']', missingDelimiterValue = "") else hostAndPort.substringBefore(':')
        return host.takeIf { it.isNotEmpty() }
    }

    private fun hidden(code: Int): Boolean =
        Character.isWhitespace(code) || Character.isSpaceChar(code) || Character.getType(code).toByte() in HIDDEN_TYPES

    private fun tree(markdown: CharSequence): ASTNode =
        MarkdownParser(flavour, cancellationToken = CancellationToken.NonCancellable).buildMarkdownTreeFromString(markdown)

    // The marks of the text whose spans are being made. toString prints no address.
    private data class Marks(val bold: Boolean = false, val italic: Boolean = false, val link: String? = null) {
        fun span(text: String, code: Boolean = false) = Span(text, bold, italic, code, link)

        override fun toString(): String = "Marks(bold=$bold, italic=$italic, link=${link?.length})"
    }

    // One walk over the parse of [text], whose nodes hold only offsets into it. Every step into a quote, a list or an inline
    // mark counts one level of depth, and the walk stops at MAX_DEPTH.
    private class Walk(private val text: String) {
        fun blocks(nodes: List<ASTNode>, depth: Int): List<Block> = nodes.mapNotNull { block(it, depth) }

        // Every other node of a block's level is no block: line ends, white space, link definitions and markers.
        private fun block(node: ASTNode, depth: Int): Block? {
            HEADINGS[node.type]?.let { level -> return Block.Heading(level, trimmed(spans(node.children, Marks(), depth = 0))) }
            if (node.type in CONTAINERS && depth >= MAX_DEPTH) {
                return flat(listOf(node)).takeIf { it.isNotEmpty() }?.let { lines -> Block.Paragraph(listOf(Span(lines.joinToString("\n")))) }
            }
            return when (node.type) {
                MarkdownElementTypes.PARAGRAPH -> Block.Paragraph(trimmed(spans(node.children, Marks(), depth = 0)))
                MarkdownElementTypes.BLOCK_QUOTE -> Block.Quote(blocks(node.children, depth + 1))
                MarkdownElementTypes.UNORDERED_LIST -> Block.ListBlock(ordered = false, start = 1, items = items(node, depth + 1))
                MarkdownElementTypes.ORDERED_LIST -> Block.ListBlock(ordered = true, start = start(node), items = items(node, depth + 1))
                MarkdownElementTypes.CODE_FENCE -> Block.Code(fenced(node))
                MarkdownElementTypes.CODE_BLOCK -> Block.Code(indented(node))
                // HTML is never drawn: it stays its own text.
                MarkdownElementTypes.HTML_BLOCK -> Block.Paragraph(listOf(Span(source(node).trimEnd())))
                MarkdownTokenTypes.HORIZONTAL_RULE -> Block.Rule
                GFMElementTypes.TABLE -> table(node)
                else -> null
            }
        }

        private fun items(list: ASTNode, depth: Int): List<List<Block>> =
            list.children.filter { it.type == MarkdownElementTypes.LIST_ITEM }.map { blocks(it.children, depth) }

        private fun start(list: ASTNode): Int =
            list.children.firstOrNull { it.type == MarkdownElementTypes.LIST_ITEM }?.children
                ?.firstOrNull { it.type == MarkdownTokenTypes.LIST_NUMBER }?.let(::source)?.takeWhile(Char::isDigit)?.toIntOrNull() ?: 1

        // The lines between the fence's first line and its end.
        private fun fenced(node: ASTNode): String =
            node.children.dropWhile { it.type != MarkdownTokenTypes.EOL }.drop(1).takeWhile { it.type != MarkdownTokenTypes.CODE_FENCE_END }
                .joinToString("") { if (it.type == MarkdownTokenTypes.EOL) "\n" else source(it) }.trimEnd('\n')

        // An indented block's lines, without the four spaces of their indent.
        private fun indented(node: ASTNode): String =
            node.children.joinToString("") { if (it.type == MarkdownTokenTypes.EOL) "\n" else source(it).removePrefix(INDENT) }.trimEnd('\n')

        private fun table(node: ASTNode): Block.Table {
            fun cells(row: ASTNode) = row.children.filter { it.type == GFMTokenTypes.CELL }.map { trimmed(spans(it.children, Marks(), depth = 0)) }
            val header = node.children.firstOrNull { it.type == GFMElementTypes.HEADER }?.let(::cells).orEmpty()
            return Block.Table(header, node.children.filter { it.type == GFMElementTypes.ROW }.map(::cells))
        }

        private fun spans(nodes: List<ASTNode>, marks: Marks, depth: Int): List<Span> = merged(
            if (depth > MAX_DEPTH) listOf(marks.span(flat(nodes).joinToString(" "))) else withoutLineEdges(nodes).flatMap { span(it, marks, depth) },
        )

        private fun span(node: ASTNode, marks: Marks, depth: Int): List<Span> = when (node.type) {
            MarkdownElementTypes.EMPH -> spans(node.children.drop(1).dropLast(1), marks.copy(italic = true), depth + 1)
            MarkdownElementTypes.STRONG -> spans(node.children.drop(2).dropLast(2), marks.copy(bold = true), depth + 1)
            MarkdownElementTypes.CODE_SPAN -> listOf(marks.span(codeSpan(node), code = true))
            MarkdownElementTypes.INLINE_LINK -> spans(linkText(node), marks.copy(link = destination(node)?.takeIf(::isWeb)), depth + 1)
            // A reference link's definition is not kept, and an image shows only its words: Kestrel draws no image.
            MarkdownElementTypes.FULL_REFERENCE_LINK, MarkdownElementTypes.SHORT_REFERENCE_LINK -> spans(linkText(node), marks, depth + 1)
            MarkdownElementTypes.IMAGE ->
                node.children.firstOrNull { it.children.isNotEmpty() }?.let { spans(linkText(it), marks.copy(link = null), depth + 1) }.orEmpty()
            MarkdownElementTypes.AUTOLINK -> {
                val target = node.children.firstOrNull { it.type == MarkdownTokenTypes.AUTOLINK }?.let(::source).orEmpty()
                listOf(marks.copy(link = target.takeIf(::isWeb)).span(target))
            }
            GFMTokenTypes.GFM_AUTOLINK -> source(node).let { listOf(marks.copy(link = it.takeIf(::isWeb)).span(it)) }
            MarkdownTokenTypes.EOL -> listOf(marks.span(" "))
            MarkdownTokenTypes.HARD_LINE_BREAK -> listOf(marks.span("\n"))
            // HTML is never drawn: an inline tag stays its own text, as it was written.
            MarkdownTokenTypes.HTML_TAG -> listOf(marks.span(source(node)))
            in MARKERS -> emptyList()
            else -> if (node.children.isEmpty()) listOf(marks.span(literal(source(node)))) else spans(node.children, marks, depth + 1)
        }

        // A line's edges are no words (CommonMark): the line end after a hard break, the white space before a line end and
        // the indent of the next line.
        private fun withoutLineEdges(nodes: List<ASTNode>): List<ASTNode> = nodes.filterIndexed { index, node ->
            val before = nodes.getOrNull(index - 1)?.type
            when (node.type) {
                MarkdownTokenTypes.EOL -> before != MarkdownTokenTypes.HARD_LINE_BREAK
                MarkdownTokenTypes.WHITE_SPACE ->
                    before != MarkdownTokenTypes.EOL && before != MarkdownTokenTypes.HARD_LINE_BREAK && nodes.getOrNull(index + 1)?.type != MarkdownTokenTypes.EOL
                else -> true
            }
        }

        // An inline link's address, decoded: written plain, or in angle brackets, which the parser reads as an autolink
        // inside the link and which CommonMark makes the address without its brackets.
        private fun destination(link: ASTNode): String? {
            link.children.firstOrNull { it.type == MarkdownElementTypes.LINK_DESTINATION }?.let { return literal(source(it)) }
            return link.children.firstOrNull { it.type == MarkdownElementTypes.AUTOLINK }?.let { literal(source(it).removeSurrounding("<", ">")) }
        }

        // The words of a link's text without its brackets; a short reference link ("[foo]") has only its label.
        private fun linkText(link: ASTNode): List<ASTNode> =
            (link.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT } ?: link.children.firstOrNull { it.type == MarkdownElementTypes.LINK_LABEL })
                ?.children?.drop(1)?.dropLast(1).orEmpty()

        // A code span's text without its backticks, and without one space at each end when both ends have one (CommonMark).
        private fun codeSpan(node: ASTNode): String {
            val inner = node.children.drop(1).dropLast(1).joinToString("") { source(it) }
            return if (inner.length > 2 && inner.startsWith(' ') && inner.endsWith(' ')) inner.substring(1, inner.length - 1) else inner
        }

        // The words of [nodes] and of everything in them, line by line, read without recursion: what a part nested deeper
        // than MAX_DEPTH shows.
        private fun flat(nodes: List<ASTNode>): List<String> {
            val words = StringBuilder()
            val pending = ArrayDeque(nodes.asReversed())
            while (pending.isNotEmpty()) {
                val node = pending.removeLast()
                when {
                    node.type == MarkdownTokenTypes.EOL || node.type == MarkdownTokenTypes.HARD_LINE_BREAK -> words.append('\n')
                    node.type in MARKERS -> Unit
                    node.children.isEmpty() -> words.append(source(node))
                    else -> pending.addAll(node.children.asReversed())
                }
            }
            return literal(words).lines().map(String::trim).filter(String::isNotEmpty)
        }

        private fun source(node: ASTNode): String = node.getTextInNode(text).toString()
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

    // Neighbouring spans with the same marks become one, so that a text is one span however the parser cut it.
    private fun merged(spans: List<Span>): List<Span> = spans.fold(mutableListOf()) { kept, span ->
        val last = kept.lastOrNull()
        if (last != null && last.copy(text = "") == span.copy(text = "")) {
            kept[kept.lastIndex] = last.copy(text = last.text + span.text)
        } else if (span.text.isNotEmpty()) {
            kept += span
        }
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

    // MAX_DEPTH bounds the blocks' nesting, and so this recursion.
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
