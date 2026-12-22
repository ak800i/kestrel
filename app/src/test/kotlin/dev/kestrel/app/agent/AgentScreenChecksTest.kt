package dev.kestrel.app.agent

import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.Expect
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.screen.act.ActionResult
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.SystemUiIds
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.model.WindowSummary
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

    @Test
    fun aSwipeGoesAcrossItsElementOrTheAppWindow() {
        val screen = IntRect(0, 0, 1080, 2400)

        assertEquals(field.bounds, AgentScreenChecks.swipeArea(chat, field.key, screen))
        assertEquals(IntRect(0, 0, 1080, 2400), AgentScreenChecks.swipeArea(chat, null, IntRect(0, 0, 10, 10)))
        assertNull(AgentScreenChecks.swipeArea(chat, "gone", screen))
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
    }
}
