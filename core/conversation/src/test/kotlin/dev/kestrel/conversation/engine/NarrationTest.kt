package dev.kestrel.conversation.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NarrationTest {
    private val narration = Narration()

    @Test
    fun oneStepIsSaidInTenSeconds() {
        assertEquals("Opening Keep", narration.next("Opening Keep", now = 0))
        assertNull(narration.next("Opening the note", now = 4_000))
        assertNull(narration.next("Pasting the copied text", now = 9_999))
        assertEquals("Saving the note in Keep", narration.next("Saving the note in Keep", now = 10_000))
    }

    @Test
    fun theSameWordsAreNotSaidTwiceInARowButAreInTheNextTask() {
        assertEquals("Deleting the old notes", narration.next("Deleting the old notes", now = 0))
        assertNull(narration.next("Deleting the old notes", now = 60_000))

        narration.started()

        assertEquals("Deleting the old notes", narration.next("Deleting the old notes", now = 70_000))
    }
}
