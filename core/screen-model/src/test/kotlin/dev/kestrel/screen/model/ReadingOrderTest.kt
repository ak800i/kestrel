package dev.kestrel.screen.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Re-checks of the seventh and eighth safety fixes, F4 and G4: the one reading order of boxes, and wrapped paragraphs. */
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

    // Re-check of the eighth safety fix, G4: a line's band is the union of its boxes, so a smaller box at the top of a
    // line never splits a jittered card that the boxes after it show.
    @Test
    fun aSmallerBoxAtTheTopOfALineKeepsTheJitteredBoxesAfterItOnTheLine() {
        val boxes = listOf(
            "VISA" to IntRect(950, 1090, 1040, 1150),
            "10005" to IntRect(720, 1100, 900, 1200),
            "822463" to IntRect(320, 1101, 700, 1201),
            "3782" to IntRect(40, 1103, 300, 1203),
        )

        assertEquals(listOf(listOf("3782", "822463", "10005", "VISA")), ReadingOrder.lines(boxes) { it.second }.map { line -> line.map { it.first } })
    }

    // Re-check of the eighth safety fix, G4: a tall box never pulls the rows beside it into its line, so each row's
    // "Delete" follows that row's title.
    @Test
    fun aTallBoxBesideRowsLeavesTheRowsTheirOwnLines() {
        val rows = listOf("Plans", "Groceries", "Trip", "Gifts").flatMapIndexed { row, title ->
            val top = 300 + row * 100
            listOf(title to IntRect(200, top, 600, top + 60), "Delete" to IntRect(800, top, 1000, top + 60))
        }
        val tall = "7" to IntRect(20, 290, 160, 690)

        val order = ReadingOrder.of(rows + tall) { it.second }.map { it.first }

        assertEquals(listOf("7", "Plans", "Delete", "Groceries", "Delete", "Trip", "Delete", "Gifts", "Delete"), order)
    }

    // Re-check of the eighth safety fix, G2: the next box of a wrapped paragraph continues the box before it; a box beside
    // it, a row far below it or a box of another size does not.
    @Test
    fun theNextLineOfAWrappedParagraphContinuesTheLineBeforeIt() {
        val first = IntRect(40, 1100, 1000, 1150)

        assertTrue(ReadingOrder.continues(first, IntRect(40, 1160, 700, 1210)))
        assertFalse(ReadingOrder.continues(first, IntRect(400, 1102, 700, 1152)))
        assertFalse(ReadingOrder.continues(first, IntRect(40, 1300, 700, 1350)))
        assertFalse(ReadingOrder.continues(first, IntRect(40, 1160, 700, 1260)))
        assertFalse(ReadingOrder.continues(first, IntRect(300, 1160, 700, 1210)))
    }
}
