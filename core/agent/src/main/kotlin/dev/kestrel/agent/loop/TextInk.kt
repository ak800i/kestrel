package dev.kestrel.agent.loop

import dev.kestrel.agent.port.InkTrace
import dev.kestrel.agent.port.LineTrace
import kotlin.math.abs

/** A mark that an app drew on a text, which its tree does not hold. */
internal enum class TextMark(val wire: String) {
    RED("red text"),
    STRUCK("strikethrough"),
    ;

    companion object {
        /** [marks] as the model reads them, in this enum's order. */
        fun said(marks: Set<TextMark>): String = marks.sortedBy { it.ordinal }.joinToString { it.wire }
    }
}

/**
 * Reads the marks that an app drew on one text from the pixels of the text's box (spec 11.6): red glyphs and a line
 * through them. It reads glyph-like ink on a flat background only. The background is the colour of nearly the whole
 * border. A component apart from the glyphs at either end, such as a compound icon, is left out. A text's glyphs lie inside
 * its box, so a line of ink that runs into the box's top or bottom edge is not this text's alone: a neighbour's glyphs that
 * the box cuts, which are left out, or this text cut by the list's edge or joined by a line drawn across the screen, such
 * as Android's pointer location draws, whose rows would move the middle that a strike must cross. It gives no answer
 * ([Reading.Unclear]) when it cannot isolate the glyphs: an uneven background, a rectangle around the text, a solid fill
 * where the glyphs should be, or no line of text that lies wholly inside the box. A line of one colour along an edge of the
 * box, which another view drew over the text's, is not its background and is left out first.
 */
internal object TextInk {
    sealed interface Reading {
        data class Seen(val marks: Set<TextMark>) : Reading

        /** No answer, and [why], which the run's log counts. */
        data class Unclear(val why: Why) : Reading
    }

    enum class Why { BACKGROUND, NO_INK, BOXED, NO_GLYPHS, SOLID, PART_STRUCK, CUT }

    /** A [reading] with the measurements behind it ([trace]), which only a debug build's record keeps. */
    class Measured(val reading: Reading, val trace: InkTrace)

    fun read(pixels: IntArray, width: Int): Reading = measure(pixels, width).reading

    fun measure(pixels: IntArray, width: Int): Measured {
        var trace = InkTrace(width, pixels.size / width)
        fun answer(reading: Reading): Measured {
            val decision = when (reading) {
                is Reading.Seen -> if (reading.marks.isEmpty()) "seen" else "seen ${TextMark.said(reading.marks)}"
                is Reading.Unclear -> "unclear ${reading.why.name.lowercase()}"
            }
            return Measured(reading, trace.copy(decision = decision))
        }
        if (width < MIN_SIDE || pixels.size / width < MIN_SIDE) return answer(Reading.Unclear(Why.NO_GLYPHS))
        val inner = Inner.of(pixels, width)
        val (background, flat) = background(inner.pixels, inner.width)
        trace = trace.copy(edges = inner.edges.takeIf { edges -> edges.any { it > 0 } }, flatBorder = flat)
        if (flat < FLAT_BORDER) return answer(Reading.Unclear(Why.BACKGROUND))
        val contrasts = IntArray(inner.pixels.size) { contrast(inner.pixels[it], background) }
        val box = Area(inner.width, inner.height, contrasts)
        val count = box.inkCount
        trace = trace.copy(ink = count)
        if (count == 0 || count * 2 > inner.pixels.size) return answer(Reading.Unclear(Why.NO_INK))
        if (box.boxed()) return answer(Reading.Unclear(Why.BOXED))
        val text = box.textColumns() ?: return answer(Reading.Unclear(Why.NO_GLYPHS))
        trace = trace.copy(text = listOf(text.first, text.last))
        if (box.solid(text)) return answer(Reading.Unclear(Why.SOLID))
        val lines = box.lineTraces(text)
        trace = trace.copy(lines = lines)
        val whole = lines.filterNot { it.cut }
        if (whole.isEmpty()) return answer(Reading.Unclear(Why.CUT))
        val (strong, red) = red(inner.pixels, inner.width, background, text, box, whole)
        trace = trace.copy(strong = strong, red = red)
        val crossed = whole.mapNotNull { it.crossed }
        val struck = when {
            crossed.none { it } -> false
            crossed.all { it } -> true
            else -> return answer(Reading.Unclear(Why.PART_STRUCK))
        }
        return answer(Reading.Seen(setOfNotNull(TextMark.STRUCK.takeIf { struck }, TextMark.RED.takeIf { red * 10 >= strong * 6 })))
    }

    /**
     * A text box without the lines along its edges that are one colour from end to end and not the background's, such as
     * the edge or shadow of an app bar that lies over a list's first row: at most [EDGE_LINES] on each side. [edges] counts
     * the lines left out at the top, bottom, left and right; coordinates within the box count from what is left.
     */
    private class Inner(val pixels: IntArray, val width: Int, val height: Int, val edges: List<Int>) {
        companion object {
            fun of(box: IntArray, width: Int): Inner {
                val height = box.size / width
                fun row(y: Int) = IntArray(width) { box[y * width + it] }
                fun column(x: Int) = IntArray(height) { box[it * width + x] }
                fun uniform(line: IntArray): Int? = line[0].takeIf { colour -> line.all { contrast(it, colour) < FLAT } }
                val lines = listOf<(Int) -> IntArray>({ row(it) }, { row(height - 1 - it) }, { column(it) }, { column(width - 1 - it) })
                val sides = listOf(height, height, width, width)
                // The uniform lines from each edge inward, and the background of the box without them.
                val colours = lines.mapIndexed { side, line ->
                    (0 until EDGE_LINES).map { uniform(line(it)) }.takeWhile { it != null }.filterNotNull().takeIf { it.size * 2 + MIN_SIDE <= sides[side] }.orEmpty()
                }
                val ground = background(crop(box, width, colours.map { it.size }), width - colours[2].size - colours[3].size).first
                // Only lines that differ from the background are left out, from the edge inward.
                val edges = colours.map { line -> line.takeWhile { contrast(it, ground) >= FLAT }.size }
                return Inner(crop(box, width, edges), width - edges[2] - edges[3], height - edges[0] - edges[1], edges)
            }

            private fun crop(box: IntArray, width: Int, edges: List<Int>): IntArray {
                val (top, bottom, left, right) = edges
                val height = box.size / width
                val inner = width - left - right
                return IntArray(inner * (height - top - bottom)) { box[(top + it / inner) * width + left + it % inner] }
            }
        }
    }

    // The colour of most of the border, and the share of the border near it in per mille; an uneven border, as a partly
    // highlighted box's is, has too small a share.
    private fun background(pixels: IntArray, width: Int, height: Int = pixels.size / width): Pair<Int, Int> {
        val border = buildList {
            for (x in 0 until width) {
                add(pixels[x])
                add(pixels[(height - 1) * width + x])
            }
            for (y in 1 until height - 1) {
                add(pixels[y * width])
                add(pixels[y * width + width - 1])
            }
        }
        val mode = border.groupingBy { it }.eachCount().maxBy { it.value }.key
        return mode to border.count { contrast(it, mode) < FLAT } * 1000 / border.size
    }

    // The ink of a text box, by each pixel's contrast with the background: its columns, its rows and the column ranges of
    // the glyphs.
    private class Area(val width: Int, val height: Int, private val contrasts: IntArray) {
        fun at(x: Int, y: Int) = contrasts[y * width + x] >= INK

        private fun faint(x: Int, y: Int) = contrasts[y * width + x].let { it >= INK / 2 && it < INK }

        val inkCount = contrasts.count { it >= INK }

        private val rows = (0 until height).filter { y -> (0 until width).any { at(it, y) } }
        private val columns = (0 until width).filter { x -> (0 until height).any { at(x, it) } }

        // A line around all of the ink, such as a selection rectangle, is no glyph.
        fun boxed(): Boolean {
            val left = columns.first()
            val right = columns.last()
            val top = rows.first()
            val bottom = rows.last()
            fun row(y: Int) = (left..right).count { at(it, y) } * 10 >= (right - left + 1) * 9
            fun column(x: Int) = (top..bottom).count { at(x, it) } * 10 >= (bottom - top + 1) * 9
            return row(top) && row(bottom) && column(left) && column(right)
        }

        // The columns of the glyphs: the ink in runs of columns, without a run at either end that a wide gap parts from the
        // widest run and that is no wider than 1.5 times its own height, such as a compound icon.
        fun textColumns(): IntRange? {
            val gap = maxOf(3, (rows.last() - rows.first() + 1) * 45 / 100)
            val runs = mutableListOf<IntRange>()
            for (x in columns) {
                val last = runs.lastOrNull()
                if (last != null && x - last.last <= gap) runs[runs.lastIndex] = last.first..x else runs += x..x
            }
            val widest = runs.maxBy { it.last - it.first }
            fun icon(run: IntRange): Boolean {
                val ys = (0 until height).filter { y -> run.any { at(it, y) } }
                return run != widest && run.last - run.first + 1 <= (ys.last() - ys.first() + 1) * 3 / 2
            }
            val kept = runs.dropWhile(::icon).dropLastWhile(::icon)
            return kept.takeIf { it.isNotEmpty() }?.let { it.first().first..it.last().last }
        }

        // Glyphs leave most of their box empty; a solid fill where they should be cannot be read.
        fun solid(text: IntRange): Boolean {
            val ys = lines(text).flatMap { it.toList() }
            val filled = ys.sumOf { y -> text.count { at(it, y) } }
            return filled * 10 > ys.size * text.count() * SOLID_TENTHS
        }

        // The rows of each line of text within [text], parted by empty rows.
        private fun lines(text: IntRange): List<IntRange> {
            val inked = (0 until height).filter { y -> text.any { at(it, y) } }
            val lines = mutableListOf<IntRange>()
            for (y in inked) {
                val last = lines.lastOrNull()
                if (last != null && y == last.last + 1) lines[lines.lastIndex] = last.first..y else lines += y..y
            }
            return lines
        }

        // Each line of text within [text] and whether a thin line crosses its middle from its first glyph to its last.
        fun lineTraces(text: IntRange): List<LineTrace> = lines(text).map { line ->
            val span = text.filter { x -> line.any { at(x, it) } }.let { it.first()..it.last() }
            val margin = line.count() / 4
            val middle = (line.first + margin)..(line.last - margin)
            val thickest = maxOf(3, line.count() / 5)
            val runs = line.map { y -> y to longestRun(span, y) }
            val longest = runs.maxBy { it.second }
            LineTrace(
                line.first, line.last, span.first, span.last, listOf(middle.first, middle.last), thickest, longest.second, longest.first,
                line.map { y -> span.count { at(it, y) } }, line.map { y -> span.count { faint(it, y) } },
                crossed(line, span, middle, thickest).takeIf { line.count() >= MIN_LINE }, cut = line.first == 0 || line.last == height - 1,
            )
        }

        private fun longestRun(span: IntRange, y: Int): Int {
            var longest = 0
            var run = 0
            for (x in span) {
                run = if (at(x, y)) run + 1 else 0
                longest = maxOf(longest, run)
            }
            return longest
        }

        // Whether a run of rows of at most [thickest] within [middle], each inked across 90% of [span], has a thin row two
        // rows above and below it.
        private fun crossed(line: IntRange, span: IntRange, middle: IntRange, thickest: Int): Boolean {
            if (span.count() <= line.count()) return false
            fun covered(y: Int) = y in line && span.count { at(it, y) } * 10 >= span.count() * 9
            fun thin(y: Int) = y !in line || span.count { at(it, y) } * 10 < span.count() * 7
            var y = middle.first
            while (y <= middle.last) {
                if (!covered(y)) {
                    y++
                    continue
                }
                var end = y
                while (covered(end + 1)) end++
                if (end - y + 1 <= thickest && thin(y - 2) && thin(end + 2)) return true
                y = end + 1
            }
            return false
        }
    }

    // The strong ink of the glyphs of [lines] and how much of it is red by hue and saturation, which orange, amber and pink
    // are not.
    private fun red(pixels: IntArray, width: Int, background: Int, text: IntRange, box: Area, lines: List<LineTrace>): Pair<Int, Int> {
        val glyphs = lines.flatMap { it.top..it.bottom }.flatMap { y -> text.filter { box.at(it, y) }.map { pixels[y * width + it] } }
        val strongest = glyphs.maxOf { contrast(it, background) }
        val strong = glyphs.filter { contrast(it, background) * 10 >= strongest * 6 }
        return strong.size to strong.count(::isRed)
    }

    private fun isRed(pixel: Int): Boolean {
        val high = maxOf(pixel.r, pixel.g, pixel.b)
        val low = minOf(pixel.r, pixel.g, pixel.b)
        if (high != pixel.r || high < MIN_VALUE || (high - low) * 100 < high * MIN_SATURATION) return false
        val hue = 60.0 * (pixel.g - pixel.b) / (high - low)
        return hue in -RED_HUE..RED_HUE
    }

    private fun contrast(a: Int, b: Int) = maxOf(abs(a.r - b.r), abs(a.g - b.g), abs(a.b - b.b))

    private val Int.r get() = (this ushr 16) and 255
    private val Int.g get() = (this ushr 8) and 255
    private val Int.b get() = this and 255

    private const val MIN_SIDE = 4
    private const val EDGE_LINES = 3
    private const val MIN_LINE = 6
    private const val INK = 40
    private const val FLAT = 24
    private const val FLAT_BORDER = 900
    private const val SOLID_TENTHS = 6
    private const val MIN_VALUE = 77
    private const val MIN_SATURATION = 33
    private const val RED_HUE = 15.0
}
