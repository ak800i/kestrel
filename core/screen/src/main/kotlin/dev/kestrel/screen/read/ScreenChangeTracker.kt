package dev.kestrel.screen.read

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Remembers when the screen last changed, so that Kestrel can wait until it is quiet (design spec, sections 9.2
 * and 9.3), within a [QuietBudget]. [clock] counts milliseconds and never jumps, like `SystemClock.uptimeMillis`.
 *
 * The tracker learns of a change only when the thread that hands Kestrel its accessibility events has handled the
 * change's event, and Android may hold an event that has already reached Kestrel on that thread: before it hands over a
 * tap's own event, it reads the tapped node again for its cache from the app, which is still busy with the tap (on
 * kestrel-api37, 150 to 230 ms). [drainEvents] returns once that thread has handled every event that reached Kestrel
 * before the call, so that no wait calls the screen quiet while such an event is still on its way.
 */
class ScreenChangeTracker(private val drainEvents: suspend () -> Unit = {}, private val clock: () -> Long) {
    private val versions = MutableStateFlow(0L)

    @Volatile
    private var lastChangeAt = clock()

    // The newest change that was a reaction of the screen, not only a view's acknowledgement of Kestrel's press.
    @Volatile
    private var lastReactionAt = lastChangeAt

    // An event of another app's window: when it came, how many window events came up to it, and when the newest event
    // that may have moved the window itself came, not only a pane of it (null when none did since the window settled).
    private class WindowEvent(val at: Long, val count: Long, val movedAt: Long?)

    // The newest event of each window that may still be moving into place, by window ID.
    private val windowEvents = ConcurrentHashMap<Int, WindowEvent>()
    private val windowEventCount = AtomicLong()

    /** Counts the changes so far. A snapshot built at one version is stale at any later version. */
    val version: StateFlow<Long> = versions.asStateFlow()

    /**
     * How long ago the newest event that may have moved [window] itself came, or null when the tracker remembers none:
     * the events that named only a pane of it do not count (design spec, section 9.2).
     */
    fun sinceMoved(window: Int): Long? = windowEvents[window]?.movedAt?.let { clock() - it }

    /** The time on this tracker's clock, for [awaitQuiet]'s `since`. */
    fun now(): Long = clock()

    /**
     * Notes a change of the screen. A [window] ID says that the change is an event of that window of another app,
     * which may still be sliding into place for a while, see [movingWindows]; [pane] says that the event named only a
     * pane of the window, whose content may slide while the window stays where it is. A change that is no [reaction],
     * such as the tapped view's own click event ([ScreenEvents.reacts]), makes the screen busy but does not end
     * [awaitQuiet]'s wait for an action's reaction.
     */
    fun onScreenChanged(window: Int? = null, pane: Boolean = false, reaction: Boolean = true) {
        val now = clock()
        if (window != null) {
            windowEvents.values.removeIf { now - it.at >= SETTLE_MAX_MILLIS }
            val movedAt = if (pane) windowEvents[window]?.movedAt else now
            windowEvents[window] = WindowEvent(now, windowEventCount.incrementAndGet(), movedAt)
        }
        lastChangeAt = now
        if (reaction) lastReactionAt = now
        versions.update { it + 1 }
    }

    /**
     * The IDs of the windows that may still be moving into place: those that an event named less than
     * [SETTLE_MAX_MILLIS] ago, unless a snapshot built after that event has passed the place check since, see [settled]
     * (design spec, section 9.2). Empty when no window may move.
     */
    fun movingWindows(): Set<Int> {
        val now = clock()
        return windowEvents.filterValues { now - it.at < SETTLE_MAX_MILLIS }.keys
    }

    /** How many window events have come so far, for [settled]. */
    fun windowEventCount(): Long = windowEventCount.get()

    /**
     * Notes that a snapshot built after the first [count] window events has passed the place check, so that the windows
     * of those events count as in place, until another event names them.
     */
    fun settled(count: Long) {
        windowEvents.values.removeIf { it.count <= count }
    }

    /**
     * Waits until the screen has had no change for [quietMillis], counted from [since] at the earliest, and
     * returns true. A wait after an action, which passes [since], the moment that the action completed, never ends before
     * `since + quietMillis`, whatever its budget has left, so that the app has time to react. With a [reaction], such a
     * wait also waits for the screen's first reaction ([onScreenChanged]'s `reaction`) after the action was dispatched,
     * for at most [Reaction.millis] from the dispatch: an app's process that starts cold, or an activity that another app
     * starts, can send its first event a second after the action, and a screen that has only acknowledged the press has
     * not reacted yet. A reaction that came between the dispatch and [since], during a gesture or while Kestrel read a
     * field back, counts. Once the screen has reacted, [quietMillis] counts from its newest change, and a screen that
     * never reacts is quiet at the limit. That wait has its own limit, as [awaitValue]'s has, and costs the budget
     * nothing. Beyond that floor, the wait goes on only until the context's
     * [QuietBudget] (or a budget of this wait's own, outside a command) has run out, counted from the wait's start, and
     * then returns false. Only a wait that ends without quiet takes from the budget: the time that it waited beyond its
     * floor. A wait that ends because the screen went quiet costs nothing. A quiet screen counts only once [drainEvents]
     * has found no further change and [ready] confirms that the app has drawn its content. A loading frame is checked
     * again within the same deadline, even when it sends no event. A read already in flight ends first.
     * [since] and the reaction's dispatch must come from [now], because only this tracker's clock fits their times. A wait
     * after an action with [atLeastMillis] never ends before `since + atLeastMillis` either, for a reaction that the app
     * makes after a pause without an event that Kestrel could wait for.
     */
    suspend fun awaitQuiet(
        quietMillis: Long,
        since: Long = Long.MIN_VALUE,
        reaction: Reaction? = null,
        atLeastMillis: Long = 0,
        ready: suspend () -> Boolean = { true },
    ): Boolean {
        val budget = currentCoroutineContext()[QuietBudget] ?: QuietBudget()
        val started = clock()
        var floor = if (since == Long.MIN_VALUE) started else maxOf(started, since + maxOf(quietMillis, atLeastMillis))
        if (since != Long.MIN_VALUE && reaction != null) {
            val reactBy = reaction.dispatchedAt + reaction.millis
            while (lastReactionAt < reaction.dispatchedAt && clock() < reactBy) delay(minOf(SETTLE_CHECK_MILLIS, reactBy - clock()))
            // The wait for the reaction is part of the floor; a screen that reacted late still gets its quiet time after
            // its newest change, whatever the budget has left.
            floor = maxOf(floor, if (lastReactionAt >= reaction.dispatchedAt) lastChangeAt + quietMillis else clock())
        }
        val deadline = maxOf(floor, started + budget.remainingMillis)
        val notBefore = if (since == Long.MIN_VALUE) started else since + atLeastMillis
        while (true) {
            val quietFor = clock() - maxOf(lastChangeAt, since)
            var nextCheck = maxOf(quietMillis - quietFor, notBefore - clock())
            if (quietFor >= quietMillis && clock() >= notBefore) {
                val seen = versions.value
                drainEvents()
                if (versions.value == seen && ready() && versions.value == seen) return true
                nextCheck = if (versions.value == seen) SETTLE_CHECK_MILLIS else 0L
            }
            val now = clock()
            if (now >= deadline) {
                budget.spend(now - floor)
                return false
            }
            delay(minOf(nextCheck, deadline - now))
        }
    }

    /**
     * Waits until [read] gives a value, reading it at once and then every [pollMillis], for at most [limitMillis]; the
     * value, or null when [read] gave none within the limit. [awaitQuiet] waits for the screen to stop changing; this waits
     * for one thing that Android shows, such as a window that leaves the list or a field that connects to Kestrel's input
     * method, and every such wait of Kestrel's screen actions goes through it. Its time counts against the context's
     * [QuietBudget] as a quiet wait's does: a wait that ends without the value is charged the time that it waited, and a
     * wait that gets the value costs nothing. Its own limit bounds it even when the budget has less left, because it waits
     * for a signal with a known end, not for a screen that may never settle. The last pause is cut short to end at the
     * limit, and one more read happens there, so a value that comes right at the limit still counts.
     */
    suspend fun <T : Any> awaitValue(limitMillis: Long, pollMillis: Long, read: suspend () -> T?): T? {
        val budget = currentCoroutineContext()[QuietBudget] ?: QuietBudget()
        val started = clock()
        while (true) {
            read()?.let { return it }
            val now = clock()
            if (now - started >= limitMillis) {
                budget.spend(now - started)
                return null
            }
            delay(minOf(pollMillis, started + limitMillis - now))
        }
    }

    /** Waits as [awaitValue] does until [condition] holds; whether it held within [limitMillis]. */
    suspend fun awaitCondition(limitMillis: Long, pollMillis: Long, condition: suspend () -> Boolean): Boolean =
        awaitValue(limitMillis, pollMillis) { if (condition()) Unit else null } != null

    /** [awaitQuiet]'s wait for the first reaction to an action that went to Android at [dispatchedAt], for at most [millis]. */
    class Reaction(val dispatchedAt: Long, val millis: Long)

    companion object {
        /** How long the screen must be quiet before Kestrel builds a new snapshot. */
        const val SNAPSHOT_QUIET_MILLIS = 150L

        /** How long the screen must be quiet after an action. */
        const val ACTION_QUIET_MILLIS = 200L

        /**
         * How long the wait after Kestrel typed into a field lasts at least: apps react to typed text once the typing has
         * paused, without an event to wait for (plan 9B, A88: a notes editor enabled its Save and Undo 500 ms after the
         * last change of its text, and a snapshot after 200 ms showed the edit as saved).
         */
        const val TYPED_SETTLE_MILLIS = 700L

        /**
         * How long after an event of another app's window Kestrel checks that a new snapshot's window has stopped moving:
         * on kestrel-api37, an app's window slid into place for 0.5 to 0.9 s after it opened.
         */
        const val SETTLE_MAX_MILLIS = 1_500L

        /** The time between a snapshot and the second read that checks that its windows have stopped moving. */
        const val SETTLE_CHECK_MILLIS = 100L

        /**
         * How long a window that may be at a midway point of a transition must have had no further event before its
         * position counts as final: Android reports such a transition in steps and keeps the window, its bounds and its
         * nodes, at each step until the next; on kestrel-api37 the next step came up to 0.46 s later (fix 95 of plan 8F).
         */
        const val TRANSITION_STEP_MILLIS = 600L
    }
}
