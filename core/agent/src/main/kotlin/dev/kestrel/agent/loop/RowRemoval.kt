package dev.kestrel.agent.loop

import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot

/**
 * Whether one tap of a row's delete removed that row (plan 9B, A79). A delete is never tapped again (A78), so the proof must
 * name the acted row: the list read again shows every other row that showed before, in its order, with the acted row's place
 * taken by the rows on one side of it, each moved by exactly one row, while the rows on the other side stay where they were
 * (a list that keeps its top moves the rows below up; one that keeps its end moves the rows above down and shows one new
 * row at its top). Where the list gives its rows' positions, a row below the acted one lost one position and a row above it
 * kept its own. A new row may come into view at the edge where the list had more to show, and elsewhere only when it does not
 * look like the acted row, as a row that an app adds does. A row that the list's edge cut may show more of its texts once it
 * moved into view, as a read's merge allows.
 *
 * Nothing else that could make the same rows proves the removal: rows that look as before, which an equal row that slid in
 * makes, and a scroll of the list by one row, which a row that left the screen makes, unless the list's own report of its
 * top or end rules that scroll out. A count that the list reports must have dropped by exactly one; a count alone proves
 * nothing, because another item, such as one that a sync removed, may have left instead.
 */
internal object RowRemoval {
    enum class Verdict { REMOVED, LOOKS_THE_SAME, UNPROVED }

    // A row as the proof compares it: its texts and state, where it is on the screen, and its position in the list if the list
    // gives one.
    private class Seen(val texts: List<String>, val checked: Boolean?, val bounds: IntRect, val position: Int?)

    // The list's report of its top and end before and after the tap, and its bounds before it, which cut the rows at its edges.
    private class Frame(val topBefore: Boolean, val endBefore: Boolean, val topAfter: Boolean, val endAfter: Boolean, val clip: IntRect)

    /**
     * The verdict on the rows [now] of list [list] on [after], after a tap of the delete of the row whose element is [acted]
     * among the rows [was] of list [listBefore] on [before].
     */
    fun of(before: ScreenSnapshot, listBefore: Int, was: List<LoopRow>, after: ScreenSnapshot, list: Int, now: List<LoopRow>, acted: Int): Verdict {
        val old = was.map { seen(before, it) }
        val new = now.map { seen(after, it) }
        val frame = Frame(
            topBefore = ListRows.showsTop(before, listBefore), endBefore = ListRows.showsEnd(before, listBefore),
            topAfter = ListRows.showsTop(after, list), endAfter = ListRows.showsEnd(after, list), clip = before.elements[listBefore].bounds,
        )
        if (same(old, new, frame, positions = false)) return Verdict.LOOKS_THE_SAME
        val count = before.elements[listBefore].listCount?.let { was -> after.elements[list].listCount?.let { was - it } }
        if (count != null && count != 1) return Verdict.UNPROVED
        val at = was.indexOfFirst { it.index == acted }.takeIf { it >= 0 } ?: return Verdict.UNPROVED
        val removed = keptTop(old, new, at, frame) || keptEnd(old, new, at, frame)
        return if (removed && !scrolled(old, new, frame)) Verdict.REMOVED else Verdict.UNPROVED
    }

    private fun seen(snapshot: ScreenSnapshot, row: LoopRow): Seen {
        val element = snapshot.elements[row.index]
        return Seen(row.texts, row.checked, element.bounds, element.listRow)
    }

    // The rows above the acted one stay; those below move up by one row; a new row may come in at the bottom.
    private fun keptTop(old: List<Seen>, new: List<Seen>, at: Int, frame: Frame): Boolean {
        val rest = old.filterIndexed { index, _ -> index != at }
        val extra = new.size - rest.size
        if (extra != 0 && !(extra == 1 && comes(new.last(), old[at], more = !frame.endBefore, frame))) return false
        val step = step(old, at)
        return rest.indices.all { k -> follows(rest[k], new[k], shift = if (k < at) 0 else -step, below = k >= at, frame) }
    }

    // The rows below the acted one stay; those above move down by one row, and one new row comes in at the top, as a list that
    // shows its end and had more above fills the place.
    private fun keptEnd(old: List<Seen>, new: List<Seen>, at: Int, frame: Frame): Boolean {
        val rest = old.filterIndexed { index, _ -> index != at }
        if (at == 0 || new.size != rest.size + 1 || !comes(new.first(), old[at], more = !frame.topBefore, frame)) return false
        val step = step(old, at)
        return rest.indices.all { k -> follows(rest[k], new[k + 1], shift = if (k < at) step else 0, below = k >= at, frame) }
    }

    // Whether the new row [row] may come into view at an edge: the list had [more] rows beyond that edge, or the row does not
    // look like the acted row [acted], as a row that an app adds does, so that it cannot be the acted row moved there.
    private fun comes(row: Seen, acted: Seen, more: Boolean, frame: Frame): Boolean = more || !like(acted, row, frame)

    // How far one row moves into the acted row's place: from its top to the next row's top, or for the last row its height
    // and the gap above it.
    private fun step(old: List<Seen>, at: Int): Int = when {
        at + 1 < old.size -> old[at + 1].bounds.top - old[at].bounds.top
        at > 0 -> old[at].bounds.bottom - old[at - 1].bounds.bottom
        else -> old[at].bounds.height
    }

    // [now] is the row [was] after the removal: it shows the same, moved by [shift] pixels (only the part that the list showed
    // before is compared), and when both name positions, a row [below] the removed one has the position before its own.
    private fun follows(was: Seen, now: Seen, shift: Int, below: Boolean, frame: Frame): Boolean {
        val moved = IntRect(was.bounds.left, was.bounds.top + shift, was.bounds.right, was.bounds.bottom + shift)
        val window = IntRect(frame.clip.left, frame.clip.top + shift, frame.clip.right, frame.clip.bottom + shift)
        val position = was.position == null || now.position == null || now.position == was.position - (if (below) 1 else 0)
        return like(was, now, frame) && now.bounds.intersect(window) == moved && position
    }

    // [now] shows what [was] showed: the same texts and state, or more texts when the list's edge cut [was].
    private fun like(was: Seen, now: Seen, frame: Frame): Boolean {
        if (was.checked != null && was.checked != now.checked) return false
        if (was.texts == now.texts) return true
        val cut = was.bounds.top <= frame.clip.top || was.bounds.bottom >= frame.clip.bottom
        return cut && now.texts.containsAll(was.texts)
    }

    // Whether the rows [b] show the rows [a], one by one, with their positions when [positions] asks and both name them.
    private fun same(a: List<Seen>, b: List<Seen>, frame: Frame, positions: Boolean = true): Boolean =
        a.size == b.size && a.indices.all { k ->
            like(a[k], b[k], frame) && (!positions || a[k].position == null || b[k].position == null || a[k].position == b[k].position)
        }

    // Whether a scroll of the list by one row explains [new] as well: its rows show the old ones moved by one row, with their
    // positions, while the list's own report of its top and end allows that scroll.
    private fun scrolled(old: List<Seen>, new: List<Seen>, frame: Frame): Boolean {
        val n = old.size
        val on = !frame.endBefore && !frame.topAfter && new.size >= n - 1 && same(old.drop(1), new.take(n - 1), frame)
        val back = !frame.topBefore && !frame.endAfter && new.size >= n && same(old.dropLast(1), new.drop(1).take(n - 1), frame)
        return on || back
    }
}
