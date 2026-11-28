package dev.kestrel.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Design D13 of sub-project 6: with datamarking, a model reads a screen's text without U+02C6, so the context rules read
 * it the same way, through the fold.
 */
class ContextRulesTest {
    @Test
    fun aNameWithDatamarkingsMarkInsideIsShown() {
        val screen = TestScreen()
        screen.add(100, "Ana Pe\u02C6trović", clickable = false)

        assertTrue(ContextRules.showsName(screen.snapshot(), 1, "Ana Petrović"))
        assertFalse(ContextRules.showsName(screen.snapshot(), 1, "Ana Marković"))
    }

    @Test
    fun aRecipientFieldIsFoundByItsFoldedViewIdOrHint() {
        val screen = TestScreen("com.google.android.gm")
        screen.add(200, null, editable = true, hint = "T\u02C6o")
        screen.add(300, null, id = "b\u02C6cc", editable = true)
        screen.add(400, null, editable = true, hint = "Subject")
        val snapshot = screen.snapshot()

        assertEquals("to", ContextRules.recipientKind(snapshot.elements[0]))
        assertEquals("bcc", ContextRules.recipientKind(snapshot.elements[1]))
        assertEquals(listOf(0, 1), ContextRules.recipientFields(snapshot, 1))
    }
}
