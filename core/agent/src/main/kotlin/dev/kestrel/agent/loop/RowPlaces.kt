package dev.kestrel.agent.loop

import dev.kestrel.screen.model.MeasuredScroll
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScrollEvidence
import dev.kestrel.screen.model.ScrollMotion

/**
 * Where each row of a list's pages lies in the list (spec 11.4): the position that the list gives the row, or for a list
 * without positions the row's place counted from the first page, which a measured drag carries from one page to the next
 * ([ListPage.next]). A place names an item whatever its texts, so two equal rows keep two places. Once the pages cannot be
 * placed, no later page is.
 */
internal class RowPlaces {
    /** The places of one page's rows in reading order, the list's newest measured [motion], and its [offsets] ([ListPage]). */
    class Placed(val places: List<Int>, val motion: ScrollMotion?, val offsets: IntRange?)

    private var page: ListPage? = null
    private var keys: List<String?> = emptyList()

    /** Whether the list gives its rows positions, once a page showed it; null before the first page. */
    var positioned: Boolean? = null
        private set

    /** Why the pages cannot be placed, once they cannot. */
    var broken: String? = null
        private set

    /** Whether the next page can be placed only by a measured drag: the pages so far have rows without positions and are placed. */
    val needsMeasure: Boolean get() = broken == null && positioned == false

    /**
     * The places of the rows of [list] on [snapshot], a page that the drag [measured] reached and measured, or the first page;
     * null once the pages cannot be placed, with the reason in [broken].
     */
    fun add(snapshot: ScreenSnapshot, list: Int, measured: MeasuredScroll?): Placed? = place(snapshot, list, measured, again = false)

    /**
     * The places of the rows of [list] on [snapshot], the newest page read again with no drag since, as after a row that was
     * opened and left: a list without positions shows each row in its place only when every row is where it was, with its
     * texts; null when the rows moved or changed, after which no page is placed.
     */
    fun again(snapshot: ScreenSnapshot, list: Int): Placed? = place(snapshot, list, null, again = true)

    private fun place(snapshot: ScreenSnapshot, list: Int, measured: MeasuredScroll?, again: Boolean): Placed? {
        if (broken != null) return null
        val elements = snapshot.elements
        val listed = ListRows.of(snapshot, list, RowEffect.READ, null)
        if (listed.isEmpty()) return stop(NO_ROWS)
        val positions = listed.map { elements[it.index].listRow }
        val indexed = positions.all { it != null }
        if (positioned != null && positioned != indexed) return stop(ListPage.UNMEASURED)
        positioned = indexed
        if (indexed) {
            val rows = positions.filterNotNull()
            if (rows.toSet().size != rows.size) return stop(ListPage.UNMEASURED)
            return Placed(rows, null, null)
        }
        val viewport = elements[list]
        val bounds = listed.map { elements[it.index].bounds }
        val shown = listed.map { it.key }
        val before = page
        if (before != null && positions.any { it != null }) return stop(ListPage.UNMEASURED)
        if (again) {
            if (before == null || viewport.bounds != before.list.bounds || bounds != before.rows || shown != keys) return stop(MOVED)
            return Placed(bounds.indices.map { before.start + it }, before.motion, before.offsets)
        }
        val follow = when (val next = before?.next(viewport, bounds, measured) ?: Follow.At(0, null)) {
            is Follow.Conflict -> return stop(next.why)
            is Follow.At -> next
        }
        // A drag without scroll events left the list's content, and so what its last report said, as it was.
        val motion = when (val evidence = measured?.evidence) {
            is ScrollEvidence.Valid -> evidence.motion
            ScrollEvidence.Absent -> before?.motion
            else -> null
        }
        page = ListPage(viewport, bounds, follow.start, motion, follow.offsets)
        keys = shown
        return Placed(bounds.indices.map { follow.start + it }, motion, follow.offsets)
    }

    private fun stop(why: String): Placed? {
        broken = why
        return null
    }

    override fun toString(): String = "RowPlaces(positioned=$positioned, broken=${broken != null})"

    companion object {
        const val NO_ROWS = "a page showed no rows"
        const val MOVED = "the rows moved or changed while the list was not dragged"
    }
}
