package dev.kestrel.safety

import dev.kestrel.commands.text.Normalizer
import dev.kestrel.commands.text.Plain

/**
 * The one map between a screen's texts and their joined plain form (spec 12.6). The pass reads the texts that the screen
 * shows ([ScreenLine.Part.shown]) in their reading order, and after them the texts that it does not show, so that a
 * field's name or description never stands between two values; each text in its plain form ([Normalizer.plain]), joined
 * by line breaks. Each range of the joined form maps back to the texts by position, never by searching for a part's
 * characters.
 */
internal class Joined(private val lines: List<ScreenLine>, prepare: (String) -> String) {
    private class Slot(val line: Int, val part: Int)

    private val slots: List<Slot> = lines.flatMapIndexed { index, line -> line.parts.indices.filter { line.parts[it].shown }.map { Slot(index, it) } } +
        lines.flatMapIndexed { index, line -> line.parts.indices.filter { !line.parts[it].shown }.map { Slot(index, it) } }

    /** How many texts the screen shows; they are the texts 0 until [shownCount], in reading order. */
    val shownCount: Int = lines.sumOf { line -> line.parts.count { it.shown } }

    private val sources: List<String> = slots.map { prepare(lines[it.line].parts[it.part].text) }
    private val plains: List<Plain> = sources.map(Normalizer::plain)

    /** The texts' plain forms joined by line breaks. */
    val plain: String = plains.joinToString("\n") { it.text }

    // Where each text starts in [plain], and one more entry past the end.
    private val starts = IntArray(slots.size + 1).also { starts ->
        for (index in slots.indices) starts[index + 1] = starts[index] + plains[index].text.length + 1
    }

    val textCount: Int get() = slots.size

    val lineCount: Int get() = lines.size

    /** How many visual lines the lines stand on. */
    val visualLineCount: Int = (lines.maxOfOrNull { it.visualLine } ?: -1) + 1

    // For each text, the run of texts that a checksummed number may join it to ([joins]). Every other text has a run of its
    // own.
    private val joinRuns = IntArray(slots.size).also { runs ->
        var next = 0
        for (text in slots.indices) {
            runs[text] = if (text > 0 && joinable(text - 1, text)) runs[text - 1] else next++
        }
    }

    // Whether the texts [before] and [after], one right after the other in the joined form, may be joined (spec 12.6): two
    // plain texts inside one line, or on lines that stand right after one another on a visual line when neither is
    // interactive; or two fields' values on lines that stand right after one another on a visual line.
    private fun joinable(before: Int, after: Int): Boolean {
        val from = slots[before].line
        val to = slots[after].line
        val next = to == from + 1 && lines[to].adjacent
        return when {
            role(before) == ScreenLine.Role.TEXT && role(after) == ScreenLine.Role.TEXT ->
                from == to || (next && !lines[from].interactive && !lines[to].interactive)
            role(before) == ScreenLine.Role.VALUE && role(after) == ScreenLine.Role.VALUE -> next
            else -> false
        }
    }

    /** The role of [text] on the screen. */
    fun role(text: Int): ScreenLine.Role = lines[slots[text].line].parts[slots[text].part].role

    /**
     * Whether a number that a checksum proves may join the texts [from] and [to] (spec 12.6), the screen's structure for
     * it, with only such texts between them: plain texts that the screen shows, inside one line (such as a clickable
     * row's texts) or on lines that stand right after one another on one visual line ([ScreenLine.adjacent]) and are not
     * interactive; or fields' values on lines that stand right after one another on one visual line, as a payment form's
     * fields that each take one group of a card do. So a column of numbers, a row of tabs or picker cells, a chart's
     * spread axis labels and a field beside a text never join into a card, while a card that a row's texts, a row of
     * close texts or OCR boxes, or a row of fields splits does.
     */
    fun joins(from: Int, to: Int): Boolean = joinRuns[from] == joinRuns[to]

    /** The index of the text that holds [offset] of [plain] (a line break between two texts belongs to the first). */
    fun textAt(offset: Int): Int {
        var low = 0
        var high = slots.size - 1
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (starts[middle] <= offset) low = middle else high = middle - 1
        }
        return low
    }

    /** The line of [text]. */
    fun lineOf(text: Int): Int = slots[text].line

    /** Where [text] stands in [plain]. */
    fun range(text: Int): IntRange = starts[text] until starts[text] + plains[text].text.length

    fun visualLine(line: Int): Int = lines[line].visualLine

    fun context(line: Int): List<Int> = lines[line].context

    /**
     * [plain] without the line breaks that join two lines of one wrapped paragraph: before the first shown text of a line
     * that [ScreenLine.continues] the line before it, when the text before it is that line's last shown text.
     */
    fun unwrapped(): Unwrapped {
        val out = StringBuilder(plain.length)
        val positions = IntArray(plain.length)
        for (text in slots.indices) {
            if (text > 0 && !wraps(text)) {
                positions[out.length] = starts[text] - 1
                out.append('\n')
            }
            for (at in range(text)) {
                positions[out.length] = at
                out.append(plain[at])
            }
        }
        return Unwrapped(out.toString(), positions)
    }

    private fun wraps(text: Int): Boolean =
        text in 1 until shownCount && lines[slots[text].line].continues && slots[text - 1].line == slots[text].line - 1

    /** [plain] with some joints removed ([unwrapped]), and the place in [plain] of each of its characters. */
    class Unwrapped(val text: String, private val positions: IntArray) {
        fun plainRange(range: IntRange): IntRange = positions[range.first]..positions[range.last]
    }

    /** The characters that [range] of [plain] covers in the texts, text by text, without the line breaks that join them. */
    fun value(range: IntRange): String = pieces(range).joinToString("") { (text, source) -> sources[text].substring(source) }

    /**
     * Each line's texts with each of [parts] (ranges of [plain], in order and apart, each with its replacement) replaced
     * where it covers a text: a part that spans several texts is written into each of them, at the place of the
     * characters that it covers there, and a text's piece with no letter or digit stays as it is.
     */
    fun split(parts: List<Pair<IntRange, String>>): List<List<String>> {
        val replaced = List(slots.size) { mutableListOf<Pair<IntRange, String>>() }
        for ((range, replacement) in parts) {
            for ((text, source) in pieces(range)) {
                if (sources[text].substring(source).any(Char::isLetterOrDigit)) replaced[text] += source to replacement
            }
        }
        val texts = sources.mapIndexed { index, text ->
            if (replaced[index].isEmpty()) return@mapIndexed text
            val out = StringBuilder(text.length)
            var last = 0
            for ((range, replacement) in replaced[index]) {
                out.append(text, last, range.first).append(replacement)
                last = range.last + 1
            }
            out.append(text, last, text.length).toString()
        }
        val byLine = lines.map { line -> arrayOfNulls<String>(line.parts.size) }
        for ((index, slot) in slots.withIndex()) byLine[slot.line][slot.part] = texts[index]
        return byLine.map { line -> line.map { it!! } }
    }

    // The texts that [range] of [plain] covers, each with the range of its source that the covered characters came from.
    private fun pieces(range: IntRange): List<Pair<Int, IntRange>> {
        val pieces = mutableListOf<Pair<Int, IntRange>>()
        var text = textAt(range.first)
        while (text < slots.size && starts[text] <= range.last) {
            val from = maxOf(range.first, starts[text]) - starts[text]
            val to = minOf(range.last + 1, starts[text] + plains[text].text.length) - starts[text]
            if (from < to) pieces += text to plains[text].source(from until to)
            text++
        }
        return pieces
    }
}
