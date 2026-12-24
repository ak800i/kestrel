package dev.kestrel.agent.loop

import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.MeasuredScroll
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScrollEvidence
import dev.kestrel.screen.model.ScrollMotion

/**
 * One page of a read of a list without row positions (spec 11.4): the [list], its rows' bounds in reading order and their
 * [keys] ([RowKey]), the place of its first row in the merged list ([start]), the newest measured [motion] of the list's
 * content, null before any, and the offsets between the list's own item positions and the merged list's that every page's
 * reported range allows so far ([offsets], null before any range).
 */
internal class ListPage(
    val list: ScreenElement,
    val rows: List<IntRect>,
    val keys: List<String?>,
    val start: Int,
    val motion: ScrollMotion?,
    val offsets: IntRange? = null,
) {
    /**
     * Where the page [rows] of [list], which the drag [measured] reached from this page and measured, starts in the merged
     * list: both pages are compared in the new page's coordinates, in the strip that both show, and each row keeps its own
     * place on both pages, so that a list whose top or bottom moved maps each row to its own item. A list that sent no
     * scroll event did not move its content, so its rows moved only as far as its top did. Rows of one height match by their
     * bounds at every whole number of rows, so each row that both pages show whole, uncut by either list's edge, must keep
     * its key ([keys]) too (plan 9B, A79: a drag measured a row short mapped each row to the item before it).
     */
    fun next(list: ScreenElement, rows: List<IntRect>, keys: List<String?>, measured: MeasuredScroll?): Follow {
        measured ?: return Follow.Conflict(UNMEASURED)
        val move = when (val evidence = measured.evidence) {
            ScrollEvidence.Absent -> null
            is ScrollEvidence.Invalid -> return Follow.Conflict(evidence.why)
            is ScrollEvidence.Valid -> evidence.motion
        }
        val old = this.list.bounds
        val now = list.bounds
        if (list.windowId != this.list.windowId || list.key != this.list.key || now.left != old.left || now.right != old.right) {
            return Follow.Conflict(LIST_CHANGED)
        }
        if (!startedHere(measured.before)) return Follow.Conflict(MOVED_BEFORE)
        val previous = motion
        if (previous != null && move != null && previous.to >= 0 && move.from >= 0 && previous.to != move.from) return Follow.Conflict(MOVED_BEFORE)
        val distance = (move?.delta ?: 0) + old.top - now.top
        if (move != null && distance > move.travel) return Follow.Conflict(FARTHER)
        if (distance < 0) return Follow.Conflict(BACKWARDS)
        fun shifted(box: IntRect) = box.copy(top = box.top - distance, bottom = box.bottom - distance)
        val strip = shifted(old).intersect(now) ?: return Follow.Conflict(NO_OVERLAP)
        val shared = this.rows.withIndex().mapNotNull { (at, box) -> shifted(box).intersect(strip)?.let { IndexedValue(at, it) } }
        val visible = rows.withIndex().mapNotNull { (at, box) -> box.intersect(strip)?.let { IndexedValue(at, it) } }
        if (shared.isEmpty() || visible.isEmpty()) return Follow.Conflict(NO_SHARED_ROWS)
        if (shared.map { it.value } != visible.map { it.value } || shared.zipWithNext().any { (a, b) -> a.value.bottom > b.value.top }) {
            return Follow.Conflict(BOUNDS)
        }
        val renamed = shared.zip(visible).any { (before, after) ->
            whole(this.rows[before.index], old) && whole(rows[after.index], now) && this.keys[before.index] != keys[after.index]
        }
        if (renamed) return Follow.Conflict(KEYS)
        val at = start + shared.first().index - visible.first().index
        move ?: return Follow.At(at, offsets)
        if (previous != null && previous.count >= 0 && move.count >= 0 && previous.count != move.count) return Follow.Conflict(COUNT_CHANGED)
        // A list reports only the items inside its padding as visible, so its range lies within the rows that Kestrel maps on
        // the page, at one offset between its positions and the merged list's on every page; no row lies before its first item.
        val reported = if (move.first >= 0 && move.last >= 0) maxOf(0, move.last - (at + rows.size - 1))..(move.first - at) else null
        val allowed = if (offsets != null && reported != null) maxOf(offsets.first, reported.first)..minOf(offsets.last, reported.last) else offsets ?: reported
        if (allowed != null && allowed.isEmpty()) return Follow.Conflict(RANGE)
        return Follow.At(at, allowed)
    }

    // Whether the drag started on this page: the list and its rows where this page saw them, with the same keys.
    private fun startedHere(screen: ScreenSnapshot): Boolean {
        val index = screen.elements.indexOfFirst { it.key == list.key }.takeIf { it >= 0 } ?: return false
        val shown = ListRows.of(screen, index, RowEffect.READ, null)
        return screen.elements[index].bounds == list.bounds && shown.map { screen.elements[it.index].bounds } == rows && shown.map { it.key } == keys
    }

    // Whether [row] shows whole in the list [bounds]: no edge of the list cuts it, as Android clips a row there.
    private fun whole(row: IntRect, bounds: IntRect): Boolean = row.top > bounds.top && row.bottom < bounds.bottom

    companion object {
        const val UNMEASURED = "the list does not give each row a position of its own"
        const val LIST_CHANGED = "the list changed"
        const val MOVED_BEFORE = "the list moved between its last page and the next drag"
        const val FARTHER = "the rows moved farther than the drag"
        const val BACKWARDS = "the rows moved backwards"
        const val NO_OVERLAP = "the pages have no overlap"
        const val NO_SHARED_ROWS = "the rows have no overlap"
        const val BOUNDS = "the row bounds disagree with the measured scroll"
        const val KEYS = "a row that both pages show whole shows other texts after the measured scroll"
        const val COUNT_CHANGED = "the list's item count changed"
        const val RANGE = "the visible items that the list reports disagree with the measured scroll"
    }
}

/** Where a page starts in the merged list ([At]), or why it cannot join it ([Conflict]). */
internal sealed interface Follow {
    class At(val start: Int, val offsets: IntRange?) : Follow

    class Conflict(val why: String) : Follow
}
