package dev.kestrel.screen.act

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one result that an edit plans, and what a field may show of it (design spec, section 9.7). */
class FieldEditTest {
    @Test
    fun aRangeIsPlannedOnlyOnTheTextThatItWasComputedOn() {
        fun all(now: String, held: String, shown: Shown = Shown.RESULT) = FieldEdit.replacing(now, held, 0, held.length, "tea", shown = shown)?.result
        assertNull(all("draft", held = ""))
        assertEquals("tea", all("draft", held = "draft"))
        // A web editor turns a space into a no-break space, and a password shows only as many dots.
        assertEquals("tea", all("green\u00A0tea", held = "green tea"))
        assertNull(all("green  tea", held = "green tea"))
        assertEquals("tea", all("••••", held = "abcd", Shown.DOTS))
        assertNull(all("•••", held = "abcd", Shown.DOTS))
    }

    @Test
    fun anAddedOrWholeTextIsPlannedOnlyOnTheSnapshotsValue() {
        fun results(now: String, held: String) = listOf(
            FieldEdit.adding(now, held, "!", atStart = true)?.result, FieldEdit.adding(now, held, "!", atStart = false)?.result, FieldEdit.whole(now, held, "!")?.result,
        )
        assertEquals(listOf("!", "!", "!"), results(now = "", held = ""))
        // The snapshot's value has its spaces and line breaks tidied, while the edit keeps the field's own characters.
        assertEquals(listOf("!Gate  1 \r\nbags\n", "Gate  1 \r\nbags\n!", "!"), results(now = "Gate  1 \r\nbags\n", held = "Gate 1\nbags\n"))
        for ((now, held) in listOf("Gate 1" to "", "Gate 12" to "Gate 1", "" to "Gate 1")) assertEquals(listOf(null, null, null), results(now, held))
    }

    @Test
    fun aFieldMayShowOnlyWhatItsKindIsKnownToChange() {
        fun shows(before: String, at: Int, text: String, shown: Shown, field: String) = FieldEdit(before, at, at, text, 0, 0, shown).matches(field)
        assertTrue(shows("Gate 1", 6, " or 2", Shown.RESULT, "Gate 1 or\u00A02"))
        assertFalse(shows("Gate 1", 6, " or 2", Shown.RESULT, "Gate 1 or 2 "))
        assertTrue(shows("+44", 3, "79", Shown.NUMBER, "+44 79"))
        assertFalse(shows("+44", 3, "79", Shown.NUMBER, "+44 791"))
        assertTrue(shows("••", 2, "ab", Shown.DOTS, "••••"))
        assertFalse(shows("••", 2, "ab", Shown.DOTS, "•••"))
        assertTrue(shows("  one two", 5, "\n", Shown.NEW_LINE, "  one\n\t  two"))
        for (field in listOf("  one two", "  one\n- two", "draft", "  one\n")) assertFalse(field, shows("  one two", 5, "\n", Shown.NEW_LINE, field))
        assertTrue(shows("  one two", 5, "\n", Shown.NEW_LINE, "  one\n  two"))
        assertTrue(shows("one two", 3, "", Shown.PASTED, "one and two"))
        assertFalse(FieldEdit("one two", 4, 7, "", 4, 4, Shown.PASTED).matches("one two"))
        for (field in listOf("one two", "draft", "one and", "and two")) assertFalse(field, shows("one two", 3, "", Shown.PASTED, field))
    }

    // Enter after [line], where the field then shows [added] at the start of the new line.
    private fun continues(line: String, added: String): Boolean =
        FieldEdit("Shopping\n$line", 9 + line.length, 9 + line.length, "\n", 0, 0, Shown.NEW_LINE).matches("Shopping\n$line\n$added")

    // Editors such as Samsung Notes, Keep and those of web pages continue a list at Enter.
    @Test
    fun aNewLineMayContinueTheListOfTheLineBefore() {
        val continued = listOf(
            "- milk" to "- ", "* milk" to "* ", "\u2022 milk" to "\u2022 ", "  - milk" to "  - ", "\t\u2022\u00A0milk" to "\t\u2022\u00A0",
            "2. milk" to "3. ", "2) milk" to "3) ", "9. milk" to "10. ", " 1. milk" to " 1. ", "- milk" to "", "2. milk" to "   ",
        )
        for ((line, added) in continued) assertTrue("$line, $added", continues(line, added))
    }

    @Test
    fun aNewLineWithAnyOtherTextIsNoNewLine() {
        val others = listOf(
            "- milk" to "- bread", "- milk" to "draft", "2. milk" to "3. bread", "2. milk" to "12", "2. milk" to "7. ", "2. milk" to "3) ",
            "- milk" to "* ", "- milk" to "1. ", "- milk" to "- - ", "milk" to "- ", "milk" to "1. ", "-5 degrees" to "-", "2.5 litres" to "3.", "- milk" to "- \n",
        )
        for ((line, added) in others) assertFalse("$line, $added", continues(line, added))
    }
}
