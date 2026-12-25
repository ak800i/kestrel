package dev.kestrel.screen.read

import android.view.accessibility.AccessibilityEvent
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.WindowKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SnapshotCacheTest {
    @Test
    fun onlyAVisibleIndeterminateProgressBarInTheActiveAppSignalsLoading() {
        fun loading(vararg windows: FakeWindow) = SnapshotBuilder().build(windows.toList()).loading
        val bar = "android.widget.ProgressBar"
        val placeholder = FakeNode(className = bar)
        assertTrue(loading(FakeWindow(FakeNode(children = listOf(placeholder)))))
        assertFalse(
            loading(
                FakeWindow(FakeNode(children = listOf(FakeNode(className = bar, hasRange = true), FakeNode(className = bar, visible = false)))),
                FakeWindow(placeholder, id = 2, kind = WindowKind.SYSTEM),
                FakeWindow(placeholder, id = 3, active = false),
            ),
        )
    }

    @Test
    fun aQuietLoadingFrameAfterATapSettlesOnlyWhenTheDetailIsDrawn() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val cache = SnapshotCache(tracker, loading = { frame: String -> frame == "loading" }) {
            if (tracker.now() < 1_300) "loading" else "detail"
        }
        launch {
            delay(450)
            tracker.onScreenChanged()
        }

        assertTrue(cache.awaitAfterAction(cache.now()))
        assertEquals("detail", cache.current())
    }

    // Plan 9B, ContactsAddContact: the activity that a tap started in another app's process, which started cold, sent its
    // first event about a second after the tap; the snapshot after the action must show it, not the screen before. The
    // tapped view's own click event came first, about 200 ms after the tap, as on kestrel-api37 and kestrel-aw.
    @Test
    fun theSnapshotAfterAnActionShowsTheActivityThatItStartedInAColdProcess() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val cache = SnapshotCache(tracker) { if (tracker.now() < 1_900) "dialer" else "editor" }
        assertEquals("dialer", cache.current())
        delay(1_000)
        val tapped = cache.now()
        launch {
            delay(200)
            tracker.onScreenChanged(reaction = ScreenEvents.reacts(AccessibilityEvent.TYPE_VIEW_CLICKED))
            delay(700)
            tracker.onScreenChanged(window = 7)
        }

        assertTrue(cache.awaitAfterAction(tapped))
        assertEquals("editor", cache.current())
        assertEquals(tapped + 900 + ScreenChangeTracker.ACTION_QUIET_MILLIS, tracker.now())
    }

    // A swipe's list scrolled while the finger was still on the screen, and its events ended before the gesture did: the
    // wait after it counts that reaction and does not wait for another one until the limit.
    @Test
    fun aReactionDuringTheActionCountsForTheWaitAfterIt() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val cache = SnapshotCache(tracker) { "list" }
        delay(1_000)
        val dispatched = cache.now()
        launch {
            delay(100)
            tracker.onScreenChanged()
        }
        // The gesture ends 300 ms after its dispatch.
        delay(300)

        assertTrue(cache.awaitAfterAction(dispatched))
        assertEquals(dispatched + 300 + ScreenChangeTracker.ACTION_QUIET_MILLIS, tracker.now())
    }

    // Plan 9B, A88: a notes editor enabled its Save and its Undo 500 ms after the last change of its text, without an event
    // that Kestrel waited for, and the snapshot 200 ms after Kestrel typed still showed both disabled, so the agent and the
    // completion audit took the edit as saved.
    @Test
    fun theSnapshotAfterTypingShowsWhatTheAppChangedAfterAPauseInTheTyping() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        delay(1_000)
        val typed = tracker.now()
        val cache = SnapshotCache(tracker) { if (tracker.now() < typed + 50 + 500) "save disabled" else "save enabled" }
        launch {
            delay(50)
            tracker.onScreenChanged()
        }
        // Kestrel reads the field back before it waits.
        delay(100)

        assertTrue(cache.awaitAfterEdit(typed, Editor.AGENT))
        assertEquals("save enabled", cache.current())
    }

    // The review of plan 9B: the agent's wait after typing also slowed the owner's dictation, which edits the field once for
    // each piece of speech. The owner's edits keep the usual wait after an action.
    @Test
    fun theOwnersEditKeepsTheUsualWaitAfterAnAction() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        delay(1_000)
        val typed = tracker.now()
        val cache = SnapshotCache(tracker) { "field" }
        launch {
            delay(50)
            tracker.onScreenChanged()
        }
        delay(100)

        assertTrue(cache.awaitAfterEdit(typed, Editor.OWNER))
        assertEquals(typed + 100 + ScreenChangeTracker.ACTION_QUIET_MILLIS, tracker.now())
    }

    @Test
    fun aPersistentLoadingFrameSpendsOnlyTheCommandsQuietBudget() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val cache = SnapshotCache(tracker, loading = { frame: String -> frame == "loading" }) { "loading" }
        val budget = QuietBudget(800)
        withContext(budget) {
            assertFalse(cache.awaitAfterAction(cache.now()))
            assertEquals(800, tracker.now())
            assertEquals(ScreenChangeTracker.ACTION_QUIET_MILLIS, budget.remainingMillis)
            assertEquals("loading", cache.current())
        }
    }

    @Test
    fun reusesTheSnapshotUntilTheScreenChangesAndThenWaitsForAQuietScreen() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        var builds = 0
        val cache = SnapshotCache(tracker) { ++builds }

        assertEquals(1, cache.current())
        assertEquals(1, cache.current())
        val changedAt = testScheduler.currentTime
        tracker.onScreenChanged()

        assertEquals(2, cache.current())
        assertTrue(testScheduler.currentTime - changedAt >= ScreenChangeTracker.SNAPSHOT_QUIET_MILLIS)
    }

    @Test
    fun aChangeDuringABuildMakesTheNextCallBuildAgain() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        var builds = 0
        val cache = SnapshotCache(tracker) {
            builds++
            if (builds == 1) tracker.onScreenChanged()
            builds
        }

        assertEquals(1, cache.current())
        assertEquals(2, cache.current())
    }

    @Test
    fun anInvalidateDuringABuildIsNotLost() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        var builds = 0
        lateinit var cache: SnapshotCache<Int>
        cache = SnapshotCache(tracker) {
            builds++
            // Another caller invalidates the cache while this snapshot is being built.
            if (builds == 1) cache.invalidate()
            builds
        }

        assertEquals(1, cache.current())
        assertEquals(2, cache.current())
    }

    @Test
    fun callersOnABusyScreenWaitForQuietSideBySide() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        var builds = 0
        val cache = SnapshotCache(tracker) {
            delay(100)
            ++builds
        }
        cache.current()
        // From now on the screen changes every 50 ms, as a stopwatch would.
        val ticking = launch {
            while (true) {
                tracker.onScreenChanged()
                delay(50)
            }
        }
        val started = testScheduler.currentTime

        val first = async { cache.current() }
        val second = async { cache.current() }
        first.await()
        second.await()
        ticking.cancel()

        // Each caller waits at most 3 s for quiet and then builds; the second does not wait 3 s more after the first.
        assertTrue(testScheduler.currentTime - started < 2 * QuietBudget.MILLIS)
    }

    @Test
    fun aCommandOnAScreenThatNeverGoesQuietWaitsForItAtMostItsBudgetInAll() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        var builds = 0
        val cache = SnapshotCache(tracker) {
            delay(BUILD_MILLIS)
            ++builds
        }
        // A change every 110 ms, as SystemUI's shade sends while it sets its date again and again.
        val ticking = launch {
            while (true) {
                tracker.onScreenChanged()
                delay(110)
            }
        }

        // A command in the shade: the snapshot that finds the element, the settle wait after the action, and the
        // snapshots that check what the action did.
        withQuietBudget {
            cache.current()
            tracker.awaitQuiet(ScreenChangeTracker.ACTION_QUIET_MILLIS, since = tracker.now())
            cache.current()
            cache.current()
        }
        ticking.cancel()

        // The first wait spends the budget, the settle wait still lasts its own quiet time, and the builds take theirs.
        assertEquals(3, builds)
        assertEquals(QuietBudget.MILLIS + ScreenChangeTracker.ACTION_QUIET_MILLIS + builds * BUILD_MILLIS, testScheduler.currentTime)
    }

    @Test
    fun withASpentBudgetTheSnapshotAfterAnActionStillShowsTheAppsReaction() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        var builds = 0
        val cache = SnapshotCache(tracker) { ++builds }
        assertEquals(1, cache.current())

        val after = withContext(QuietBudget(0)) {
            // The app reacts to the action 100 ms after it.
            launch {
                delay(100)
                tracker.onScreenChanged()
            }
            tracker.awaitQuiet(ScreenChangeTracker.ACTION_QUIET_MILLIS, since = tracker.now())
            cache.current()
        }

        // Not the snapshot from before the action, which a settle wait of 0 ms would have handed out from the cache.
        assertEquals(2, after)
    }

    @Test
    fun aCommandOnAScreenThatGoesQuietStillWaitsForItBeforeEachSnapshot() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val builtAt = mutableListOf<Long>()
        val cache = SnapshotCache(tracker) { testScheduler.currentTime.also { builtAt += it } }

        withQuietBudget {
            // The screen changes for 250 ms after the command starts, and the snapshot waits for 150 ms of quiet after it.
            val changes = launch {
                repeat(6) {
                    tracker.onScreenChanged()
                    delay(50)
                }
            }
            cache.current()
            changes.join()
            // An action's change later on gets its own wait.
            tracker.onScreenChanged()
            cache.current()
        }

        assertEquals(listOf(400L, 550L), builtAt)
    }

    @Test
    fun invalidateMakesTheNextCallBuildAgain() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        var builds = 0
        val cache = SnapshotCache(tracker) { ++builds }
        cache.current()

        cache.invalidate()

        assertEquals(2, cache.current())
    }

    @Test
    fun latestGivesTheNewestSnapshotWithoutWaitingOrBuilding() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        var builds = 0
        val cache = SnapshotCache(tracker) { ++builds }
        assertNull(cache.latest())
        cache.current()
        val changedAt = testScheduler.currentTime
        tracker.onScreenChanged()

        // The screen has changed, but latest() gives the snapshot that was built last, at once.
        assertEquals(1, cache.latest())
        assertEquals(1, builds)
        assertEquals(changedAt, testScheduler.currentTime)
    }

    /**
     * A window that another app opened at the clock's [start] and that slides into place for [slideMillis]. Its
     * position is the distance that it still has to go, 0 once it is in place, so that a snapshot shows where the window
     * was when it was built.
     */
    private class SlidingWindow(private val clock: () -> Long, private val slideMillis: Long) {
        private val start = clock()
        var reads = 0
            private set

        fun position(): Long = maxOf(0L, slideMillis - (clock() - start))

        // The fake read of the bounds, past any cache, that compares the window's position now with a snapshot's. Only a
        // window that has arrived, at position 0, fills the screen.
        val places = object : PlaceCheck<Long> {
            override suspend fun inPlace(value: Long, windows: Set<Int>): Boolean {
                reads++
                assertTrue(windows.isNotEmpty())
                return value == position()
            }

            override fun mayBeMidway(value: Long, window: Int): Boolean = value != 0L

            override fun betweenScreens(value: Long): Boolean = false

            override suspend fun screenListed(): Boolean = true

            override fun forget() = Unit
        }
    }

    /**
     * A window that another app opens at the clock's [start] and that Android reports, as kestrel-api37 did (fix 95 of
     * plan 8F), in steps: at [midway] with an event at once, and there, with every read of its bounds and nodes, until
     * [arrivesAfter] later, when the next event reports it at its place, 0, where it fills the screen.
     */
    private class SteppedWindow(private val clock: () -> Long, private val midway: Long, private val arrivesAfter: Long) {
        private val start = clock()

        fun reported(): Long = if (clock() - start < arrivesAfter) midway else 0L

        val places = object : PlaceCheck<Long> {
            override suspend fun inPlace(value: Long, windows: Set<Int>): Boolean = value == reported()

            override fun mayBeMidway(value: Long, window: Int): Boolean = value != 0L

            override fun betweenScreens(value: Long): Boolean = false

            override suspend fun screenListed(): Boolean = true

            override fun forget() = Unit
        }
    }

    @Test
    fun aWindowThatAndroidHoldsAtAMidwayPointOfItsTransitionIsNotHandedOutThere() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val window = SteppedWindow({ testScheduler.currentTime }, midway = 73, arrivesAfter = 420)
        val built = mutableListOf<Long>()
        val cache = SnapshotCache(tracker, window.places) { window.reported().also { built += it } }
        tracker.onScreenChanged(window = 4)
        launch {
            delay(420)
            tracker.onScreenChanged(window = 4)
        }

        // The first snapshot shows the window at its midway point, and a read 100 ms later finds it there still; the
        // snapshot that counts is the one of the window at its place, built after the step that brought it there.
        assertEquals(0L, cache.current())
        assertEquals(73L, built.first())
        assertTrue(testScheduler.currentTime >= 420L)
    }

    @Test
    fun aWindowThatDoesNotFillTheScreenCountsAsInPlaceOnceItsPositionHeldForAStepOfATransition() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        // A dialog, which rests where it does not fill the screen, and whose event was its last.
        val dialog = SteppedWindow({ testScheduler.currentTime }, midway = 500, arrivesAfter = Long.MAX_VALUE)
        val cache = SnapshotCache(tracker, dialog.places) { dialog.reported() }
        tracker.onScreenChanged(window = 4)

        assertEquals(500L, cache.current())
        // Read again every 100 ms after the snapshot of 150 ms, and last when its event lies a step of a transition back.
        assertEquals(ScreenChangeTracker.TRANSITION_STEP_MILLIS, testScheduler.currentTime)
    }

    /**
     * A window of an app that does not draw edge to edge, as on the A71 (fix 95 of plan 8F, review), which Android reports
     * at [midway] until [arrivesAfter] after the clock's start and then where it rests, inside the status bar and the
     * navigation bar of [PHONE]. Its place check judges the bounds by [PHONE]'s resting place.
     */
    private class InsetWindow(private val clock: () -> Long, private val midway: IntRect, private val arrivesAfter: Long) {
        private val start = clock()

        fun reported(): IntRect = if (clock() - start < arrivesAfter) midway else RESTS_INSIDE_THE_BARS

        val places = object : PlaceCheck<IntRect> {
            override suspend fun inPlace(value: IntRect, windows: Set<Int>): Boolean = value == reported()

            override fun mayBeMidway(value: IntRect, window: Int): Boolean = !PHONE.holds(value)

            override fun betweenScreens(value: IntRect): Boolean = false

            override suspend fun screenListed(): Boolean = true

            override fun forget() = Unit
        }
    }

    @Test
    fun aWindowThatRestsInsideTheSystemBarsCountsAsInPlaceAtTheFirstReadThatFindsItThere() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val window = InsetWindow({ testScheduler.currentTime }, midway = RESTS_INSIDE_THE_BARS, arrivesAfter = 0)
        val cache = SnapshotCache(tracker, window.places) { window.reported() }
        tracker.onScreenChanged(window = 4)

        assertEquals(RESTS_INSIDE_THE_BARS, cache.current())
        assertEquals(ScreenChangeTracker.SNAPSHOT_QUIET_MILLIS + ScreenChangeTracker.SETTLE_CHECK_MILLIS, testScheduler.currentTime)
    }

    @Test
    fun aWindowInsideTheSystemBarsAtAMidwayPointIsStillHeld() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val window = InsetWindow({ testScheduler.currentTime }, midway = IntRect(73, 80, 1153, 2274), arrivesAfter = 420)
        val cache = SnapshotCache(tracker, window.places) { window.reported() }
        tracker.onScreenChanged(window = 4)
        launch {
            delay(420)
            tracker.onScreenChanged(window = 4)
        }

        assertEquals(RESTS_INSIDE_THE_BARS, cache.current())
        assertTrue(testScheduler.currentTime >= 420L)
    }

    // A pane of a dialog's window, such as a bottom sheet's, appears and goes every 300 ms: its events never restart the
    // hold of the window, which no event has moved since it opened, so the dialog counts as in place a step after it
    // opened rather than at the check's limit.
    @Test
    fun theEventsOfAWindowsPanesDoNotHoldTheWindowLonger() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val dialog = SteppedWindow({ testScheduler.currentTime }, midway = 500, arrivesAfter = Long.MAX_VALUE)
        val cache = SnapshotCache(tracker, dialog.places) { dialog.reported() }
        tracker.onScreenChanged(window = 4)
        val panes = launch {
            while (true) {
                delay(300)
                tracker.onScreenChanged(window = 4, pane = true)
            }
        }

        val value = cache.current()
        panes.cancel()

        assertEquals(500L, value)
        assertTrue(testScheduler.currentTime < ScreenChangeTracker.SETTLE_MAX_MILLIS)
    }

    @Test
    fun aWindowThatFillsTheScreenWaitsOnlyForTheReadThatFindsItInPlace() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val arrived = SteppedWindow({ testScheduler.currentTime }, midway = 0, arrivesAfter = 0)
        var builds = 0L
        val cache = SnapshotCache(tracker, arrived.places) { 0L.also { builds++ } }
        tracker.onScreenChanged(window = 4)

        assertEquals(0L, cache.current())
        assertEquals(ScreenChangeTracker.SNAPSHOT_QUIET_MILLIS + ScreenChangeTracker.SETTLE_CHECK_MILLIS, testScheduler.currentTime)
        assertEquals(1L, builds)
    }

    @Test
    fun aSnapshotOfAWindowThatStillMovesIsBuiltAgainOnceTheWindowHasStopped() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val window = SlidingWindow({ testScheduler.currentTime }, slideMillis = 600)
        val built = mutableListOf<Long>()
        val cache = SnapshotCache(tracker, window.places) { window.position().also { built += it } }
        tracker.onScreenChanged(window = 4)

        // The first snapshot, after 150 ms of quiet, shows the window in the middle of its slide; it is not returned.
        assertEquals(0L, cache.current())
        assertTrue(built.first() > 0L)
        assertEquals(0L, built.last())
        // Built again once the window had stopped, and checked by a second read 100 ms later.
        assertTrue(testScheduler.currentTime in 600L..600L + 2 * ScreenChangeTracker.SETTLE_CHECK_MILLIS)

        // The settled snapshot stays until the screen changes again.
        val builds = built.size
        assertEquals(0L, cache.current())
        assertEquals(builds, built.size)
    }

    @Test
    fun aWindowThatNeverStopsCountsAsSettled1500MillisecondsAfterItsEvent() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val window = SlidingWindow({ testScheduler.currentTime }, slideMillis = 60_000)
        val builtAt = mutableListOf<Long>()
        val cache = SnapshotCache(tracker, window.places) {
            builtAt += testScheduler.currentTime
            window.position()
        }
        tracker.onScreenChanged(window = 4)

        val value = cache.current()

        // The window counts as settled 1.5 s after its event, and the newest snapshot counts.
        assertEquals(value, 60_000L - builtAt.last())
        assertTrue(testScheduler.currentTime >= ScreenChangeTracker.SETTLE_MAX_MILLIS)
        assertTrue(testScheduler.currentTime <= ScreenChangeTracker.SETTLE_MAX_MILLIS + ScreenChangeTracker.SETTLE_CHECK_MILLIS)
        assertTrue(builtAt.size > 1)
    }

    @Test
    fun noCallWaitsLongerThan1500MillisecondsForTheCheckHoweverManyWindowEventsCome() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val window = SlidingWindow({ testScheduler.currentTime }, slideMillis = 600_000)
        val builtAt = mutableListOf<Long>()
        val cache = SnapshotCache(tracker, window.places) {
            builtAt += testScheduler.currentTime
            window.position()
        }
        // A window that moves and fires an event every 100 ms, such as a popup that grows step by step.
        val events = launch {
            while (true) {
                tracker.onScreenChanged(window = 4)
                delay(100)
            }
        }

        val value = withTimeoutOrNull(60_000) { cache.current() }
        events.cancel()

        assertNotNull("The check never ended", value)
        // The screen never goes quiet, so the first build comes after 3 s; the check after it ends 1.5 s later at most.
        assertEquals(QuietBudget.MILLIS, builtAt.first())
        assertTrue(testScheduler.currentTime - builtAt.first() <= ScreenChangeTracker.SETTLE_MAX_MILLIS)
        assertEquals(value, 600_000L - builtAt.last())
    }

    @Test
    fun withoutARecentWindowEventNothingWaitsForTheWindowsOrReadsThemAgain() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val window = SlidingWindow({ testScheduler.currentTime }, slideMillis = 0)
        var builds = 0L
        val cache = SnapshotCache(tracker, window.places) { ++builds }

        // Any other change of the screen, such as an event of Kestrel's own window, waits only for the quiet screen.
        tracker.onScreenChanged()
        assertEquals(1L, cache.current())
        assertEquals(ScreenChangeTracker.SNAPSHOT_QUIET_MILLIS, testScheduler.currentTime)

        // A window event that is older than the limit waits for nothing either.
        tracker.onScreenChanged(window = 4)
        delay(ScreenChangeTracker.SETTLE_MAX_MILLIS)
        val before = testScheduler.currentTime
        assertEquals(2L, cache.current())
        assertEquals(before, testScheduler.currentTime)
        assertEquals(0, window.reads)
    }

    /**
     * An app's screen that opens another one, as the fixture app's VIEWS does (found on kestrel-api37b, 2026-12-09):
     * from the tap until [shownAfter] after the clock's start, while Android runs the transition, its window list has no
     * active window ([BETWEEN]); then the new screen's window is listed ([SHOWN]). The windows that are listed never move.
     * [polls] counts the reads of the window list alone.
     */
    private class OpeningScreen(private val clock: () -> Long, private val shownAfter: Long, private val pollMillis: Long = 0) {
        private val start = clock()
        var polls = 0
            private set

        fun reported(): String = if (clock() - start < shownAfter) BETWEEN else SHOWN

        val places = object : PlaceCheck<String> {
            override suspend fun inPlace(value: String, windows: Set<Int>): Boolean = true

            override fun mayBeMidway(value: String, window: Int): Boolean = false

            override fun betweenScreens(value: String): Boolean = value == BETWEEN

            // A read of the window list takes [pollMillis], as a slow binder call does.
            override suspend fun screenListed(): Boolean {
                delay(pollMillis)
                return (reported() == SHOWN).also { polls++ }
            }

            override fun forget() = Unit
        }
    }

    @Test
    fun aSnapshotThatAndroidGaveBetweenTwoScreensIsNotHandedOut() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val screen = OpeningScreen({ testScheduler.currentTime }, shownAfter = 700)
        val built = mutableListOf<String>()
        val cache = SnapshotCache(tracker, screen.places) { screen.reported().also { built += it } }
        // The tap changes the screen, but the old screen's window leaves the list without a window event; the new
        // screen's window comes with its own event.
        tracker.onScreenChanged()
        launch {
            delay(700)
            tracker.onScreenChanged(window = 5)
        }

        assertEquals(SHOWN, cache.current())
        // While no window is active, only the window list is read, every 100 ms; the tree is built again once, when it
        // shows the new screen.
        assertEquals(listOf(BETWEEN, SHOWN), built)
        assertTrue(screen.polls >= 5)
        assertTrue(testScheduler.currentTime >= 700L)
    }

    @Test
    fun aWindowListThatStaysBetweenTwoScreensCountsAtTheLimitOfTheCheck() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val screen = OpeningScreen({ testScheduler.currentTime }, shownAfter = Long.MAX_VALUE)
        var builds = 0
        val cache = SnapshotCache(tracker, screen.places) { screen.reported().also { builds++ } }
        tracker.onScreenChanged()

        // The newest snapshot counts once the check of 1.5 s, counted from the first snapshot, has ended: the tree is built
        // again once, at the limit, and only the window list is read before it.
        assertEquals(BETWEEN, cache.current())
        assertEquals(2, builds)
        val first = ScreenChangeTracker.SNAPSHOT_QUIET_MILLIS
        assertTrue(testScheduler.currentTime >= first + ScreenChangeTracker.SETTLE_MAX_MILLIS - ScreenChangeTracker.SETTLE_CHECK_MILLIS)
        assertTrue(testScheduler.currentTime <= first + ScreenChangeTracker.SETTLE_MAX_MILLIS)
    }

    // Recheck, minor 3: when the reads of the window list do not land on the limit, the loop ends before it, and the call
    // still builds the tree once more there, instead of returning its first snapshot of about 1.4 s ago.
    @Test
    fun aCallThatEndsBetweenTwoScreensReturnsASnapshotBuiltAtItsEnd() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val screen = OpeningScreen({ testScheduler.currentTime }, shownAfter = Long.MAX_VALUE, pollMillis = 30)
        val builtAt = mutableListOf<Long>()
        val cache = SnapshotCache(tracker, screen.places) { screen.reported().also { builtAt += testScheduler.currentTime } }
        tracker.onScreenChanged()

        assertEquals(BETWEEN, cache.current())
        assertEquals(2, builtAt.size)
        assertTrue(builtAt.toString(), builtAt.last() >= ScreenChangeTracker.SNAPSHOT_QUIET_MILLIS + ScreenChangeTracker.SETTLE_MAX_MILLIS - ScreenChangeTracker.SETTLE_CHECK_MILLIS)
    }

    private companion object {
        const val BUILD_MILLIS = 100L
        const val BETWEEN = "between two screens"
        const val SHOWN = "the new screen"

        // A portrait phone of 1080 x 2400 with a status bar of 80 px and a 3-button navigation bar of 126 px.
        val PHONE = RestingPlace(IntRect(0, 0, 1080, 2400), listOf(EdgeInsets(0, 80, 0, 126)))
        val RESTS_INSIDE_THE_BARS = IntRect(0, 80, 1080, 2274)
    }
}
