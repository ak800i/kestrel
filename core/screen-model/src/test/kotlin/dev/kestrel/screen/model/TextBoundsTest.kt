package dev.kestrel.screen.model

import org.junit.Assert.assertEquals
import org.junit.Test

/** Re-check of the twelfth safety fix, F1: the text boxes that could change the gap rule's answer. */
class TextBoundsTest {
    private fun element(text: String, left: Int, top: Int, window: Int = 1, editable: Boolean = false) =
        ScreenElement(key = "$window|$text|$left|$top", windowId = window, text = text, bounds = IntRect(left, top, left + 200, top + 100), editable = editable)

    @Test
    fun onlyDigitGroupsWhoseViewsStandNextToEachOtherOnOneVisualLineAreCandidates() {
        val elements = listOf(
            // Touching views on one line: candidates, in reading order.
            element("2024", 200, 0), element("2023", 0, 0),
            // Far apart on one line, above each other, beside a word, or in another window: none.
            element("2025", 0, 300), element("2026", 600, 300),
            element("2027", 0, 600), element("2028", 0, 700),
            element("Likes", 0, 900), element("123", 200, 900),
            element("2029", 0, 1200, window = 1), element("2030", 200, 1200, window = 2),
            element("12", 0, 1500), element("34", 200, 1500),
            // Fields side by side: their own boxes count, so none is asked for its text's box (plan 6C's whole-plan
            // review, Minor 1).
            element("4111", 0, 1800, editable = true), element("1111", 200, 1800, editable = true),
        )

        assertEquals(listOf(1, 0), TextBounds.candidates(elements))
    }
}
