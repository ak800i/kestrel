package dev.kestrel.agent.loop

import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScrollMotion

/** Compare both pages in the second page's coordinates, restricted to the strip visible on both. */
internal class ListPage(val list: ScreenElement, val rows: List<IntRect>, val motion: ScrollMotion?) {
    fun after(before: ListPage): Overlap {
        val move = motion ?: return Overlap.Missing
        val old = before.list.bounds
        val now = list.bounds
        if (list.windowId != before.list.windowId || list.key != before.list.key || now.left != old.left || now.right != old.right) {
            return Overlap.Conflict("the list changed")
        }
        val distance = move.delta + old.top - now.top
        if (distance > move.travel) return Overlap.Conflict("the rows moved farther than the drag")
        if (move.delta <= 0 || distance <= 0) return Overlap.Conflict("the list did not report a forward scroll")
        fun shifted(box: IntRect) = box.copy(top = box.top - distance, bottom = box.bottom - distance)
        val strip = shifted(old).intersect(now) ?: return Overlap.Conflict("the pages have no overlap")
        val shared = before.rows.mapNotNull { shifted(it).intersect(strip) }
        val visible = rows.mapNotNull { it.intersect(strip) }
        if (shared.isEmpty() || visible.isEmpty()) return Overlap.Conflict("the rows have no overlap")
        if (shared != visible || shared.zipWithNext().any { (a, b) -> a.bottom > b.top }) {
            return Overlap.Conflict("the row bounds disagree with the measured scroll")
        }
        val previous = before.motion
        if (previous != null && previous.count >= 0 && move.count >= 0 && previous.count != move.count) {
            return Overlap.Conflict("the list's item count changed")
        }
        if (previous != null && previous.first >= 0 && move.first >= 0 && move.first - previous.first != before.rows.size - shared.size) {
            return Overlap.Conflict("the first visible item disagrees with the measured scroll")
        }
        return Overlap.Shared(shared.size)
    }
}

internal sealed interface Overlap {
    data object Missing : Overlap
    class Conflict(val why: String) : Overlap
    class Shared(val size: Int) : Overlap
}
