package dev.kestrel.screen.act

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureTimesTest {
    private var now = 1_000L
    private val times = GestureTimes { now }

    @Test
    fun aGesturesTouchIsKestrelsByWhenItStartedHoweverLateTheWatcherGetsIt() {
        times.started()
        val down = now + 5
        assertTrue("while the gesture runs", times.ranAt(down))
        now += 300
        times.ended(plannedEnd = 1_250L)
        now += 5_000

        assertTrue("a touch of the gesture that reached the watcher late", times.ranAt(down))
        assertTrue(times.ranAt(1_300L + GestureRunner.SETTLE_MILLIS - 1))
        assertFalse("after the gesture and its settle time", times.ranAt(1_300L + GestureRunner.SETTLE_MILLIS))
        assertFalse("before the gesture", times.ranAt(999L))
        assertFalse("now, long after it", times.ranAt(now))
    }

    @Test
    fun theLaterOfTheReportedAndThePlannedEndCounts() {
        times.started()
        now += 50
        times.ended(plannedEnd = 2_000L)

        assertTrue(times.ranAt(2_000L + GestureRunner.SETTLE_MILLIS - 1))
        assertFalse(times.ranAt(2_000L + GestureRunner.SETTLE_MILLIS))
    }
}
