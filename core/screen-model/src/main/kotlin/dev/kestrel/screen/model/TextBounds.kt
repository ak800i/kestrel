package dev.kestrel.screen.model

/**
 * Which element texts the snapshot measures by the box of their characters (spec 12.6). The redactor's gap rule
 * ([ReadingOrder.adjacent]) joins two texts of a split card only when they stand close, and a table's cell or a weighted
 * column fills its column, so the views of a row's cells touch while their texts stand far apart. Asking an app for
 * character locations is one round trip to its UI thread for each text, so the snapshot asks only where the answer can
 * change, and within a cap ([MAX_REQUESTS], [BUDGET_MILLIS]); past it, the view's box counts, which can only join more.
 */
object TextBounds {
    private val GROUP = 3..6

    /** At most this many text boxes are asked for in one snapshot. */
    const val MAX_REQUESTS = 16

    /** The asking for text boxes of one snapshot stops once it has taken this long; a request under way ends first. */
    const val BUDGET_MILLIS = 50L

    /** Whether [text] could be one group of a card or a JMBG that several texts split: one group of 3 to 6 digits. */
    fun wanted(text: String): Boolean {
        val group = text.trim()
        return group.length in GROUP && group.all(Character::isDigit)
    }

    /**
     * The indices of the [elements] whose text box could change the gap rule's answer: a [wanted] text of an element that
     * is no field, whose view stands on one visual line ([ReadingOrder.lines], by the views' boxes) next to the view of
     * another such text of the same window, adjacent by [ReadingOrder.adjacent]. A text's box lies inside its view's box
     * and is no taller, so it can turn an adjacent pair into one that is not, never the other way round: for every other
     * text, its box would change nothing. A feed's counts, beside icons and words, are no candidates. A field's gap is
     * measured by the field's own box, because fields side by side that each take one group of a number are one input
     * (spec 12.6), while the typed characters fill only the start of each field. The candidates come in reading order.
     */
    fun candidates(elements: List<ScreenElement>): List<Int> {
        val groups = elements.indices.filter { !elements[it].editable && elements[it].text?.let(::wanted) == true }
        val found = LinkedHashSet<Int>()
        for (window in groups.groupBy { elements[it].windowId }.values) {
            for (line in ReadingOrder.lines(window) { elements[it].bounds }) {
                for ((before, after) in line.zipWithNext()) {
                    if (ReadingOrder.adjacent(elements[before].bounds, elements[after].bounds)) {
                        found += before
                        found += after
                    }
                }
            }
        }
        return found.toList()
    }
}
