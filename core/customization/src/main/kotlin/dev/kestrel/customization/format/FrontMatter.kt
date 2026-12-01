package dev.kestrel.customization.format

import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Parse
import org.snakeyaml.engine.v2.events.AliasEvent
import org.snakeyaml.engine.v2.events.CollectionEndEvent
import org.snakeyaml.engine.v2.events.CollectionStartEvent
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
}

/** A file's front matter as read, with the [body] after it. toString prints only counts. */
sealed interface FrontMatterRead {
    val body: String

    data class None(override val body: String) : FrontMatterRead {
        override fun toString(): String = "None(body=${body.length})"
    }

    /**
     * The front matter's [fields], and every key and scalar value of it as YAML decodes it, in their order ([scalars]),
     * for the write gate.
     */
    class Fields(val fields: Map<String, Any?>, val scalars: List<String>, override val body: String) : FrontMatterRead {
        override fun toString(): String = "Fields(keys=${fields.size}, scalars=${scalars.size}, body=${body.length})"
    }

    /** The parser refused it at the file's [line] (1-based, null when it names none), for [problem]. */
    data class Refused(val line: Int?, val problem: FrontMatterProblem, override val body: String) : FrontMatterRead {
        override fun toString(): String = "Refused(line=$line, problem=$problem)"
    }
}

/**
 * The front matter of a Markdown file (spec 22.3.5; B81): a block between two lines of `---` at the start, read as
 * standard YAML with SnakeYAML Engine's core schema, bounded and safe. At most [LIMIT] characters, no duplicate keys, no
 * anchors or aliases (SnakeYAML's alias limit covers only collections), only the core schema's tags, a mapping at the root
 * and at most two levels of nesting. These rules are checked on the parser's events, one at a time, before anything builds
 * a tree of the text, so that no nesting can overflow a recursive composer; only a front matter that passes them is loaded.
 * Plain, quoted and block scalars are allowed. A refusal names the file's line and a [FrontMatterProblem], never the
 * parser's message, which quotes the file.
 */
object FrontMatter {
    const val LIMIT = 16 * 1024
    private const val FENCE = "---"
    private const val MAX_DEPTH = 2
    private val CORE_TAGS = setOf(Tag.STR, Tag.INT, Tag.FLOAT, Tag.BOOL, Tag.NULL, Tag.MAP, Tag.SEQ).map { it.value }.toSet()

    fun read(text: String): FrontMatterRead {
        val lines = text.split('\n')
        if (lines.first().removeSuffix("\r") != FENCE) return FrontMatterRead.None(text)
        val close = (1 until lines.size).firstOrNull { lines[it].removeSuffix("\r") == FENCE }
            ?: return FrontMatterRead.Refused(1, FrontMatterProblem.NOT_CLOSED, "")
        // Each line of the front matter ends with its line break, so that the parser's marks count the lines as the file does.
        val yaml = lines.subList(1, close).joinToString("") { it.removeSuffix("\r") + "\n" }
        val body = lines.drop(close + 1).joinToString("\n")
        if (yaml.codePointCount(0, yaml.length) > LIMIT) return FrontMatterRead.Refused(null, FrontMatterProblem.TOO_LARGE, body)
        return try {
            events(yaml)?.let { (line, problem) -> return FrontMatterRead.Refused(line, problem, body) }
            @Suppress("UNCHECKED_CAST")
            val fields = (Load(settings()).loadFromString(yaml) ?: return FrontMatterRead.Fields(emptyMap(), emptyList(), body)) as Map<Any?, Any?>
            if (fields.keys.any { it !is String }) return FrontMatterRead.Refused(FIRST_LINE, FrontMatterProblem.NOT_A_MAP, body)
            @Suppress("UNCHECKED_CAST")
            FrontMatterRead.Fields(fields as Map<String, Any?>, scalars(fields), body)
        } catch (e: DuplicateKeyException) {
            FrontMatterRead.Refused(markLine(e), FrontMatterProblem.DUPLICATE_KEY, body)
        } catch (e: MarkedYamlEngineException) {
            FrontMatterRead.Refused(markLine(e), FrontMatterProblem.SYNTAX, body)
        } catch (e: YamlEngineException) {
            FrontMatterRead.Refused(null, FrontMatterProblem.SYNTAX, body)
        }
    }

    private fun settings(): LoadSettings = LoadSettings.builder()
        .setSchema(CoreSchema())
        .setAllowDuplicateKeys(false)
        .setMaxAliasesForCollections(0)
        .setAllowRecursiveKeys(false)
        .setCodePointLimit(LIMIT + 1)
        .setLabel("front matter")
        .build()

    // The file's line and the problem of the first event that breaks a rule; null when none does. The root mapping is
    // level 1, and the parser stops at the first collection deeper than [MAX_DEPTH], so its depth is bounded.
    private fun events(yaml: String): Pair<Int?, FrontMatterProblem>? {
        var depth = 0
        var root = true
        for (event in Parse(settings()).parseString(yaml)) {
            val line = event.startMark.map { it.line + 2 }.orElse(null)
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
            when (event) {
                is CollectionStartEvent -> if (++depth > MAX_DEPTH) return line to FrontMatterProblem.TOO_DEEP
                is CollectionEndEvent -> depth--
                else -> Unit
            }
        }
        return null
    }

    // Each key and scalar value of [value], in their order: a mapping's key before its value.
    private fun scalars(value: Any?): List<String> = when (value) {
        null -> emptyList()
        is Map<*, *> -> value.entries.flatMap { scalars(it.key) + scalars(it.value) }
        is Collection<*> -> value.flatMap { scalars(it) }
        else -> listOf(value.toString())
    }

    // The front matter's first line in the file, right after the opening fence.
    private const val FIRST_LINE = 2

    // The file's line: the front matter's lines start after the opening fence, and SnakeYAML counts from 0.
    private fun markLine(e: MarkedYamlEngineException): Int? = e.problemMark.map { it.line + 2 }.orElse(null)
}
