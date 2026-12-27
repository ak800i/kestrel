package dev.kestrel.screen.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BarTimeTest {
    @Test
    fun aLongTextStaysLongEnoughToReadButNotForever() {
        assertEquals(4_200L, BarTime.millis("Done"))
        assertTrue(BarTime.millis("x".repeat(150)) >= 11_000L)
        assertEquals(BarTime.LONGEST_MILLIS, BarTime.millis("x".repeat(300)))
    }
}
