package dev.kestrel.customization.format

import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.html.entities.Entities
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * The files that a skill's `SKILL.md` links to, and which of its files the model may read (spec 22.6.1; B72, B74; plan
 * 8F, "Changes to the design" 7 and 8). Links are read as CommonMark reads them, with JetBrains' `markdown` parser, the
 * project's one Markdown reader, so a link in a code span or block is no link and an image is none either; only a
 * relative target without a scheme that stays inside the skill's folder counts, one level from `SKILL.md`.
 */
object SkillLinks {
    private const val SCRIPTS = "scripts/"
    private val TEXT_EXTENSIONS = setOf("md", "txt", "json", "csv")
    private val SCHEME = Regex("""^[A-Za-z][A-Za-z0-9+.\-]*:""")
    private val REFERENCE = Regex("""\\([!-/:-@\[-`{-~])|&#([0-9]{1,7});|&#[xX]([0-9a-fA-F]{1,6});|&[A-Za-z][A-Za-z0-9]*;""")
    private val SPACES = Regex("""\s+""")
    private val HEX = Regex("""[0-9A-Fa-f]{2}""")
    private val flavour = GFMFlavourDescriptor()

    /**
     * The files that [body] links to, as paths relative to the skill's folder: inline links and reference links whose
     * target is relative and has no scheme, read with its `./` and `%xx`, without its `#…` and `?…`, and inside the
     * folder; each once, in the order in which the body first names it.
     */
    fun of(body: String): List<String> {
        val tree = MarkdownParser(flavour, cancellationToken = CancellationToken.NonCancellable).buildMarkdownTreeFromString(body)
        val nodes = walk(tree)
        val definitions = HashMap<String, String>()
        for (node in nodes.filter { it.type == MarkdownElementTypes.LINK_DEFINITION }) {
            val label = node.child(MarkdownElementTypes.LINK_LABEL)?.let { label(body, it) } ?: continue
            val destination = node.child(MarkdownElementTypes.LINK_DESTINATION) ?: continue
            definitions.putIfAbsent(label, body.of(destination))
        }
        return nodes.mapNotNull { node ->
            when (node.type) {
                MarkdownElementTypes.INLINE_LINK -> node.child(MarkdownElementTypes.LINK_DESTINATION)?.let { body.of(it) }
                MarkdownElementTypes.FULL_REFERENCE_LINK, MarkdownElementTypes.SHORT_REFERENCE_LINK -> reference(body, node)?.let(definitions::get)
                else -> null
            }
        }.mapNotNull(::target).distinct()
    }

    /**
     * Whether the model may read a skill's [file] (its path relative to the skill's folder) with [bytes]: a text file by its
     * extension (`.md`, `.txt`, `.json`, `.csv`, in any case) or any file under `scripts/`, whose bytes are text by
     * [TextFile]'s rule. Every other file is "Kept, not read by the model", and a script is never run (D46).
     */
    fun loadable(file: String, bytes: ByteArray): Boolean {
        val extension = file.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        return (script(file) || extension in TEXT_EXTENSIONS) && TextFile.read(bytes) is TextRead.Text
    }

    /** Whether a skill's [file] (its path relative to the skill's folder) is a script: any file under `scripts/` (spec 22.6.1), which Kestrel never runs (D46). */
    fun script(file: String): Boolean = file.startsWith(SCRIPTS)

    // Every node of [root] in document order, without the inside of an image, which links to nothing that the model may
    // read. Iterative, so that no nesting of the owner's text can overflow a stack.
    private fun walk(root: ASTNode): List<ASTNode> {
        val nodes = mutableListOf<ASTNode>()
        val stack = ArrayDeque(listOf(root))
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            nodes += node
            if (node.type != MarkdownElementTypes.IMAGE) node.children.asReversed().forEach(stack::addLast)
        }
        return nodes
    }

    // A reference link's label: its own, or for a collapsed one (`[text][]`) and a shortcut one, its text's.
    private fun reference(body: String, node: ASTNode): String? {
        val own = node.child(MarkdownElementTypes.LINK_LABEL)?.let { label(body, it) }
        return own?.takeIf { it.isNotEmpty() } ?: node.child(MarkdownElementTypes.LINK_TEXT)?.let { label(body, it) }
    }

    // A label as CommonMark matches it: without its brackets, its white space one space, case folded.
    private fun label(body: String, node: ASTNode): String =
        body.of(node).removePrefix("[").removeSuffix("]").trim().replace(SPACES, " ").lowercase()

    // [destination] as a path inside the skill's folder, or null: no scheme, no fragment alone, not absolute, its escapes
    // and `%xx` read, its `#…` and `?…` cut, its `./` and `..` resolved without leaving the folder.
    private fun target(destination: String): String? {
        val raw = literal(destination.trim().removeSurrounding("<", ">"))
        if (raw.isEmpty() || raw.startsWith("#") || raw.startsWith("/") || SCHEME.containsMatchIn(raw)) return null
        val decoded = percentDecoded(raw.substringBefore('#').substringBefore('?')) ?: return null
        val segments = ArrayDeque<String>()
        for (segment in decoded.split('/')) {
            when (segment) {
                "." -> Unit
                ".." -> segments.removeLastOrNull() ?: return null
                else -> segments.addLast(segment)
            }
        }
        return segments.joinToString("/").takeIf { it.isNotEmpty() && !Layout.unsafe(it) }
    }

    // [text] with CommonMark's backslash escapes and character references read.
    private fun literal(text: String): String = REFERENCE.replace(text) { match ->
        val (escaped, decimal, hex) = match.destructured
        when {
            escaped.isNotEmpty() -> escaped
            decimal.isNotEmpty() -> character(decimal.toInt())
            hex.isNotEmpty() -> character(hex.toInt(16))
            else -> Entities.map[match.value]?.let(::character) ?: match.value
        }
    }

    private fun character(code: Int): String =
        if (code == 0 || !Character.isValidCodePoint(code) || code in Char.MIN_SURROGATE.code..Char.MAX_SURROGATE.code) "\uFFFD" else String(Character.toChars(code))

    // [text] with each `%xx` read as a byte of UTF-8; null when an escape is broken or its bytes are no UTF-8.
    private fun percentDecoded(text: String): String? {
        if ('%' !in text) return text
        val bytes = ByteArrayOutputStream()
        var at = 0
        while (at < text.length) {
            val percent = text.indexOf('%', at).takeIf { it >= 0 } ?: text.length
            bytes.write(text.substring(at, percent).encodeToByteArray())
            if (percent == text.length) break
            val hex = text.substring(percent + 1, minOf(percent + 3, text.length))
            if (!HEX.matches(hex)) return null
            bytes.write(hex.toInt(16))
            at = percent + 3
        }
        val decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        } catch (e: CharacterCodingException) {
            null
        }
    }

    private fun ASTNode.child(type: IElementType): ASTNode? = children.firstOrNull { it.type == type }

    private fun String.of(node: ASTNode): String = node.getTextInNode(this).toString()
}
