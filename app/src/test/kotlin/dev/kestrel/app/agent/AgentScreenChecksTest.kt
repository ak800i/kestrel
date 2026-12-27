package dev.kestrel.app.agent

import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.Expect
import dev.kestrel.agent.port.LaunchShown
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.screen.act.ActionResult
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.SystemUiIds
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.model.WindowSummary
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentScreenChecksTest {
    private val chat = ScreenBuilder.screen("com.viber.voip") {
        field("Type a message", null, 2000)
        button("Send", 2000, left = 940)
    }
    private val field = chat.elements[0]

    @Test
    fun theElementMustStillLookAsTheObservationShowedIt() {
        val expect = Expect("Type a message", "android.widget.EditText", "com.viber.voip", editable = true, password = false, checkable = false)
        val expected = AgentScreenChecks.expected(expect)

        assertTrue(expected(field))
        assertFalse(expected(field.copy(label = "Search")))
        assertFalse(expected(field.copy(password = true)))
        assertFalse(expected(field.copy(packageName = "org.telegram.messenger")))
    }

    @Test
    fun anAppIsInFrontOnlyWithAnActionableElementInItsWindow() {
        val loading = ScreenBuilder.screen("com.viber.voip") { text("Loading", 1000) }

        assertTrue(AgentScreenChecks.inFront(chat, "com.viber.voip", before = null))
        assertFalse(AgentScreenChecks.inFront(loading, "com.viber.voip", before = null))
        assertFalse(AgentScreenChecks.inFront(chat, "org.telegram.messenger", before = null))
        assertTrue(AgentScreenChecks.inFront(chat, null, before = "com.android.launcher3"))
        assertFalse(AgentScreenChecks.inFront(chat, null, before = "com.viber.voip"))
    }

    // Plan 9B, ContactsAddContact: open_app Contacts while another Contacts screen was in front ended at once, before the
    // screen that the launch opened came.
    // Review of plan 9B's settle fix: an app in front that takes the launch in its own window (onNewIntent, a deep link, a
    // clock that adds the alarm to the list in front) shows the launch's screen in the window that was in front.
    @Test
    fun aLaunchsScreenIsANewWindowOrTheWindowInFrontWithOtherContent() {
        val editor = ScreenBuilder("com.google.android.contacts", windowId = 5).apply { button("Save", 200) }.build()
        val list = ScreenBuilder("com.google.android.contacts", windowId = 6).apply { button("Create contact", 2000) }.build()
        val added = ScreenBuilder("com.google.android.contacts", windowId = 5).apply {
            button("Save", 200)
            text("Added", 400)
        }.build()

        assertEquals(LaunchShown.ALREADY_SHOWN, AgentScreenChecks.launched(editor, "com.google.android.contacts", before = editor))
        assertEquals(LaunchShown.OPENED, AgentScreenChecks.launched(added, "com.google.android.contacts", before = editor))
        assertEquals(LaunchShown.OPENED, AgentScreenChecks.launched(list, "com.google.android.contacts", before = editor))
        assertNull(AgentScreenChecks.launched(list, "com.viber.voip", before = editor))
        assertEquals(LaunchShown.OPENED, AgentScreenChecks.launched(chat, null, before = editor))
        assertNull(AgentScreenChecks.launched(list, null, before = editor))
    }

    @Test
    fun aLaunchThatChangesTheWindowInFrontEndsItsWaitAtTheChange() = runTest {
        val editor = ScreenBuilder("com.google.android.contacts", windowId = 5).apply { button("Save", 200) }.build()
        val added = ScreenBuilder("com.google.android.contacts", windowId = 5).apply {
            button("Save", 200)
            text("Added", 400)
        }.build()

        val shown = awaitLaunch("com.google.android.contacts", editor) { if (it < 300) editor else added }

        assertEquals(LaunchShown.OPENED to 300L, shown)
    }

    @Test
    fun aLaunchOfTheScreenAlreadyInFrontEndsAfterItsShorterLimit() = runTest {
        val editor = ScreenBuilder("com.google.android.contacts", windowId = 5).apply { button("Save", 200) }.build()

        assertEquals(LaunchShown.ALREADY_SHOWN to LaunchShown.ALREADY_SHOWN_MILLIS, awaitLaunch("com.google.android.contacts", editor) { editor })
    }

    @Test
    fun aLaunchThatNeverShowsItsAppWaitsTheWholeLimit() = runTest {
        val editor = ScreenBuilder("com.google.android.contacts", windowId = 5).apply { button("Save", 200) }.build()

        assertEquals(LaunchShown.NOT_SHOWN to LAUNCH_MILLIS, awaitLaunch("com.viber.voip", editor) { editor })
    }

    // What a launch from [before] showed and when, with the screen that [at] gives for each moment of the wait.
    private suspend fun TestScope.awaitLaunch(packageName: String, before: ScreenSnapshot, at: (Long) -> ScreenSnapshot): Pair<LaunchShown, Long> {
        val started = testScheduler.currentTime
        val shown = AgentScreenChecks.awaitLaunch(packageName, LAUNCH_MILLIS, before, 100, { testScheduler.currentTime }) { at(testScheduler.currentTime - started) }
        return shown to testScheduler.currentTime - started
    }

    @Test
    fun aSwipeGoesAcrossItsElementOrTheAppWindow() {
        val screen = IntRect(0, 0, 1080, 2400)

        assertEquals(field.bounds, AgentScreenChecks.swipeArea(chat, field.key, screen))
        assertEquals(IntRect(0, 0, 1080, 2400), AgentScreenChecks.swipeArea(chat, null, IntRect(0, 0, 10, 10)))
        assertNull(AgentScreenChecks.swipeArea(chat, "gone", screen))
    }

    // Plan 9B's fix round 2: on the open shade a stroke without a target goes across its tiles, where a downward stroke opens
    // all of Quick Settings with its brightness; from the screen's middle, below the tiles, it opened nothing.
    @Test
    fun aSwipeOnTheOpenShadeGoesAcrossItsTiles() {
        val screen = IntRect(0, 0, 1080, 2400)
        val shade = ScreenSnapshot(
            0,
            listOf(WindowSummary(9, WindowKind.SYSTEM, SystemUiIds.PACKAGE, null, screen, layer = 3, active = true, focused = true)),
            listOf(
                ScreenElement("tile", 9, packageName = SystemUiIds.PACKAGE, className = "android.widget.Switch", label = "On", bounds = IntRect(42, 525, 529, 735)),
                ScreenElement(
                    "label", 9, parent = 0, packageName = SystemUiIds.PACKAGE, viewId = "${SystemUiIds.PACKAGE}:id/tile_label", label = "Internet",
                    bounds = IntRect(163, 579, 418, 630),
                ),
                ScreenElement("tile2", 9, packageName = SystemUiIds.PACKAGE, className = "android.widget.Switch", label = "Off", bounds = IntRect(550, 525, 1037, 735)),
                ScreenElement(
                    "label2", 9, parent = 2, packageName = SystemUiIds.PACKAGE, viewId = "${SystemUiIds.PACKAGE}:id/tile_label", label = "Flashlight",
                    bounds = IntRect(671, 579, 979, 630),
                ),
            ),
        )

        assertEquals(IntRect(42, 525, 1037, 735), AgentScreenChecks.swipeArea(shade, null, screen))
    }

    // Plan 9C, Task 22: with SystemUI's shade over the app, a swipe without an element goes across the shade's Quick
    // Settings, from which a swipe down opens them all; on One UI a swipe from the screen's centre, over the
    // notifications, left the A71's Quick Settings closed (the dnd runs that escalated).
    @Test
    fun aSwipeOverTheShadeGoesAcrossItsQuickSettings() {
        val screen = IntRect(0, 0, 1080, 2400)
        val panel = IntRect(0, 150, 1080, 520)
        val shade = WindowSummary(id = 99, kind = WindowKind.SYSTEM, packageName = SystemUiIds.PACKAGE, bounds = screen, layer = 10)
        val tiles = field.copy(
            key = "systemui|0", windowId = 99, packageName = SystemUiIds.PACKAGE, className = "android.widget.LinearLayout",
            viewId = "${SystemUiIds.PACKAGE}:id/quick_qs_panel", label = null, text = null, bounds = panel, editable = false,
        )
        val open = chat.copy(windows = chat.windows + shade, elements = chat.elements + tiles)

        assertEquals(panel, AgentScreenChecks.swipeArea(open, null, screen))
        assertEquals(field.bounds, AgentScreenChecks.swipeArea(open, field.key, screen))
    }

    @Test
    fun anUncertainPressReachesTheAgentAsDoneAndUncertain() {
        // Plan 5A's ScreenSteps reads `uncertain` only on an outcome that is done (design D32 item 29 of sub-project 5).
        assertEquals(ActionOutcome(done = true, uncertain = true), AppScreenPort.outcome(ActionResult.UNCERTAIN))
        assertEquals(ActionOutcome(done = false, reason = ActionResult.CHANGED.reason), AppScreenPort.outcome(ActionResult.CHANGED))
        assertEquals(ActionOutcome(done = false, reason = ActionResult.HELD_CHANGED.reason, untouched = true), AppScreenPort.outcome(ActionResult.HELD_CHANGED))
    }

    private companion object {
        const val LAUNCH_MILLIS = 5_000L
    }
}
