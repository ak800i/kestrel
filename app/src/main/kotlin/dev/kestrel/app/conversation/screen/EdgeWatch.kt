package dev.kestrel.app.conversation.screen

/** An edge of the transcript's window, where the pager loads the next page (spec 22.2.4). */
internal enum class WindowEdge { START, END }

/** What the list shows: its first and last visible items' indexes, of [count] items. */
internal data class ListView(val first: Int, val last: Int, val count: Int)

/**
 * When the owner's scroll asks for a page (spec 22.2.4; plan 8B): once per approach to an edge of the window, within
 * [NEAR] items of it, and again only after the list has left that edge's reach, as a page that came before the window
 * does when the item that the owner was reading stays in sight. So reaching the top loads one page, never every page
 * before it in a cascade. The edge before is armed only once the list has been away from it, because a list opens at its
 * top before it follows its newest item; a list that shows all its items at once asks at once. Not thread-safe: the
 * list's one coroutine calls [seen].
 */
internal class EdgeWatch {
    private var startArmed = false
    private var endArmed = true

    /** The edge whose page to load for [view], or null; [before] and [after] say whether the window has an edge there. */
    fun seen(view: ListView, before: Boolean, after: Boolean): WindowEdge? {
        val nearStart = view.first <= NEAR
        val nearEnd = view.last >= view.count - 1 - NEAR
        val whole = view.count > 0 && view.first == 0 && view.last == view.count - 1
        if (!nearStart || whole) startArmed = true
        if (!nearEnd) endArmed = true
        return when {
            before && nearStart && startArmed -> WindowEdge.START.also { startArmed = false }
            after && nearEnd && endArmed -> WindowEdge.END.also { endArmed = false }
            else -> null
        }
    }

    override fun toString(): String = "EdgeWatch(startArmed=$startArmed, endArmed=$endArmed)"

    companion object {
        /** How near an edge, in items, the list asks for its page. */
        const val NEAR = 3
    }
}
