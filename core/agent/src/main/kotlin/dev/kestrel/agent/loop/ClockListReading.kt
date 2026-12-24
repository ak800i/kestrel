package dev.kestrel.agent.loop

import dev.kestrel.agent.loop.clock.ClockCard
import dev.kestrel.agent.loop.clock.ClockUnread
import dev.kestrel.agent.port.Direction
import kotlin.math.abs

/**
 * One window of a clock's alarm list: its [cards] from the top to the bottom, and the list's own [top] and [bottom]
 * on the screen, which cut the cards at the window's edges; whether the screen hid a card above the first shown card
 * ([hiddenAbove]) or below the last one ([hiddenBelow]), which a window at that end of the list must not.
 */
internal class ClockWindow(
    val cards: List<ShownCard>,
    val top: Int,
    val bottom: Int,
    val hidden: List<String> = emptyList(),
    val hiddenAbove: Boolean = false,
    val hiddenBelow: Boolean = false,
) {
    /**
     * Whether this window shows the list exactly as [other] does: the same edges and the same cards at the same places. A
     * scroll after which the list's window is the same left the list where it was, also when something else on the screen
     * changed, such as One UI's app bar, whose count of the time to the next alarm changes each minute.
     */
    fun sameAs(other: ClockWindow): Boolean =
        top == other.top && bottom == other.bottom && hidden == other.hidden && hiddenAbove == other.hiddenAbove &&
            hiddenBelow == other.hiddenBelow && cards.size == other.cards.size &&
            cards.zip(other.cards).all { (one, two) -> one.card == two.card && one.top == two.top && one.bottom == two.bottom && one.summary == two.summary }
}

/**
 * A card of the alarm list as one window shows it: its alarm, or null when the window cuts off the card's time or its
 * switch, and the part of the card that the window shows, from [top] to [bottom] on the screen.
 */
internal class ShownCard(val card: ClockCard?, val top: Int, val bottom: Int, val summary: String? = null)

internal sealed interface ListRead {
    class Complete(val cards: List<ClockCard>) : ListRead
    class Incomplete(val reason: ClockUnread) : ListRead
}

/**
 * The alarm list read window by window as it scrolls (plan 9A's release candidate): each card once by its place in the
 * list, so that two windows that overlap give each card that both show once, and two alarms that look alike, which only
 * their places tell apart, are two. A scroll moves every card of the list by the same distance, which [add] reads from the
 * cards that both windows show whole on one side: their uncut tops or bottoms. A window whose distance more than one
 * reading allows, or none, is not added: Kestrel cannot tell which of its cards it has read already.
 */
internal class ClockListReading(
    /**
     * Whether the list moves by slides of half its height ([dev.kestrel.agent.port.ScreenAction.Slide]): a slide moves the
     * cards at most as far as the finger, so a window is placed only within half the height of the window that the slide
     * moved, the one added before it, and a twentieth more,
     * which no reading of a card left out above or below can stretch to a farther place.
     */
    private val slides: Boolean = false,
) {
    // A card at its place in the list: the edges that a window showed uncut, in the first window's coordinates.
    private class Placed(var card: ClockCard?, var top: Int, var bottom: Int, var topWhole: Boolean, var bottomWhole: Boolean)

    private val placed = mutableListOf<Placed>()
    private var read = false
    private var offset = 0
    private var coveredTop = 0
    private var coveredBottom = 0

    // Whether the window at the list's top so far hid a card above it, and the one at its bottom a card below it.
    private var topHidden = false
    private var bottomHidden = false

    /**
     * Why the last window had no place, after which the reading takes no more windows: no card of it that a read window
     * showed ([ClockUnread.UNANCHORED]), only farther than the list moved ([ClockUnread.TOO_FAR]), at several places
     * ([ClockUnread.AMBIGUOUS]) or at none where its cards fit ([ClockUnread.UNPLACED]); null while each window had one.
     */
    var problem: ClockUnread? = null
        private set
    private val required = mutableMapOf<String, Int>()
    private val visible = mutableMapOf<String, Int>()

    // Each window that [add] took or refused, as [describe] gives it, and the number of each card that a window showed.
    private val trail = mutableListOf<String>()
    private val numbers = mutableMapOf<ClockCard, Int>()

    /**
     * The windows of the reading, joined by `|`, and its problem after `!` when it has one: for each, the scroll that showed
     * it (`start`, `up`, `down`), its edges, its flags (`^` a card left out above, `v` below, `h<n>` rows hidden) and its
     * cards as `<top>-<bottom>:<number>`, `?` for a card whose time or switch it cut off. A card's number is the order in
     * which the reading first saw it, never its time or label (plan 9C, Task 16).
     */
    fun trace(problem: ClockUnread? = this.problem): String = trail.joinToString("|") + problem?.let { "!${it.wire}" }.orEmpty()

    private fun describe(window: ClockWindow, scrolled: Direction?): String {
        val flags = (if (window.hiddenAbove) "^" else "") + (if (window.hiddenBelow) "v" else "") + (if (window.hidden.isNotEmpty()) "h${window.hidden.size}" else "")
        val cards = window.cards.joinToString(",") { shown -> "${shown.top}-${shown.bottom}:" + (shown.card?.let { numbers.getOrPut(it) { numbers.size + 1 } }?.toString() ?: "?") }
        return "${scrolled?.name?.lowercase() ?: "start"};${window.top},${window.bottom};$flags;$cards"
    }

    fun finish(top: Boolean, bottom: Boolean): ListRead {
        problem?.let { return ListRead.Incomplete(it) }
        if (required.any { (key, count) -> visible.getOrDefault(key, 0) < count }) return ListRead.Incomplete(ClockUnread.UNSEEN)
        if (!read || !top || !bottom) return ListRead.Incomplete(ClockUnread.ENDS)
        if (topHidden || bottomHidden) return ListRead.Incomplete(ClockUnread.HIDDEN_END)
        return ListRead.Complete(placed.sortedBy { it.top }.map { it.card ?: return ListRead.Incomplete(ClockUnread.UNREAD_CARD) })
    }

    /**
     * Adds [window], which a scroll in the direction [scrolled] showed after the window added last, or, without one, the
     * list's first window; false when its place in the list cannot be told.
     */
    fun add(window: ClockWindow, scrolled: Direction?): Boolean {
        if (problem != null) return false
        trail += describe(window, scrolled)
        val summaries = window.cards.mapNotNull { it.summary }
        if (window.hidden.isNotEmpty()) {
            for ((key, count) in (summaries + window.hidden).groupingBy { it }.eachCount()) {
                required[key] = maxOf(count, required.getOrDefault(key, 0))
            }
        }
        for ((key, count) in summaries.groupingBy { it }.eachCount()) visible[key] = maxOf(count, visible.getOrDefault(key, 0))
        if (scrolled == null) {
            if (read) return fail(ClockUnread.UNPLACED)
            place(window, 0)
            slid = window.bottom - window.top
            return true
        }
        val step = window.bottom - window.top
        val distances = window.cards.flatMap { shown -> placed.flatMap { anchors(it, shown, window) } }.toMutableList()
        val crossesEdge = if (scrolled == Direction.DOWN) {
            placed.any { !it.bottomWhole && it.card == null }
        } else {
            placed.any { !it.topWhole && it.card == null }
        }
        // A scroll moves the list by its window's height when no card shows where; a slide's distance only its cards tell.
        if (!slides && required.isEmpty() && !crossesEdge) distances += if (scrolled == Direction.DOWN) step else -step
        if (distances.isEmpty()) return fail(ClockUnread.UNANCHORED)
        val directed = distances.map { offset + it }.distinct().filter { if (scrolled == Direction.DOWN) it > offset else it < offset }
        // A slide moves the window that it slid, the one added last, whose height can differ from this one's: One UI expands
        // its app bar at the list's top (A71 dry run 14).
        val near = directed.filter { abs(it - offset) <= limit(slid ?: step) }
        if (directed.isNotEmpty() && near.isEmpty()) return fail(ClockUnread.TOO_FAR)
        val fitting = near.filter { fits(window, it) }
        if (fitting.size > 1) return fail(ClockUnread.AMBIGUOUS)
        place(window, fitting.singleOrNull() ?: return fail(ClockUnread.UNPLACED))
        slid = step
        return true
    }

    private fun fail(why: ClockUnread): Boolean {
        problem = why
        return false
    }

    // The scroll's distances that one card of both windows gives: its uncut tops' or bottoms' difference.
    private fun anchors(place: Placed, shown: ShownCard, window: ClockWindow): List<Int> {
        if (!agree(place.card, shown.card, place.topWhole && topWhole(shown, window))) return emptyList()
        return listOfNotNull(
            (place.top - offset - shown.top).takeIf { place.topWhole && topWhole(shown, window) },
            (place.bottom - offset - shown.bottom).takeIf { place.bottomWhole && bottomWhole(shown, window) },
        )
    }

    // Whether [window] at [candidate] shows the read cards where they are: each of its cards at the place of one read card
    // that it agrees with, or in a part of the list that no window showed yet, and each read card in its part as one of them.
    private fun fits(window: ClockWindow, candidate: Int): Boolean {
        val matched = mutableSetOf<Placed>()
        for (shown in window.cards) {
            val top = shown.top + candidate
            val bottom = shown.bottom + candidate
            val same = placed.filter { it.top <= bottom && top <= it.bottom }
            when (same.size) {
                0 -> if (top < coveredBottom && bottom > coveredTop) return false
                1 -> {
                    val place = same.single()
                    val tops = place.topWhole && topWhole(shown, window)
                    if (!agree(place.card, shown.card, tops)) return false
                    if (tops && place.top != top) return false
                    if (place.bottomWhole && bottomWhole(shown, window) && place.bottom != bottom) return false
                    matched += place
                }
                else -> return false
            }
        }
        val top = window.top + candidate
        val bottom = window.bottom + candidate
        // A read card that the window shows only as a sliver beyond its first or last shown card is the one that the
        // screen left out there ([ClockWindow.hiddenAbove], [ClockWindow.hiddenBelow]).
        val first = window.cards.minOfOrNull { it.top }?.plus(candidate)
        val last = window.cards.maxOfOrNull { it.bottom }?.plus(candidate)
        return placed.filter { it.top < bottom && it.bottom > top }.all { place ->
            place in matched || (window.hiddenAbove && first != null && place.bottom <= first) || (window.hiddenBelow && last != null && place.top >= last)
        }
    }

    private fun place(window: ClockWindow, at: Int) {
        for (shown in window.cards) {
            val top = shown.top + at
            val bottom = shown.bottom + at
            val topWhole = topWhole(shown, window)
            val bottomWhole = bottomWhole(shown, window)
            val same = placed.singleOrNull { it.top <= bottom && top <= it.bottom }
            if (same == null) {
                placed += Placed(shown.card, top, bottom, topWhole, bottomWhole)
                continue
            }
            // A card shown with its top uncut shows its label and its next ring too, which a card cut at its top hides.
            if (same.card == null || (topWhole && !same.topWhole)) same.card = shown.card ?: same.card
            if (topWhole && !same.topWhole) same.top = top.also { same.topWhole = true }
            if (bottomWhole && !same.bottomWhole) same.bottom = bottom.also { same.bottomWhole = true }
            same.top = minOf(same.top, top)
            same.bottom = maxOf(same.bottom, bottom)
        }
        offset = at
        val top = window.top + at
        val bottom = window.bottom + at
        topHidden = when {
            !read || top < coveredTop -> window.hiddenAbove
            top == coveredTop -> topHidden || window.hiddenAbove
            else -> topHidden
        }
        bottomHidden = when {
            !read || bottom > coveredBottom -> window.hiddenBelow
            bottom == coveredBottom -> bottomHidden || window.hiddenBelow
            else -> bottomHidden
        }
        coveredTop = if (read) minOf(coveredTop, top) else top
        coveredBottom = if (read) maxOf(coveredBottom, bottom) else bottom
        read = true
    }

    // The height of the window added last, which the next slide moves.
    private var slid: Int? = null

    private fun limit(step: Int): Int = if (slides) step / 2 + step / SLIDE_SLACK else step

    private companion object {
        // A slide's cards move at most half the window's height; a twentieth of it more allows for the list's own rounding.
        const val SLIDE_SLACK = 20

        // A card's edge is uncut when it lies inside the list, not on the list's edge, which cuts the cards that it crosses.
        fun topWhole(shown: ShownCard, window: ClockWindow): Boolean = shown.top > window.top

        fun bottomWhole(shown: ShownCard, window: ClockWindow): Boolean = shown.bottom < window.bottom

        // Whether two readings of one place may be one card: any card agrees with one whose time or switch was cut off; else
        // the time and the switch, and with both tops uncut, which show the card's label, days and next ring, the whole card.
        fun agree(one: ClockCard?, other: ClockCard?, tops: Boolean): Boolean {
            if (one == null || other == null) return true
            if (tops) return one == other
            return one.time == other.time && one.on == other.on
        }
    }
}
