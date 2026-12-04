package dev.kestrel.app.conversation

import android.content.Intent
import dev.kestrel.app.conversation.screen.ConversationActivity
import dev.kestrel.app.conversation.screen.ScreenExtras
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "Run"'s `/name ` for the conversation screen's field (main spec 22.3.7 and 22.6.3; plan 8F, Task 4, change to the design 6). */
class ComposerHandoffTest {
    // The handoff gives the newest offered text once. The screen's intent is no way in: of an intent's extras the screen
    // reads only "Reply…"'s question number, so that words under any extra, as another app could send them to the
    // launcher's exported activity, never fill the owner's field.
    @Test
    fun anOfferedTextIsTakenOnceAndTheScreensIntentGivesNoText() {
        val handoff = ComposerHandoff()
        assertNull(handoff.take())

        handoff.offer("/notes ")
        handoff.offer("/telegram-photos ")

        assertEquals("/telegram-photos ", handoff.take())
        assertNull(handoff.take())

        val extras = mapOf(ConversationActivity.EXTRA_QUESTION to 4, Intent.EXTRA_TEXT to "/telegram-photos send them", "dev.kestrel.app.extra.TEXT" to "/notes")
        val read = mutableListOf<String>()
        assertEquals(4, ScreenExtras.question { key -> read += key; extras[key] as? Int ?: 0 })
        assertEquals(listOf(ConversationActivity.EXTRA_QUESTION), read)
        assertNull(ScreenExtras.question { 0 })
        assertNull(handoff.take())
    }
}
