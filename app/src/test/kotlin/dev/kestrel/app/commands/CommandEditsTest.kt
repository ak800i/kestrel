package dev.kestrel.app.commands

import dev.kestrel.commands.edit.EditHistory
import dev.kestrel.commands.edit.TextState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What one command records in the history: its verified edits alone (design spec, section 9.7). */
class CommandEditsTest {
    private fun state(text: String) = TextState(text, text.length, text.length)

    // A dictation of "alpha", a new line and "bravo".
    @Test
    fun aDictationIsRecordedUpToItsLastVerifiedPart() {
        val edits = CommandEdits(state(""))
        assertNull(edits.toRecord(state("")))
        edits.verified("Alpha")
        edits.verified("Alpha\n")
        assertTrue(edits.holds("Alpha\n"))

        assertEquals(state("Alpha\n"), edits.toRecord(state("Alpha\n")))
    }

    // After the first part, the app put its own text into the field, and the next part was refused: "undo" would delete it.
    @Test
    fun aTextThatIsNotTheLastVerifiedOneIsNeitherPlannedOnNorRecorded() {
        val history = EditHistory(clock = { 0 })
        val edits = CommandEdits(state(""))
        edits.verified("Alpha")
        for (now in listOf("Alpha draft", "draft", "")) {
            assertFalse(now, edits.holds(now))
            edits.toRecord(state(now))?.let { history.record("field", state(""), it) }
        }
        assertNull(edits.toRecord(null))
        assertFalse(history.canUndo("field"))
    }

    // An edit that the editor did not verify, as when the app ignored it and changed the text itself.
    @Test
    fun aCommandWithoutAVerifiedEditRecordsNothing() {
        val edits = CommandEdits(state("one"))
        assertFalse(edits.edited)
        assertNull(edits.toRecord(state("draft")))
        assertNull(edits.toRecord(state("one")))
    }
}
