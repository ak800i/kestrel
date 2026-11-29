package dev.kestrel.agent.loop

import dev.kestrel.agent.Screens
import dev.kestrel.agent.testing.ScreenBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Review of plan 6C Task 1, I2: Cc and Bcc open by the safety check's own rule for a recipient field, folded. */
class EmailCopiesTest {
    private fun compose(to: String, copy: String?) = ScreenBuilder.screen(Screens.MAIL, "Gmail") {
        icon("Send", 100, viewId = "send", left = 900, right = 1040)
        field(to, "ana@example.com", 300)
        icon("Show Cc/Bcc", 300, viewId = "add_cc_bcc", left = 900, right = 1040)
        if (copy != null) field(copy, "", 420)
        field("Subject", "Late", 700, viewId = "subject")
    }

    @Test
    fun aToFieldWhoseHintHoldsAMarkOrAHiddenCharacterOpensTheCopies() {
        for (to in listOf("T\u02C6o", "T\u200Bo", "To")) {
            assertEquals(to, "Show Cc/Bcc", EmailCopies.expand(compose(to, null))?.expect?.label)
        }
    }

    @Test
    fun aCopyFieldWhoseHintHoldsAMarkIsShownAlready() {
        for (copy in listOf("C\u02C6c", "B\u2060cc")) assertNull(copy, EmailCopies.expand(compose("To", copy)))
        assertEquals("Show Cc/Bcc", EmailCopies.expand(compose("To", "Notes"))?.expect?.label)
    }
}
