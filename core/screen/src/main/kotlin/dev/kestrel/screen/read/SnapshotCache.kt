package dev.kestrel.screen.read

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * Checks whether the windows of a snapshot are still where it saw them, and whether Android listed them between two
 * screens, so that [SnapshotCache] never hands out a snapshot of a window that was still sliding into place, or of no
 * screen at all (design spec, section 9.2).
 */
interface PlaceCheck<T> {
    /**
     * Whether the [windows] that may be moving are still where [value] saw them: each one's bounds in Android's window
     * list, which Android may serve from its cache, and a few of each one's nodes, read again past the accessibility
     * cache. A window that [value] does not have counts as in place.
     */
    suspend fun inPlace(value: T, windows: Set<Int>): Boolean

    /**
     * Whether [value] shows [window] where Android may still hold it at a midway point of a transition: [value] has the
     * window, and the window is not where Android rests an app's window ([RestingPlace]).
     */
    fun mayBeMidway(value: T, window: Int): Boolean

    /**
     * Whether [value] was read while Android ran a transition from one screen to another, such as an activity that opens
     * over another: its window list then has no active window, and lists no app window until the new screen's window
     * comes with its event. On kestrel-api37b on 2026-12-09, that lasted until about 1.1 s after a tap that opened an
     * activity, and the old window left the list without a window event.
     */
    fun betweenScreens(value: T): Boolean

    /**
     * Whether Android's window list shows a screen now, by the same rule as [betweenScreens], read from the windows' active
     * states alone, without their trees, so that waiting for the new screen costs no build.
     */
    suspend fun screenListed(): Boolean

    /** Drops what earlier reads cached, so that the next snapshot reads the windows anew. */
    fun forget()
}

/**
 * Keeps the last snapshot until the screen changes. After a change, it builds a new snapshot once the screen
 * has been quiet for [ScreenChangeTracker.SNAPSHOT_QUIET_MILLIS], or once the caller's [QuietBudget] has run out on a
 * screen that never goes quiet, such as a stopwatch (design spec, section 9.2). While windows of other apps may still
 * slide into place after their events ([ScreenChangeTracker.movingWindows]), which may end without a further event,
 * [places] checks each new snapshot [ScreenChangeTracker.SETTLE_CHECK_MILLIS] later, and the snapshot is built again
 * until the check finds those windows in place. Android reports a transition in steps and holds a window, bounds and
 * nodes alike, at each step until the next. So a window that the snapshot shows where it may be at a midway point
 * ([PlaceCheck.mayBeMidway]) counts as in place only once it has had no event that may have moved it for
 * [ScreenChangeTracker.TRANSITION_STEP_MILLIS], and it is read again every [ScreenChangeTracker.SETTLE_CHECK_MILLIS]
 * until then; a window where Android rests an app's window counts as in place as soon as one read finds it there. A
 * snapshot that Android's window list gave between two screens ([PlaceCheck.betweenScreens]) is no screen at all: only
 * the window list is read again every [ScreenChangeTracker.SETTLE_CHECK_MILLIS] ([PlaceCheck.screenListed]), with or
 * without a recent window event, because such a transition need not send one, and the snapshot is built again once the
 * list shows a screen, or at the limit. The
 * checks of one call end [ScreenChangeTracker.SETTLE_MAX_MILLIS] after its first snapshot, however many events come
 * meanwhile, and the newest snapshot then counts; a build or a check that is under way at that time ends first, so one
 * call can take that long plus one build.
 */
class SnapshotCache<T : Any>(
    private val tracker: ScreenChangeTracker,
    private val places: PlaceCheck<T>? = null,
    private val loading: (T) -> Boolean = { false },
    private val build: suspend () -> T,
) {
    /** A snapshot with the tracker's version and the number of [invalidate] calls when its build started. */
    private class Entry<T>(val value: T, val version: Long, val invalidations: Long)

    private val mutex = Mutex()

    @Volatile
    private var entry: Entry<T>? = null

    // Counts the calls of invalidate(), so that a snapshot whose build was already running is not kept.
    private val invalidations = AtomicLong()

    /** The tracker's time now, for [awaitAfterAction]'s `dispatchedAt`. */
    fun now(): Long = tracker.now()

    /**
     * The shared post-action wait for an action that went to Android at [dispatchedAt] ([ScreenChangeTracker.now], taken
     * right before the dispatch) and has completed now: silence in the event stream is not readiness while the app shows
     * a loading frame, and a screen that has not reacted to the action yet is not quiet, for up to
     * [ScreenChangeTracker.SETTLE_MAX_MILLIS] after the dispatch: an activity that the action starts in another app's
     * process, which starts cold, sends its first event that late. The quiet time counts from now at the earliest.
     */
    suspend fun awaitAfterAction(dispatchedAt: Long): Boolean = awaitAfter(dispatchedAt, atLeastMillis = 0)

    /**
     * [awaitAfterAction]'s wait after an edit of a field's text by [by]. The agent reads the screen right after its own
     * typing, so its wait also lasts at least [ScreenChangeTracker.TYPED_SETTLE_MILLIS] from now: an app reacts to typed text
     * once the typing has paused. The owner's dictation and text commands keep the usual wait, because he sees the screen
     * himself and each piece of his dictation is an edit of its own.
     */
    suspend fun awaitAfterEdit(dispatchedAt: Long, by: Editor): Boolean =
        awaitAfter(dispatchedAt, if (by == Editor.AGENT) ScreenChangeTracker.TYPED_SETTLE_MILLIS else 0)

    private suspend fun awaitAfter(dispatchedAt: Long, atLeastMillis: Long): Boolean = tracker.awaitQuiet(
        ScreenChangeTracker.ACTION_QUIET_MILLIS,
        since = tracker.now(),
        reaction = ScreenChangeTracker.Reaction(dispatchedAt, ScreenChangeTracker.SETTLE_MAX_MILLIS),
        atLeastMillis = atLeastMillis,
    ) {
        !loading(afterQuiet())
    }

    suspend fun current(): T {
        fresh()?.let { return it }
        // Callers wait for the quiet screen side by side, outside the lock, instead of one after another.
        tracker.awaitQuiet(ScreenChangeTracker.SNAPSHOT_QUIET_MILLIS)
        return afterQuiet()
    }

    private suspend fun afterQuiet(): T =
        mutex.withLock {
            // Another caller may have built a snapshot of the current screen meanwhile.
            fresh() ?: run {
                // An app can replace its loading tree without an event. Read past Android's cached nodes too.
                if (entry?.value?.let(loading) == true) places?.forget()
                var version = tracker.version.value
                var invalidated = invalidations.get()
                var events = tracker.windowEventCount()
                var value = build()
                var builtAt = tracker.now()

                // A new snapshot of the screen now, with what its build started at.
                suspend fun rebuild() {
                    places?.forget()
                    version = tracker.version.value
                    invalidated = invalidations.get()
                    events = tracker.windowEventCount()
                    value = build()
                    builtAt = tracker.now()
                }
                // Set once, so that no later window event makes this call wait longer.
                val until = tracker.now() + ScreenChangeTracker.SETTLE_MAX_MILLIS
                var wait = ScreenChangeTracker.SETTLE_CHECK_MILLIS
                while (places != null && tracker.now() + wait <= until) {
                    // A snapshot between two screens is read again until the new screen is listed, also when no window
                    // event came: Android's transition after a tap sent none.
                    val between = places.betweenScreens(value)
                    if (!between && tracker.movingWindows().isEmpty()) break
                    delay(wait)
                    wait = ScreenChangeTracker.SETTLE_CHECK_MILLIS
                    if (between) {
                        // Only the window list until it shows a screen; then, or at the limit, the snapshot once more.
                        if (tracker.now() < until && !places.screenListed()) continue
                    } else {
                        val moving = tracker.movingWindows()
                        if (moving.isEmpty()) break
                        if (places.inPlace(value, moving)) {
                            val held = holdLeft(places, value, moving)
                            if (held == 0L) {
                                tracker.settled(events)
                                break
                            }
                            // Still where the snapshot saw it, which may be a midway point: read again until the hold ends.
                            wait = minOf(ScreenChangeTracker.SETTLE_CHECK_MILLIS, held)
                            continue
                        }
                        // At the deadline, the newest snapshot counts.
                        if (tracker.now() >= until) break
                    }
                    rebuild()
                }
                // A call that ends while the list still shows no screen, between two reads of it, builds the tree once more
                // instead of handing out a snapshot that the reads of the list have left behind.
                if (places != null && places.betweenScreens(value) && tracker.now() > builtAt) rebuild()
                entry = Entry(value, version, invalidated)
                value
            }
        }

    /**
     * The newest snapshot that was built, or null before the first build. It never waits and never builds, so it may be
     * older than the screen: the recogniser's boost words read it before each utterance (design spec, section 8.3), and
     * `ScreenSession.keepFresh` keeps it current while Kestrel listens.
     */
    fun latest(): T? = entry?.value

    /**
     * A snapshot built now, past this cache and past what earlier reads cached ([PlaceCheck.forget]), without a wait for
     * quiet and without keeping it: for a check that must see the screen as it is, also when no event has told the tracker
     * of a change yet, such as the tree after a capture (design spec, section 11.6).
     */
    suspend fun reread(): T = mutex.withLock {
        places?.forget()
        build()
    }

    /**
     * Makes the next [current] call build a new snapshot, for example before an action is retried. This also holds
     * when another caller is building a snapshot at the same moment.
     */
    fun invalidate() {
        invalidations.incrementAndGet()
    }

    // How much longer the windows of [moving] that [value] shows at a possible midway point must keep their position, from
    // their newest event that may have moved them, before it counts as final; 0 when none of them may be at such a point,
    // or when only events of their panes named them.
    private fun holdLeft(places: PlaceCheck<T>, value: T, moving: Set<Int>): Long =
        moving.filter { places.mayBeMidway(value, it) }
            .maxOfOrNull { window -> ScreenChangeTracker.TRANSITION_STEP_MILLIS - (tracker.sinceMoved(window) ?: ScreenChangeTracker.TRANSITION_STEP_MILLIS) }
            ?.coerceAtLeast(0L) ?: 0L

    /** The cached snapshot, if the screen has not changed and nobody has called [invalidate] since its build started. */
    private fun fresh(): T? =
        entry?.takeIf { it.version == tracker.version.value && it.invalidations == invalidations.get() && !loading(it.value) }?.value
}

/** Who made an edit of a field's text, which decides the wait after it ([SnapshotCache.awaitAfterEdit]). */
enum class Editor { AGENT, OWNER }
