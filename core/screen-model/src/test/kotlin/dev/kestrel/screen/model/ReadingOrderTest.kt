package dev.kestrel.screen.model

import org.junit.Assert.assertEquals
import org.junit.Test

/** Re-check of the seventh safety fix, F4: boxes form visual lines by vertical overlap, read from left to right. */
class ReadingOrderTest {
    @Test
    fun boxesOfOneLineAreReadLeftToRightAlsoWhenTheirTopsDiffer() {
        val boxes = listOf(
            "10005" to IntRect(720, 1099, 900, 1199),
            "822463" to IntRect(320, 1100, 700, 1200),
            "3782" to IntRect(40, 1103, 300, 1203),
            "Valid" to IntRect(40, 1300, 300, 1400),
            // Overlaps the first line by less than half of its height: a line of its own.
            "Name" to IntRect(400, 1160, 700, 1290),
        )

        assertEquals(listOf("3782", "822463", "10005", "Name", "Valid"), ReadingOrder.of(boxes) { it.second }.map { it.first })
    }
}
