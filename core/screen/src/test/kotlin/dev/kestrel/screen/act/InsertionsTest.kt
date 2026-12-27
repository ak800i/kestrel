package dev.kestrel.screen.act

import org.junit.Assert.assertEquals
import org.junit.Test

/** Where the agent's added text goes, judged by the text that Kestrel decided on (design spec, section 11.4). */
class InsertionsTest {
    private fun offsets(shown: String, held: String): List<Int?> = listOf(true, false).map { Insertions.offset(shown, held, atStart = it) }

    @Test
    fun aTextGoesBesideTheTextThatTheFieldStillHolds() {
        assertEquals(listOf(0, 0), offsets(shown = "", held = ""))
        assertEquals(listOf(0, 6), offsets(shown = "Gate 1", held = "Gate 1"))
        // The snapshot's value has its spaces and line breaks tidied, while the offset counts the field's own characters.
        assertEquals(listOf(0, 15), offsets(shown = "Gate  1 \r\nbags\n", held = "Gate 1\nbags\n"))
        assertEquals(listOf(0, 2), offsets(shown = "  ", held = ""))
    }

    @Test
    fun aTextThatChangedSinceTheDecisionGetsNothingAtEitherEnd() {
        assertEquals("a draft that came back", listOf(null, null), offsets(shown = "Gate 1", held = ""))
        assertEquals("another text", listOf(null, null), offsets(shown = "Gate 12", held = "Gate 1"))
        assertEquals("an emptied field", listOf(null, null), offsets(shown = "", held = "Gate 1"))
    }
}
