package dev.kestrel.agent.loop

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
 * border. A component apart from the glyphs at either end, such as a compound icon, is left out. It gives no answer
 * ([Reading.Unclear]) when it cannot isolate the glyphs: an uneven background, a rectangle around the text, or a solid fill
 * where the glyphs should be.
 */
internal object TextInk {
    sealed interface Reading {
        data class Seen(val marks: Set<TextMark>) : Reading

        /** No answer, and [why], which the run's log counts. */
        data class Unclear(val why: Why) : Reading
    }

    enum class Why { BACKGROUND, NO_INK, BOXED, NO_GLYPHS, SOLID, PART_STRUCK }

    fun read(pixels: IntArray, width: Int): Reading {
        val height = pixels.size / width
        if (width < MIN_SIDE || height < MIN_SIDE) return Reading.Unclear(Why.NO_GLYPHS)
        val background = background(pixels, width, height) ?: return Reading.Unclear(Why.BACKGROUND)
        val ink = BooleanArray(pixels.size) { contrast(pixels[it], background) >= INK }
        val count = ink.count { it }
        if (count == 0 || count * 2 > pixels.size) return Reading.Unclear(Why.NO_INK)
        val box = Area(width, height, ink)
        if (box.boxed()) return Reading.Unclear(Why.BOXED)
        val text = box.textColumns() ?: return Reading.Unclear(Why.NO_GLYPHS)
        if (box.solid(text)) return Reading.Unclear(Why.SOLID)
        val struck = box.struck(text) ?: return Reading.Unclear(Why.PART_STRUCK)
        val red = red(pixels, width, background, text, box)
        return Reading.Seen(setOfNotNull(TextMark.STRUCK.takeIf { struck }, TextMark.RED.takeIf { red }))
    }

    // The colour of nearly the whole border, or null when the border is uneven, as a partly highlighted box's is.
    private fun background(pixels: IntArray, width: Int, height: Int): Int? {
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
        return mode.takeIf { border.count { contrast(it, mode) < FLAT } * 10 >= border.size * 9 }
    }

    // The ink of a text box: its columns, its rows and the column ranges of the glyphs.
    private class Area(val width: Int, val height: Int, val ink: BooleanArray) {
        fun at(x: Int, y: Int) = ink[y * width + x]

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
        fun lines(text: IntRange): List<IntRange> {
            val inked = (0 until height).filter { y -> text.any { at(it, y) } }
            val lines = mutableListOf<IntRange>()
            for (y in inked) {
                val last = lines.lastOrNull()
                if (last != null && y == last.last + 1) lines[lines.lastIndex] = last.first..y else lines += y..y
            }
            return lines
        }

        // Whether a thin line crosses the middle of every line of text, from its first glyph to its last; null when only
        // some lines are crossed.
        fun struck(text: IntRange): Boolean? {
            val crossed = lines(text).filter { it.count() >= MIN_LINE }.map { line ->
                val span = text.filter { x -> line.any { at(x, it) } }.let { it.first()..it.last() }
                if (span.count() <= line.count()) return@map false
                fun covered(y: Int) = y in line && span.count { at(it, y) } * 10 >= span.count() * 9
                fun thin(y: Int) = y !in line || span.count { at(it, y) } * 10 < span.count() * 7
                val margin = line.count() / 4
                val middle = (line.first + margin)..(line.last - margin)
                val thickest = maxOf(3, line.count() / 5)
                var y = middle.first
                var found = false
                while (y <= middle.last) {
                    if (!covered(y)) {
                        y++
                        continue
                    }
                    var end = y
                    while (covered(end + 1)) end++
                    if (end - y + 1 <= thickest && thin(y - 2) && thin(end + 2)) found = true
                    y = end + 1
                }
                found
            }
            return when {
                crossed.isEmpty() || crossed.none { it } -> false
                crossed.all { it } -> true
                else -> null
            }
        }
    }

    // Whether most of the glyphs' strong ink is red by hue and saturation, which orange, amber and pink are not.
    private fun red(pixels: IntArray, width: Int, background: Int, text: IntRange, box: Area): Boolean {
        val glyphs = (0 until box.height).flatMap { y -> text.filter { box.at(it, y) }.map { pixels[y * width + it] } }
        val strongest = glyphs.maxOf { contrast(it, background) }
        val strong = glyphs.filter { contrast(it, background) * 10 >= strongest * 6 }
        return strong.count(::isRed) * 10 >= strong.size * 6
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
    private const val MIN_LINE = 6
    private const val INK = 40
    private const val FLAT = 24
    private const val SOLID_TENTHS = 6
    private const val MIN_VALUE = 77
    private const val MIN_SATURATION = 33
    private const val RED_HUE = 15.0
}
