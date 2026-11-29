package dev.kestrel.screen.model

import kotlin.math.abs

/**
 * The one reading order of everything that shows text on a screen (spec 12.6): elements and OCR boxes alike form visual
 * lines, from top to bottom, and the items of a line go from left to right. An item joins the last line when its vertical
 * centre lies within the line's band (the union of the line's items) and the band's centre lies within the item, so that
 * items whose tops differ by a few pixels, as a text detector draws its boxes around the glyphs, stay on one line,
 * whether the first of them is smaller or taller than the others, while a tall item, such as a large number beside a
 * list, never pulls the rows beside it into its line: their centres lie in its band, but its centre lies in none of them.
 */
object ReadingOrder {
    /** [items] in reading order. */
    fun <T> of(items: List<T>, bounds: (T) -> IntRect): List<T> = lines(items, bounds).flatten()

    /** [items] as visual lines, from top to bottom, each from left to right. */
    fun <T> lines(items: List<T>, bounds: (T) -> IntRect): List<List<T>> {
        val lines = mutableListOf<MutableList<T>>()
        var bandTop = 0
        var bandBottom = 0
        for (item in items.sortedWith(compareBy({ bounds(it).top }, { bounds(it).left }))) {
            val box = bounds(item)
            if (lines.isNotEmpty() && joins(box, bandTop, bandBottom)) {
                lines.last() += item
                bandBottom = maxOf(bandBottom, box.bottom)
            } else {
                lines += mutableListOf(item)
                bandTop = box.top
                bandBottom = box.bottom
            }
        }
        return lines.map { line -> line.sortedBy { bounds(it).left } }
    }

    /**
     * Whether [next] goes on from [previous] as the next line of one wrapped paragraph does: it starts on a later line, right
     * below [previous] (a gap of at most half a line), at about the same left edge (within a line's height), in about the
     * same size (neither height more than half as tall again as the other). OCR splits a wrapped text into one box per
     * line, and the redactor reads such boxes as one text for the secrets that never contain a gap (spec 12.6).
     */
    fun continues(previous: IntRect, next: IntRect): Boolean {
        val height = minOf(previous.height, next.height)
        if (height <= 0) return false
        val gap = next.top - previous.bottom
        return next.top + next.bottom > previous.bottom * 2 && gap * 2 <= height &&
            maxOf(previous.height, next.height) * 2 <= height * 3 && abs(next.left - previous.left) <= height
    }

    /**
     * Whether [next] stands right after [previous] on one visual line, as the groups of one number do, also as separate
     * boxes or elements: the horizontal gap between them is at most the smaller one's height, about one line's height.
     * The boxes are the texts' own boxes: an OCR box, or an element's text box from the app's character locations
     * ([ScreenElement.textBounds]), and the element's box when the app gives no locations and for a field, whose gap is
     * its own box's ([TextBounds.candidates]). So the labels of a chart's
     * axis, a table's header cells and a weighted row's columns, whose views may touch, stand apart by their texts. This
     * is the one gap rule by which a card that several texts split joins them (spec 12.6).
     */
    fun adjacent(previous: IntRect, next: IntRect): Boolean = next.left - previous.right <= minOf(previous.height, next.height)

    // The centres compared at twice their size, so that no division rounds them.
    private fun joins(box: IntRect, bandTop: Int, bandBottom: Int): Boolean =
        box.top + box.bottom in bandTop * 2..bandBottom * 2 && bandTop + bandBottom in box.top * 2..box.bottom * 2
}
