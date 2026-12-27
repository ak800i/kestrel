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
        assertTrue(shows("  one two", 5, "\n", Shown.INDENTED, "  one\n\t  two"))
        for (field in listOf("  one two", "  one\n- two", "draft", "  one\n")) assertFalse(field, shows("  one two", 5, "\n", Shown.INDENTED, field))
        assertTrue(shows("one two", 3, "", Shown.PASTED, "one and two"))
        for (field in listOf("one two", "draft", "one and", "and two")) assertFalse(field, shows("one two", 3, "", Shown.PASTED, field))
    }
}
