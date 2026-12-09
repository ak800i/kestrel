package dev.kestrel.screen.act

import dev.kestrel.screen.model.IntRect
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
    // Android's window list on kestrel-api37b on 2026-12-09, with the fixture app in front.
    private val display = IntRect(0, 0, 1080, 2400)
    private val app = FakeWindow(FakeNode(packageName = "dev.kestrel.testapp"), id = 237)
    private val shade = systemUi(7, IntRect(0, 0, 1080, 2400))
    private val statusBar = systemUi(8, IntRect(0, 0, 1080, 132))
    private val headsUp = systemUi(9, IntRect(42, 0, 1038, 342))

    @Test
    fun theShadeIsListedWhileItsWindowCoversTheDisplayAlsoWhenItIsNoLongerActive() {
        assertTrue(ShadeWindows.listed(listOf(shade), display))
        // Right after the dismiss, the app is active again while SystemUI still animates the shade closed.
        assertTrue(ShadeWindows.listed(listOf(systemUi(7, display, active = false), app), display))
    }

    @Test
    fun theStatusBarAndAHeadsUpNotificationAreNoShade() {
        assertFalse(ShadeWindows.listed(listOf(statusBar, app), display))
        assertFalse(ShadeWindows.listed(listOf(headsUp, statusBar, app), display))
        // A tall window of SystemUI's that leaves the display's sides free, as a volume panel at the edge does.
        assertFalse(ShadeWindows.listed(listOf(systemUi(10, IntRect(880, 500, 1080, 1900)), statusBar, app), display))
    }

    @Test
    fun aWindowOfTheDisplaysSizeIsTheShadeOnlyWhenItIsSystemUisAndOfTheSystemKind() {
        assertFalse(ShadeWindows.listed(listOf(FakeWindow(FakeNode(packageName = "dev.other"), kind = WindowKind.SYSTEM)), display))
        assertFalse(ShadeWindows.listed(listOf(FakeWindow(FakeNode(packageName = ShadeWindows.SYSTEM_UI), kind = WindowKind.APPLICATION)), display))
        assertFalse(ShadeWindows.listed(listOf(FakeWindow(null, kind = WindowKind.SYSTEM)), display))
    }

    @Test
    fun theShadeOfALandscapeDisplayIsListedToo() {
        val landscape = IntRect(0, 0, 2400, 1080)
        assertTrue(ShadeWindows.listed(listOf(systemUi(7, landscape)), landscape))
        assertFalse(ShadeWindows.listed(listOf(systemUi(8, IntRect(0, 0, 2400, 132))), landscape))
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

    private fun systemUi(id: Int, bounds: IntRect, active: Boolean = true) =
        FakeWindow(FakeNode(packageName = ShadeWindows.SYSTEM_UI), id = id, kind = WindowKind.SYSTEM, bounds = bounds, active = active, focused = active)
}
