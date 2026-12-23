package dev.kestrel.screen.act

import dev.kestrel.screen.model.ScrollEvidence
import dev.kestrel.screen.model.ScrollMotion

/**
 * One list's scroll events from the start of a measured drag (spec 11.4) until the next drag of the list replaces it. Up to
 * [bind] they are the drag's evidence; an event during or after [bind] means that the list moved past the page that the
 * evidence describes. [travel] is the drag's length.
 */
internal class ScrollTrace(val id: Long, private val travel: Int) {
    private var events = 0
    private var bound: Int? = null
    private var delta = 0L
    private var from = -1
    private var latest: Event? = null
    private var invalid: String? = null

    // What the newest event reported: the list's item count, its visible items and its absolute offset (-1 when unknown).
    private class Event(val count: Int, val first: Int, val last: Int, val offset: Int, val maxOffset: Int)

    @Synchronized
    fun record(delta: Int, offset: Int, maxOffset: Int, count: Int, first: Int, last: Int) {
        events++
        if (bound != null) return
        val old = latest
        val event = Event(count, first, last, offset.takeIf { maxOffset > 0 } ?: -1, maxOffset)
        this.delta += delta
        if (old == null) from = if (event.offset >= 0) event.offset - delta else -1
        latest = event
        invalid = invalid ?: when {
            delta < 0 -> BACKWARDS
            this.delta > Int.MAX_VALUE -> TOO_FAR
            !(first == -1 && last == -1) && (first < 0 || first > last || last >= count) -> BAD_RANGE
            old != null && (count != old.count || first < old.first || last < old.last) -> BAD_RANGE
            event.offset >= 0 && (event.offset > maxOffset || (old == null && from < 0)) -> BAD_OFFSET
            old != null && (event.offset >= 0) != (old.offset >= 0) -> BAD_OFFSET
            old != null && event.offset >= 0 && (maxOffset != old.maxOffset || event.offset - old.offset != delta) -> BAD_OFFSET
            else -> null
        }
    }

    /**
     * The drag's evidence, bound to the page that [read] gives once the screen has settled after the drag ([quiet]): a
     * scroll event while [read] runs, or a screen that never settled, leaves the evidence invalid.
     */
    suspend fun <T> bind(quiet: Boolean, read: suspend () -> T): Pair<ScrollEvidence, T> {
        val seen = synchronized(this) { events }
        val page = read()
        val evidence = synchronized(this) {
            bound = events
            val event = latest
            when {
                !quiet -> ScrollEvidence.Invalid(NOT_SETTLED)
                events != seen -> ScrollEvidence.Invalid(LATE)
                invalid != null -> ScrollEvidence.Invalid(invalid!!)
                event == null -> ScrollEvidence.Absent
                else -> ScrollEvidence.Valid(ScrollMotion(delta.toInt(), travel, event.count, event.first, event.last, from, event.offset))
            }
        }
        return evidence to page
    }

    /** Whether the list sent a scroll event after its page was bound. */
    @Synchronized
    fun movedSinceBound(): Boolean = bound.let { it != null && events != it }

    companion object {
        const val BACKWARDS = "the list scrolled backwards during the drag"
        const val TOO_FAR = "the list reported an impossible distance"
        const val BAD_RANGE = "the list reported inconsistent item ranges"
        const val BAD_OFFSET = "the list's offsets disagree with its scroll distances"
        const val NOT_SETTLED = "the screen did not settle after the drag"
        const val LATE = "the list scrolled while its page was read"
        const val MOVED_BETWEEN = "the list scrolled after its last page was read"
        const val UNWATCHED = "the list was not watched since its last page was read"
    }
}
