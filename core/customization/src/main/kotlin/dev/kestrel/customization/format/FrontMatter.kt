package dev.kestrel.customization.format

import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Parse
import org.snakeyaml.engine.v2.events.AliasEvent
import org.snakeyaml.engine.v2.events.CollectionEndEvent
import org.snakeyaml.engine.v2.events.CollectionStartEvent
import org.snakeyaml.engine.v2.events.Event
import org.snakeyaml.engine.v2.events.MappingStartEvent
import org.snakeyaml.engine.v2.events.NodeEvent
import org.snakeyaml.engine.v2.events.ScalarEvent
import org.snakeyaml.engine.v2.exceptions.DuplicateKeyException
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException
import org.snakeyaml.engine.v2.exceptions.YamlEngineException
import org.snakeyaml.engine.v2.nodes.Tag
import org.snakeyaml.engine.v2.schema.CoreSchema
import java.util.Optional

/** Why a front matter is refused (spec 22.3.5): each is its fixed word, and the screen says it in Kestrel's words. */
enum class FrontMatterProblem(val wire: String) {
    NOT_CLOSED("not-closed"),
    TOO_LARGE("too-large"),
    SYNTAX("syntax"),
    DUPLICATE_KEY("duplicate-key"),
    ANCHOR("anchor"),
    TAG("tag"),
    TOO_DEEP("too-deep"),
    NOT_A_MAP("not-a-map"),

    /** A key of the root mapping that is no text, such as a number, null or a list. */
    KEY("key"),
}

/** A file's front matter as read, with the [body] after it. toString prints only counts. */
sealed interface FrontMatterRead {
    val body: String

    data class None(override val body: String) : FrontMatterRead {
        override fun toString(): String = "None(body=${body.length})"
    }

    /** The front matter's [fields], each by its key. */
    class Fields(val fields: Map<String, Any?>, override val body: String) : FrontMatterRead {
        override fun toString(): String = "Fields(keys=${fields.size}, body=${body.length})"
    }

    /** The parser refused it at the file's [line] (1-based, null when it names none), for [problem]. */
    data class Refused(val line: Int?, val problem: FrontMatterProblem, override val body: String) : FrontMatterRead {
        override fun toString(): String = "Refused(line=$line, problem=$problem)"
    }
}

/**
 * A text cut where its front matter ends, by the one rule of its fences: the front matter with both fences as the text
 * writes it ([head], empty when the text has none or no line closes it) and the [body] after it, which is [FrontMatter.read]'s
 * body; [head] followed by [body] is the text. toString prints only lengths.
 */
class FrontMatterParts(val head: String, val body: String) {
    override fun toString(): String = "FrontMatterParts(head=${head.length}, body=${body.length})"
}

/** Where a text's front matter stands: the one rule of its fences, which every reader of front matter uses. */
internal sealed interface Fenced {
    /** The text does not start with a fence, so no reader sees a front matter. */
    data object None : Fenced

    /** The text starts with a fence that no line closes, so no reader sees a front matter either. */
    data object NotClosed : Fenced

    /**
     * The front matter's [yaml], each of its lines ended by "\n" without a CR, so that the parser's marks count the lines
     * as the file does from its second line, and the [body] after the closing fence.
     */
    class Block(val yaml: String, val body: String) : Fenced
}

/**
 * The front matter of a Markdown file (spec 22.3.5; B81): a block between two lines of `---` at the start, read as
 * standard YAML with SnakeYAML Engine's core schema, bounded and safe. At most [LIMIT_BYTES] bytes in UTF-8, no duplicate
 * keys, no anchors or aliases (SnakeYAML's alias limit covers only collections), only the core schema's tags, a mapping
 * at the root whose keys are texts, and at most two levels of nesting. These rules are checked on the parser's events, one
 * at a time, before anything builds a tree of the text, so that no nesting can overflow a recursive composer; only a
 * front matter that passes them is loaded. Plain, quoted and block scalars are allowed. A refusal names the file's line
 * and a [FrontMatterProblem], never the parser's message, which quotes the file. These are Kestrel's rules for what it
 * reads into its prompts; what any reader decodes from a front matter, whatever these rules say, is [FrontMatterValues].
 */
object FrontMatter {
    const val LIMIT_BYTES = 16 * 1024
    private const val FENCE = "---"
    private const val MAX_DEPTH = 2
    private val CORE_TAGS = setOf(Tag.STR, Tag.INT, Tag.FLOAT, Tag.BOOL, Tag.NULL, Tag.MAP, Tag.SEQ).map { it.value }.toSet()
    private val RESOLVER = CoreSchema().scalarResolver

    // The file's line of the front matter's first line, right after the opening fence; SnakeYAML counts from 0.
    private const val FIRST_LINE = 2

    fun read(text: String): FrontMatterRead {
        val block = when (val fenced = fenced(text)) {
            Fenced.None -> return FrontMatterRead.None(text)
            Fenced.NotClosed -> return FrontMatterRead.Refused(1, FrontMatterProblem.NOT_CLOSED, text)
            is Fenced.Block -> fenced
        }
        val body = block.body
        if (block.yaml.encodeToByteArray().size > LIMIT_BYTES) return FrontMatterRead.Refused(null, FrontMatterProblem.TOO_LARGE, body)
        return try {
            events(block.yaml)?.let { (line, problem) -> return FrontMatterRead.Refused(line, problem, body) }
            val loaded = Load(settings()).loadFromString(block.yaml) as Map<*, *>? ?: return FrontMatterRead.Fields(emptyMap(), body)
            // The events allowed only texts as the root's keys, and the loader resolves them by the same schema.
            FrontMatterRead.Fields(loaded.entries.associate { (key, value) -> key as String to value }, body)
        } catch (e: DuplicateKeyException) {
            FrontMatterRead.Refused(markLine(e), FrontMatterProblem.DUPLICATE_KEY, body)
        } catch (e: MarkedYamlEngineException) {
            FrontMatterRead.Refused(markLine(e), FrontMatterProblem.SYNTAX, body)
        } catch (e: YamlEngineException) {
            FrontMatterRead.Refused(null, FrontMatterProblem.SYNTAX, body)
        }
    }

    /**
     * [text] as its front matter and its body (plan 8H's whole-plan review): what a writer of a file's body keeps byte for
     * byte, and the body that [read] gives, without reading the front matter's YAML.
     */
    fun parts(text: String): FrontMatterParts {
        val body = when (val fenced = fenced(text)) {
            Fenced.None, Fenced.NotClosed -> text
            is Fenced.Block -> fenced.body
        }
        return FrontMatterParts(text.substring(0, text.length - body.length), body)
    }

    internal fun fenced(text: String): Fenced {
        val lines = text.split('\n')
        if (lines.first().removeSuffix("\r") != FENCE) return Fenced.None
        val close = (1 until lines.size).firstOrNull { lines[it].removeSuffix("\r") == FENCE } ?: return Fenced.NotClosed
        return Fenced.Block(lines.subList(1, close).joinToString("") { it.removeSuffix("\r") + "\n" }, lines.drop(close + 1).joinToString("\n"))
    }

    /** The tag that the core schema gives a scalar: its own tag, or the one that its plain text resolves to. */
    internal fun tagOf(event: ScalarEvent): String =
        event.tag.orElse(null) ?: if (event.isPlain) RESOLVER.resolve(event.value, true).value else Tag.STR.value

    private fun settings(): LoadSettings = LoadSettings.builder()
        .setSchema(CoreSchema())
        .setAllowDuplicateKeys(false)
        .setMaxAliasesForCollections(0)
        .setAllowRecursiveKeys(false)
        .setCodePointLimit(LIMIT_BYTES + 1)
        .setLabel("front matter")
        .build()

    // The file's line and the problem of the first event that breaks a rule; null when none does. The root mapping is
    // level 1, and the parser stops at the first collection deeper than [MAX_DEPTH], so its depth is bounded.
    private fun events(yaml: String): Pair<Int?, FrontMatterProblem>? {
        var depth = 0
        var root = true
        var rootKey = true
        for (event in Parse(settings()).parseString(yaml)) {
            val line = event.startMark.map { it.line + FIRST_LINE }.orElse(null)
            if (event is AliasEvent || (event is NodeEvent && event.anchor.isPresent)) return line to FrontMatterProblem.ANCHOR
            val tag: Optional<String> = when (event) {
                is ScalarEvent -> event.tag
                is CollectionStartEvent -> event.tag
                else -> Optional.empty()
            }
            if (tag.isPresent && tag.get() !in CORE_TAGS) return line to FrontMatterProblem.TAG
            if (root && (event is ScalarEvent || event is CollectionStartEvent)) {
                if (event !is MappingStartEvent) return line to FrontMatterProblem.NOT_A_MAP
                root = false
            }
            // A node that starts in the root mapping is its key and its value in turn.
            if (depth == 1 && startsNode(event)) {
                if (rootKey && (event !is ScalarEvent || tagOf(event) != Tag.STR.value)) return line to FrontMatterProblem.KEY
                rootKey = !rootKey
            }
            when (event) {
                is CollectionStartEvent -> if (++depth > MAX_DEPTH) return line to FrontMatterProblem.TOO_DEEP
                is CollectionEndEvent -> depth--
                else -> Unit
            }
        }
        return null
    }

    private fun startsNode(event: Event): Boolean = event is ScalarEvent || event is CollectionStartEvent || event is AliasEvent

    private fun markLine(e: MarkedYamlEngineException): Int? = e.problemMark.map { it.line + FIRST_LINE }.orElse(null)
}
