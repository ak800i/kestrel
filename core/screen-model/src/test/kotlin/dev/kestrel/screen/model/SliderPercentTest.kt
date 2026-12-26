package dev.kestrel.screen.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A slider's percent and when it counts as the percent asked for (design D19 of sub-project 6). */
class SliderPercentTest {
    @Test
    fun aPercentIsAWholeShareOfTheRange() {
        assertEquals(30, SliderPercent.of(0f, 100f, 30f))
        assertEquals(50, SliderPercent.of(0f, 1f, 0.5f))
        assertEquals(80, SliderPercent.of(0f, 65535f, 52428f))
        assertEquals(100, SliderPercent.of(0f, 10f, 12f))
        assertNull(SliderPercent.of(5f, 5f, 5f))
    }

    // Plan 9B, A85: the brightness slider (0 to 65,535) showed 100 % below its maximum, and the completion check and its
    // audit accepted the maximum. Only an end itself shows as 0 or 100 %, and only an end counts as an end asked for.
    @Test
    fun onlyAnEndShowsAsAnEndAndCountsAsOne() {
        assertEquals(99, SliderPercent.of(0f, 65535f, 65300f))
        assertEquals(1, SliderPercent.of(0f, 65535f, 300f))
        assertEquals(100, SliderPercent.of(0f, 65535f, 65535f))
        assertEquals(0, SliderPercent.of(0f, 65535f, 0f))
        assertFalse(SliderPercent.holds(99, 100))
        assertFalse(SliderPercent.holds(1, 0))
        assertTrue(SliderPercent.holds(100, 100))
        assertTrue(SliderPercent.holds(0, 0))
        assertTrue(SliderPercent.holds(32, 30))
        assertTrue(SliderPercent.holds(98, 99))
        assertFalse(SliderPercent.holds(33, 30))
    }
}
