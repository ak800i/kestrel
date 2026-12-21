package dev.kestrel.screen.act

import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.SystemUiIds
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.read.FakeNode
import dev.kestrel.screen.read.FakeWindow
import dev.kestrel.screen.read.ScreenChangeTracker
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShadeWindowsTest {
    // Android's window list on kestrel-api37b on 2026-12-09, with the fixture app in front; the shade's root and the power
    // menu as ShadeProbe read them.
    private val display = IntRect(0, 0, 1080, 2400)
    private val app = FakeWindow(FakeNode(packageName = "dev.kestrel.testapp"), id = 237)
    private val shade = systemUi(7, IntRect(0, 0, 1080, 2400), SHADE_ROOT)
    private val statusBar = systemUi(8, IntRect(0, 0, 1080, 132))
    private val headsUp = systemUi(9, IntRect(42, 0, 1038, 342), SHADE_ROOT)
    private val powerMenu = systemUi(310, IntRect(0, 0, 1080, 2337))

    @Test
    fun theShadeIsListedWhileItsWindowCoversTheDisplayAlsoWhenItIsNoLongerActive() {
        assertTrue(ShadeWindows.listed(listOf(shade), display))
        // Right after the dismiss, the app is active again while SystemUI still animates the shade closed.
        assertTrue(ShadeWindows.listed(listOf(systemUi(7, display, SHADE_ROOT, active = false), app), display))
    }

    @Test
    fun theStatusBarAndAHeadsUpNotificationAreNoShade() {
        assertFalse(ShadeWindows.listed(listOf(statusBar, app), display))
        assertFalse(ShadeWindows.listed(listOf(headsUp, statusBar, app), display))
        // A tall window that leaves the display's sides free, as a volume panel at the edge does.
        assertFalse(ShadeWindows.listed(listOf(systemUi(10, IntRect(880, 500, 1080, 1900), SHADE_ROOT), statusBar, app), display))
    }

    @Test
    fun aWindowOfSystemUiThatCoversTheDisplayIsNoShadeWithoutTheShadesRoot() {
        assertFalse(ShadeWindows.listed(listOf(powerMenu), display))
        assertFalse(ShadeWindows.listed(listOf(systemUi(11, display, "com.android.systemui:id/other_root")), display))
        assertFalse(ShadeWindows.listed(listOf(shade), display, SystemUiIds()))
    }

    @Test
    fun aWindowWithTheShadesRootIsTheShadeOnlyWhenItIsSystemUisAndOfTheSystemKind() {
        assertFalse(ShadeWindows.listed(listOf(FakeWindow(FakeNode(packageName = "dev.other", viewId = SHADE_ROOT), kind = WindowKind.SYSTEM)), display))
        assertFalse(ShadeWindows.listed(listOf(FakeWindow(FakeNode(packageName = SystemUiIds.PACKAGE, viewId = SHADE_ROOT), kind = WindowKind.APPLICATION)), display))
        assertFalse(ShadeWindows.listed(listOf(FakeWindow(null, kind = WindowKind.SYSTEM)), display))
    }

    // Plan 9C, Task 19: One UI 5.1's shade on the A71, as the structure probe read it on 20 December 2026: a root without
    // a view ID, whose direct children are SystemUI's backdrop, scrims, the lock screen's message area and the panel.
    @Test
    fun oneUisShadeIsListedByItsPanelUnderARootWithoutAnId() {
        fun child(id: String) = FakeNode(packageName = SystemUiIds.PACKAGE, viewId = "com.android.systemui:id/$id")
        fun window(vararg children: String) =
            FakeWindow(FakeNode(packageName = SystemUiIds.PACKAGE, children = children.map(::child)), id = 7, kind = WindowKind.SYSTEM, bounds = display)
        val oneUi = window("backdrop", "sec_qp_scrim_behind", "scrim_in_front", "keyguard_message_area_container", "notification_panel")
        val ids = SystemUiIds(shadePanelIds = setOf("notification_panel"))
        assertTrue(ShadeWindows.listed(listOf(oneUi, app), display, ids))
        assertFalse(ShadeWindows.listed(listOf(oneUi, app), display, SystemUiIds()))
        // Only a direct child of the root names the shade, and only in a window that covers the display.
        assertFalse(ShadeWindows.listed(listOf(window("backdrop")), display, ids))
        val deep = FakeWindow(FakeNode(packageName = SystemUiIds.PACKAGE, children = listOf(FakeNode(packageName = SystemUiIds.PACKAGE, children = listOf(child("notification_panel"))))), id = 7, kind = WindowKind.SYSTEM, bounds = display)
        assertFalse(ShadeWindows.listed(listOf(deep), display, ids))
        val top = FakeWindow(FakeNode(packageName = SystemUiIds.PACKAGE, children = listOf(child("notification_panel"))), id = 9, kind = WindowKind.SYSTEM, bounds = IntRect(0, 0, 1080, 342))
        assertFalse(ShadeWindows.listed(listOf(top), display, ids))
        // The A71's entry of systemui-parts.json names it.
        assertTrue(ShadeWindows.listed(listOf(oneUi, app), display))
    }

    @Test
    fun theShadeOfALandscapeDisplayIsListedToo() {
        val landscape = IntRect(0, 0, 2400, 1080)
        assertTrue(ShadeWindows.listed(listOf(systemUi(7, landscape, SHADE_ROOT)), landscape))
        assertFalse(ShadeWindows.listed(listOf(systemUi(8, IntRect(0, 0, 2400, 132), SHADE_ROOT)), landscape))
    }

    @Test
    fun theWaitEndsAtTheFirstReadThatNoLongerListsTheShade() = runTest {
        var reads = 0

        val closed = ShadeWindows.awaitClosed(ScreenChangeTracker { testScheduler.currentTime }) { ++reads <= 3 }

        assertTrue(closed)
        assertEquals(4, reads)
        assertEquals(3 * ShadeWindows.POLL_MILLIS, currentTime)
    }

    @Test
    fun theWaitEndsAtItsLimitWhenTheShadeStaysListed() = runTest {
        val closed = ShadeWindows.awaitClosed(ScreenChangeTracker { testScheduler.currentTime }) { true }

        assertFalse(closed)
        assertEquals(ShadeWindows.CLOSE_MILLIS, currentTime)
    }

    @Test
    fun closingTheShadeSettlesOnlyOnceTheShadeHasLeftTheList() = runTest {
        var reads = 0
        var settledAt = -1L

        val result = ShadeWindows.closed(ScreenChangeTracker { testScheduler.currentTime }, locked = false, listed = { ++reads <= 2 }) {
            settledAt = currentTime
            DONE
        }

        assertEquals(DONE, result)
        assertEquals(2 * ShadeWindows.POLL_MILLIS, settledAt)
    }

    @Test
    fun aShadeThatIsStillListedAtTheLimitIsReportedAndNotSettled() = runTest {
        var settled = false

        val result = ShadeWindows.closed(ScreenChangeTracker { testScheduler.currentTime }, locked = false, listed = { true }) {
            settled = true
            DONE
        }

        assertEquals(ActionResult.SHADE_OPEN, result)
        assertFalse(settled)
        assertEquals(ShadeWindows.CLOSE_MILLIS, currentTime)
    }

    @Test
    fun onTheLockScreenClosingTheShadeSettlesWithoutReadingTheList() = runTest {
        var reads = 0

        val result = ShadeWindows.closed(ScreenChangeTracker { testScheduler.currentTime }, locked = true, listed = { ++reads > 0 }) { DONE }

        assertEquals(DONE, result)
        assertEquals(0, reads)
    }

    private fun systemUi(id: Int, bounds: IntRect, root: String? = null, active: Boolean = true) =
        FakeWindow(FakeNode(packageName = SystemUiIds.PACKAGE, viewId = root), id = id, kind = WindowKind.SYSTEM, bounds = bounds, active = active, focused = active)

    private companion object {
        const val SHADE_ROOT = "com.android.systemui:id/legacy_window_root"
        val DONE = ActionResult.Done(ActionMethod.GLOBAL_ACTION)
    }
}
