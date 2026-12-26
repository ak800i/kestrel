package dev.kestrel.screen.read

import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenChangeTrackerTest {
    @Test
    fun awaitQuietReturnsOnceTheScreenHasBeenQuietForTheQuietTime() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        launch {
            delay(100)
            tracker.onScreenChanged()
        }

        assertTrue(tracker.awaitQuiet(quietMillis = 200))
        assertEquals(300, testScheduler.currentTime)
    }

    @Test
    fun awaitQuietGivesUpAfterTheLongestWait() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val changes = launch {
            while (true) {
                tracker.onScreenChanged()
                delay(50)
            }
        }

        assertFalse(tracker.awaitQuiet(quietMillis = 200))
        assertEquals(QuietBudget.MILLIS, testScheduler.currentTime)
        changes.cancel()
    }

    @Test
    fun quietTimeCountsFromAnActionEvenWhenTheScreenWasAlreadyQuiet() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        delay(1_000)

        assertTrue(tracker.awaitQuiet(quietMillis = 200, since = testScheduler.currentTime))
        assertEquals(1_200, testScheduler.currentTime)
    }

    // Plan 9B, ContactsAddContact: a tap that started another app's activity, whose process started cold, brought its first
    // event about a second later, and a wait that called the screen quiet 200 ms after the tap reported that nothing changed.
    // The tapped view's own click event, which came about 200 ms after the tap, is no reaction of the screen.
    @Test
    fun aWaitAfterAnActionWaitsForTheFirstChangeOfAScreenThatReactsLate() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        delay(1_000)
        val acted = tracker.now()
        launch {
            delay(200)
            tracker.onScreenChanged(reaction = ScreenEvents.reacts(AccessibilityEvent.TYPE_VIEW_CLICKED))
            delay(700)
            tracker.onScreenChanged(window = 7)
        }

        assertTrue(tracker.awaitQuiet(ScreenChangeTracker.ACTION_QUIET_MILLIS, since = acted, reaction = reaction(acted)))
        assertEquals(acted + 900 + ScreenChangeTracker.ACTION_QUIET_MILLIS, testScheduler.currentTime)
    }

    @Test
    fun aScreenThatReactsAtOnceIsQuietAfterItsQuietTimeAndOneThatNeverReactsAtTheLimit() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        delay(1_000)
        val budget = QuietBudget()
        withContext(budget) {
            val tapped = tracker.now()
            launch {
                delay(50)
                tracker.onScreenChanged()
            }
            assertTrue(tracker.awaitQuiet(ScreenChangeTracker.ACTION_QUIET_MILLIS, since = tapped, reaction = reaction(tapped)))
            assertEquals(tapped + 50 + ScreenChangeTracker.ACTION_QUIET_MILLIS, testScheduler.currentTime)

            // A press that only the view acknowledges changes nothing else.
            val pressed = tracker.now()
            launch {
                delay(200)
                tracker.onScreenChanged(reaction = ScreenEvents.reacts(AccessibilityEvent.TYPE_VIEW_CLICKED))
            }
            assertTrue(tracker.awaitQuiet(ScreenChangeTracker.ACTION_QUIET_MILLIS, since = pressed, reaction = reaction(pressed)))
            assertEquals(pressed + ScreenChangeTracker.SETTLE_MAX_MILLIS, testScheduler.currentTime)
        }
        assertEquals(QuietBudget.MILLIS, budget.remainingMillis)
    }

    @Test
    fun theWaitsOfOneCommandOnAScreenThatNeverGoesQuietTakeItsBudgetInAll() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        // A change every 110 ms, as SystemUI's shade sends while it sets its date again and again.
        val changes = launch {
            while (true) {
                tracker.onScreenChanged()
                delay(110)
            }
        }

        val quiet = withQuietBudget {
            listOf(
                tracker.awaitQuiet(ScreenChangeTracker.SNAPSHOT_QUIET_MILLIS),
                tracker.awaitQuiet(ScreenChangeTracker.ACTION_QUIET_MILLIS, since = tracker.now()),
                tracker.awaitQuiet(ScreenChangeTracker.SNAPSHOT_QUIET_MILLIS),
                // A run inside the command keeps the command's budget.
                withQuietBudget { tracker.awaitQuiet(ScreenChangeTracker.ACTION_QUIET_MILLIS, since = tracker.now()) },
            )
        }
        changes.cancel()

        // The first wait spends the budget; each wait after an action then still lasts its own quiet time.
        assertEquals(listOf(false, false, false, false), quiet)
        assertEquals(QuietBudget.MILLIS + 2 * ScreenChangeTracker.ACTION_QUIET_MILLIS, testScheduler.currentTime)
    }

    @Test
    fun aScreenThatGoesQuietSettlesWithinACommandAsItDoesOutsideOne() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val changes = launch {
            repeat(6) {
                tracker.onScreenChanged()
                delay(50)
            }
        }
        val budget = QuietBudget()

        withContext(budget) {
            // The last change comes at 250 ms, so the snapshot's wait ends 150 ms later.
            assertTrue(tracker.awaitQuiet(ScreenChangeTracker.SNAPSHOT_QUIET_MILLIS))
            assertEquals(400, testScheduler.currentTime)
            // The settle wait after an action counts from the action.
            assertTrue(tracker.awaitQuiet(ScreenChangeTracker.ACTION_QUIET_MILLIS, since = tracker.now()))
            assertEquals(600, testScheduler.currentTime)
        }
        changes.join()

        // Waits that end because the screen went quiet cost nothing.
        assertEquals(QuietBudget.MILLIS, budget.remainingMillis)
    }

    @Test
    fun aCommandWhoseScreenSettlesAfterEachActionNeverSpendsItsBudget() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val budget = QuietBudget()

        withContext(budget) {
            repeat(10) {
                // Each action makes the app change its screen every 50 ms for 300 ms, as an animation does.
                val animation = launch {
                    repeat(7) {
                        tracker.onScreenChanged()
                        delay(50)
                    }
                }
                val acted = tracker.now()
                assertTrue(tracker.awaitQuiet(ScreenChangeTracker.ACTION_QUIET_MILLIS, since = acted))
                assertEquals(acted + 300 + ScreenChangeTracker.ACTION_QUIET_MILLIS, testScheduler.currentTime)
                animation.join()
            }
        }

        assertEquals(QuietBudget.MILLIS, budget.remainingMillis)
    }

    @Test
    fun aWaitAfterAnActionLastsItsQuietTimeAlsoWhenTheBudgetIsSpent() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val changes = launch {
            while (true) {
                tracker.onScreenChanged()
                delay(110)
            }
        }

        withContext(QuietBudget(0)) {
            assertFalse(tracker.awaitQuiet(ScreenChangeTracker.ACTION_QUIET_MILLIS, since = tracker.now()))
            assertEquals(ScreenChangeTracker.ACTION_QUIET_MILLIS, testScheduler.currentTime)
            // A wait for a snapshot has no floor, so it ends at once.
            assertFalse(tracker.awaitQuiet(ScreenChangeTracker.SNAPSHOT_QUIET_MILLIS))
            assertEquals(ScreenChangeTracker.ACTION_QUIET_MILLIS, testScheduler.currentTime)
        }
        changes.cancel()
    }

    @Test
    fun outsideACommandEachWaitHasABudgetOfItsOwn() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val changes = launch {
            while (true) {
                tracker.onScreenChanged()
                delay(50)
            }
        }

        assertFalse(tracker.awaitQuiet(ScreenChangeTracker.SNAPSHOT_QUIET_MILLIS))
        assertFalse(tracker.awaitQuiet(ScreenChangeTracker.SNAPSHOT_QUIET_MILLIS))
        changes.cancel()

        assertEquals(2 * QuietBudget.MILLIS, testScheduler.currentTime)
    }

    @Test
    fun aQuietWaitCountsAnEventThatHadReachedKestrelButWasStillWaitingForItsTurn() = runTest {
        // On kestrel-api37 a tap's own event reached Kestrel 50 ms after the tap, but Android held it on Kestrel's main
        // thread for 150 to 230 ms more, while it read the tapped node again from the busy app for its cache.
        var held = true
        lateinit var tracker: ScreenChangeTracker
        tracker = ScreenChangeTracker(drainEvents = {
            if (held) {
                held = false
                delay(50)
                tracker.onScreenChanged()
            }
        }) { testScheduler.currentTime }

        assertTrue(tracker.awaitQuiet(ScreenChangeTracker.ACTION_QUIET_MILLIS, since = tracker.now()))
        // The held event came at 250 ms, and the screen then had to be quiet for the whole quiet time again.
        assertEquals(250 + ScreenChangeTracker.ACTION_QUIET_MILLIS, testScheduler.currentTime)
    }

    @Test
    fun aConditionWaitReadsAtOnceAndThenEveryPollUntilItHolds() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        var reads = 0
        val budget = QuietBudget()

        val value = withContext(budget) { tracker.awaitValue(limitMillis = 1_000, pollMillis = 100) { if (++reads == 4) "shown" else null } }

        assertEquals("shown", value)
        assertEquals(300, testScheduler.currentTime)
        // A wait that got its value costs nothing, as a wait that found the screen quiet.
        assertEquals(QuietBudget.MILLIS, budget.remainingMillis)
    }

    @Test
    fun aConditionWaitEndsAtItsLimitAndTakesTheTimeFromTheCommandsBudget() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        val budget = QuietBudget()

        val held = withContext(budget) { tracker.awaitCondition(limitMillis = 1_000, pollMillis = 300) { false } }

        assertFalse(held)
        assertEquals(1_000, testScheduler.currentTime)
        assertEquals(QuietBudget.MILLIS - 1_000, budget.remainingMillis)
    }

    @Test
    fun aConditionWaitKeepsItsOwnLimitWhenTheBudgetIsSpent() = runTest {
        val tracker = ScreenChangeTracker { testScheduler.currentTime }
        var reads = 0

        val held = withContext(QuietBudget(0)) { tracker.awaitCondition(limitMillis = 1_000, pollMillis = 100) { ++reads == 3 } }

        assertTrue(held)
        assertEquals(200, testScheduler.currentTime)
    }

    @Test
    fun onlyEventsThatCanChangeTheScreenCount() {
        assertTrue(ScreenEvents.changesScreen(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED))
        assertTrue(ScreenEvents.changesScreen(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
        assertTrue(ScreenEvents.changesScreen(AccessibilityEvent.TYPE_VIEW_SCROLLED))
        assertFalse(ScreenEvents.changesScreen(AccessibilityEvent.TYPE_VIEW_HOVER_ENTER))
        assertFalse(ScreenEvents.changesScreen(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED))
    }

    @Test
    fun eventsOfAnotherAppsWindowMayMoveItAndKestrelsOverlaysNever() {
        val events = WindowEvents(ownPackage = "dev.kestrel", overlayClass = OVERLAY)
        val added = AccessibilityEvent.WINDOWS_CHANGE_ADDED
        val removed = AccessibilityEvent.WINDOWS_CHANGE_REMOVED

        // An app that opens, a window that moves or goes, and the shade's window.
        assertTrue(events.moves(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.example.mail", "com.example.mail.Inbox", 7, 0))
        assertTrue(events.moves(AccessibilityEvent.TYPE_WINDOWS_CHANGED, null, null, 7, added))
        assertTrue(events.moves(AccessibilityEvent.TYPE_WINDOWS_CHANGED, null, null, 7, AccessibilityEvent.WINDOWS_CHANGE_BOUNDS))
        assertTrue(events.moves(AccessibilityEvent.TYPE_WINDOWS_CHANGED, null, null, 3, removed))
        // A window that only became active, and a change of content, move nothing.
        assertFalse(events.moves(AccessibilityEvent.TYPE_WINDOWS_CHANGED, null, null, 7, AccessibilityEvent.WINDOWS_CHANGE_ACTIVE))
        assertFalse(events.moves(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "com.example.mail", null, 7, 0))

        // Kestrel's touch watcher: its state event names Kestrel and the overlays' root class, and the change of the
        // window list that follows names only the window.
        assertFalse(events.moves(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "dev.kestrel", OVERLAY, 9, 0))
        assertFalse(events.moves(AccessibilityEvent.TYPE_WINDOWS_CHANGED, null, null, 9, added))
        assertFalse(events.moves(AccessibilityEvent.TYPE_WINDOWS_CHANGED, null, null, 9, removed))
        // Once removed, the ID is no longer Kestrel's.
        assertTrue(events.moves(AccessibilityEvent.TYPE_WINDOWS_CHANGED, null, null, 9, added))

        // Kestrel's settings app is an app like another: its window slides into place too.
        assertTrue(events.moves(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "dev.kestrel", "dev.kestrel.app.MainActivity", 11, 0))
        assertTrue(events.moves(AccessibilityEvent.TYPE_WINDOWS_CHANGED, null, null, 11, added))
    }

    // Fix 95 of plan 8F, review: a pane that appears, goes or gets a new title is the app's own view inside a window that
    // stays where it is, so it never names the window as moved.
    @Test
    fun aPaneOfAnotherAppsWindowChangesItsContentButDoesNotMoveTheWindow() {
        val events = WindowEvents(ownPackage = "dev.kestrel", overlayClass = OVERLAY)
        val state = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED

        for (pane in listOf(AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED, AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_DISAPPEARED, AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_TITLE)) {
            assertEquals(WindowChange.PANE, events.change(state, "com.example.mail", "android.widget.FrameLayout", 7, 0, pane))
        }
        assertEquals(WindowChange.WINDOW, events.change(state, "com.example.mail", "com.example.mail.Inbox", 7, 0, AccessibilityEvent.CONTENT_CHANGE_TYPE_UNDEFINED))
        assertEquals(WindowChange.NONE, events.change(state, "dev.kestrel", OVERLAY, 9, 0, AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED))
    }

    @Test
    fun kestrelsOverlaysAreRememberedOnlyByTheirNewestSixteenIds() {
        val events = WindowEvents(ownPackage = "dev.kestrel", overlayClass = OVERLAY)
        val added = AccessibilityEvent.WINDOWS_CHANGE_ADDED
        // Each overlay that is shown is a new window; those that take no touches never fire a removal.
        for (id in 100..116) assertFalse(events.moves(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "dev.kestrel", OVERLAY, id, 0))

        assertTrue(events.moves(AccessibilityEvent.TYPE_WINDOWS_CHANGED, null, null, 100, added))
        assertFalse(events.moves(AccessibilityEvent.TYPE_WINDOWS_CHANGED, null, null, 101, added))
        assertFalse(events.moves(AccessibilityEvent.TYPE_WINDOWS_CHANGED, null, null, 116, added))
    }

    @Test
    fun aPassedCheckSettlesOnlyTheWindowsThatEventsNamedBeforeItsSnapshotWasBuilt() {
        var now = 0L
        val tracker = ScreenChangeTracker { now }
        tracker.onScreenChanged(window = 1)
        val beforeTheBuild = tracker.windowEventCount()
        // An event during the build names another window, which the passed check never saw in place.
        tracker.onScreenChanged(window = 2)

        tracker.settled(beforeTheBuild)

        assertEquals(setOf(2), tracker.movingWindows())
        now += ScreenChangeTracker.SETTLE_MAX_MILLIS
        assertEquals(emptySet<Int>(), tracker.movingWindows())
    }

    // The window events that the earlier tests read as booleans: whether the event may move the window itself.
    private fun WindowEvents.moves(eventType: Int, packageName: CharSequence?, className: CharSequence?, windowId: Int, windowChanges: Int) =
        change(eventType, packageName, className, windowId, windowChanges, AccessibilityEvent.CONTENT_CHANGE_TYPE_UNDEFINED) == WindowChange.WINDOW

    private fun reaction(dispatchedAt: Long) = ScreenChangeTracker.Reaction(dispatchedAt, ScreenChangeTracker.SETTLE_MAX_MILLIS)

    private companion object {
        const val OVERLAY = "dev.kestrel.screen.overlay.Overlay"
    }
}
