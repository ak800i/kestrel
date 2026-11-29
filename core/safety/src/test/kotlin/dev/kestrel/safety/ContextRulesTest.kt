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
        screen.add(500, null, editable = true, hint = "C\u200Bc")
        screen.add(600, null, editable = false, hint = "To")
        val snapshot = screen.snapshot()

        assertEquals(RecipientField.TO, RecipientField.of(snapshot.elements[0]))
        assertEquals(RecipientField.BCC, RecipientField.of(snapshot.elements[1]))
        assertEquals(RecipientField.CC, RecipientField.of(snapshot.elements[3]))
        assertEquals(null, RecipientField.of(snapshot.elements[4]))
        assertEquals(listOf(0, 1, 3), ContextRules.recipientFields(snapshot, 1))
    }

    // Review of plan 6C Task 1, M3: the credential rule reads a window's view IDs folded, as a model reads them.
    @Test
    fun aBiometricPromptOrAnAutofillPickerIsFoundByItsFoldedViewIds() {
        for (id in listOf("bio\u02C6metric_prompt", "auto\u200Bfill_list")) {
            val screen = TestScreen("com.android.systemui")
            screen.add(100, null, id = id, clickable = false)
            screen.add(300, "Use password")

            assertTrue(id, ContextRules.isCredential(screen.snapshot(), 1, null))
        }
        val plain = TestScreen("com.android.systemui")
        plain.add(100, null, id = "bio_graphy", clickable = false)
        plain.add(300, "Use password")
        assertFalse(ContextRules.isCredential(plain.snapshot(), 1, null))
    }
}
