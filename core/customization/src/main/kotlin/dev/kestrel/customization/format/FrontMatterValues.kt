package dev.kestrel.customization.format

import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Parse
import org.snakeyaml.engine.v2.events.AliasEvent
import org.snakeyaml.engine.v2.events.CollectionEndEvent
import org.snakeyaml.engine.v2.events.MappingStartEvent
import org.snakeyaml.engine.v2.events.ScalarEvent
import org.snakeyaml.engine.v2.events.SequenceStartEvent
import org.snakeyaml.engine.v2.exceptions.YamlEngineException
import org.snakeyaml.engine.v2.nodes.Tag
import java.math.BigDecimal
import java.math.BigInteger

/** What every reader decodes from a front matter. toString prints only counts. */
sealed interface ValuesRead {
    /** No reader sees a front matter: the text has no opening fence, or no line closes it. */
    data object None : ValuesRead

    /** The parser itself cannot read it, so what another reader would decode from it is unknown. */
    data object Unreadable : ValuesRead

    /**
     * The decoded scalars as [lines] in their document's order: each mapping entry's key beside its value, a list's items
     * side by side on the line of their key, and a number as the digits that the core schema decodes; and how many
     * [escapes] the double-quoted scalars hold that decode to a character which the source does not show.
     */
    class Values(val lines: List<List<String>>, val escapes: Int) : ValuesRead {
        override fun toString(): String = "Values(lines=${lines.size}, escapes=$escapes)"
    }
}

/**
 * Every value that a reader of the format decodes from a front matter (spec 22.3.3 and 22.3.4), whatever Kestrel's own
 * rules of [FrontMatter] say about it: duplicate keys, anchors, tags, nesting and its size do not matter here, because a
 * lenient reader decodes them all. It walks the parser's events once, so that nothing builds a tree and no alias is
 * expanded but a scalar's, bounded by the size of a file ([Limits.FILE]). The write gate redacts these lines in one pass,
 * and the review counts their escapes.
 */
object FrontMatterValues {
    // The escapes that decode to a character which the source does not show; `\t`, `\n`, `\r`, `\"`, `\\`, `\/` and an
    // escaped space or line break show what they are.
    private val HIDING_ESCAPES = setOf('0', 'a', 'b', 'v', 'f', 'e', 'N', '_', 'L', 'P', 'x', 'u', 'U')

    fun of(text: String): ValuesRead {
        val block = when (val fenced = FrontMatter.fenced(text)) {
            Fenced.None, Fenced.NotClosed -> return ValuesRead.None
            is Fenced.Block -> fenced
        }
        if (block.yaml.encodeToByteArray().size > Limits.FILE) return ValuesRead.Unreadable
        return try {
            walk(block.yaml)
        } catch (e: YamlEngineException) {
            ValuesRead.Unreadable
        }
    }

    // One frame of the walk: a mapping, whose nodes are its keys and values in turn, or a list.
    private class Frame(val mapping: Boolean) {
        var key = true
    }

    private fun walk(yaml: String): ValuesRead.Values {
        val points = yaml.codePoints().toArray()
        val lines = mutableListOf<List<String>>()
        var line = mutableListOf<String>()
        fun end() {
            if (line.isNotEmpty()) lines += line
            line = mutableListOf()
        }
        val frames = ArrayList<Frame>()
        val anchored = HashMap<String, String>()
        var escapes = 0

        // A node takes its slot in its frame: a mapping's key starts a line, and its value or a list's item joins it.
        fun place(value: String?) {
            val frame = frames.lastOrNull()
            if (frame != null && frame.mapping && frame.key) end()
            if (value != null) line += value
            if (frame == null || (frame.mapping && !frame.key)) end()
            if (frame != null && frame.mapping) frame.key = !frame.key
        }
        val settings = LoadSettings.builder().setCodePointLimit(Limits.FILE + 1).setLabel("front matter").build()
        for (event in Parse(settings).parseString(yaml)) {
            when (event) {
                is ScalarEvent -> {
                    val value = decoded(event)
                    event.anchor.ifPresent { anchored[it.value] = value }
                    if (event.isDQuoted) escapes += hidingEscapes(points, event)
                    place(value)
                }
                is AliasEvent -> place(anchored[event.alias.value])
                is MappingStartEvent, is SequenceStartEvent -> {
                    val frame = frames.lastOrNull()
                    // A mapping's own entries are lines of their own; a list's items join the line of the key before it.
                    if (event is MappingStartEvent || frame == null || (frame.mapping && frame.key)) end()
                    frames += Frame(mapping = event is MappingStartEvent)
                }
                is CollectionEndEvent -> {
                    frames.removeAt(frames.lastIndex)
                    end()
                    frames.lastOrNull()?.let { if (it.mapping) it.key = !it.key }
                }
                else -> Unit
            }
        }
        end()
        return ValuesRead.Values(lines, escapes)
    }

    // A plain scalar that the core schema reads as a number is its digits, as a reader that decodes it shows them: a hex
    // or octal integer in decimal, a float in plain notation. Every other scalar is its decoded text.
    private fun decoded(event: ScalarEvent): String {
        val value = event.value
        return when (FrontMatter.tagOf(event)) {
            Tag.INT.value -> integer(value) ?: value
            Tag.FLOAT.value -> runCatching { BigDecimal(value).toPlainString() }.getOrNull() ?: value
            else -> value
        }
    }

    private fun integer(value: String): String? {
        val negative = value.startsWith("-")
        val digits = value.removePrefix("-").removePrefix("+")
        val number = when {
            digits.startsWith("0x") -> digits.drop(2).toBigIntegerOrNull(16)
            digits.startsWith("0o") -> digits.drop(2).toBigIntegerOrNull(8)
            else -> digits.toBigIntegerOrNull()
        } ?: return null
        return (if (negative) number.negate() else number).let(BigInteger::toString)
    }

    // The escapes in the scalar's source, which its marks give in code points of the front matter.
    private fun hidingEscapes(points: IntArray, event: ScalarEvent): Int {
        val start = event.startMark.map { it.index }.orElse(null) ?: return 0
        val end = event.endMark.map { it.index }.orElse(null) ?: return 0
        val source = String(points, start, end - start)
        var count = 0
        var at = 0
        while (at < source.length) {
            if (source[at] == '\\' && at + 1 < source.length) {
                if (source[at + 1] in HIDING_ESCAPES) count++
                at += 2
            } else {
                at++
            }
        }
        return count
    }
}
