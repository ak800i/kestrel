package dev.kestrel.screen.model

/**
 * The reading order of boxes on a screen, such as OCR lines (spec 12.6): boxes form visual lines, from top to bottom,
 * and the boxes of a line go from left to right. A box joins a line when its vertical extent overlaps the line's band
 * (the extent of the line's first box) by at least half of the box's height, so that the boxes of one line whose tops
 * differ by a few pixels, as a text detector draws them around the glyphs, stay in their order.
 */
object ReadingOrder {
    fun <T> of(items: List<T>, bounds: (T) -> IntRect): List<T> {
        val lines = mutableListOf<MutableList<T>>()
        var bandTop = 0
        var bandBottom = 0
        for (item in items.sortedWith(compareBy({ bounds(it).top }, { bounds(it).left }))) {
            val box = bounds(item)
            val overlap = minOf(box.bottom, bandBottom) - maxOf(box.top, bandTop)
            if (lines.isNotEmpty() && overlap * 2 >= box.height) {
                lines.last() += item
            } else {
                lines += mutableListOf(item)
                bandTop = box.top
                bandBottom = box.bottom
            }
        }
        return lines.flatMap { line -> line.sortedBy { bounds(it).left } }
    }
}
