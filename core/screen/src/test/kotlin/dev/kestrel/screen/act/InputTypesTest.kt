package dev.kestrel.screen.act

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which inputs take the Enter key as a line break (design spec, section 9.7; inv-oneui-a71, 4). */
class InputTypesTest {
    @Test
    fun anInputTakesALineBreakWithTheMultiLineFlagOrWithoutAnEditorAction() {
        // Samsung Notes' body on the A71: text with capital sentences, IME_ACTION_NONE and IME_FLAG_NO_EXTRACT_UI.
        assertTrue(InputTypes.multiLine(0x4001, 0x10000001))
        assertTrue(InputTypes.multiLine(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, EditorInfo.IME_ACTION_DONE))
        assertFalse(InputTypes.multiLine(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_DONE))
        assertFalse(InputTypes.multiLine(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_UNSPECIFIED))
        assertFalse(InputTypes.multiLine(InputType.TYPE_CLASS_PHONE, EditorInfo.IME_ACTION_NONE))
        // Only the action "none" makes it multi-line: the line break is typed as text, never with the Enter key.
        assertTrue(InputTypes.breakByAction(0x4001, 0x10000001))
        assertFalse(InputTypes.breakByAction(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, EditorInfo.IME_ACTION_NONE))
        assertFalse(InputTypes.breakByAction(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_DONE))
    }

    @Test
    fun aFieldTakesALineBreakUnlessItsNodeOrItsInputSaysThatItHasOneLine() {
        val oneLine = InputType.TYPE_CLASS_TEXT
        val lines = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        assertTrue(InputTypes.takesLineBreaks(nodeMultiLine = true, oneLine, oneLine, EditorInfo.IME_ACTION_SEARCH))
        assertFalse(InputTypes.takesLineBreaks(nodeMultiLine = false, oneLine, null, null))
        assertFalse(InputTypes.takesLineBreaks(nodeMultiLine = false, InputType.TYPE_NULL, oneLine, EditorInfo.IME_ACTION_SEARCH))
        // A Compose field's node says one line also when it has more; its input tells, and without one nothing does.
        assertTrue(InputTypes.takesLineBreaks(nodeMultiLine = false, InputType.TYPE_NULL, lines, EditorInfo.IME_ACTION_UNSPECIFIED))
        assertTrue(InputTypes.takesLineBreaks(nodeMultiLine = false, InputType.TYPE_NULL, null, null))
    }

    // The password field that had the focus before says nothing about the field of the edit: only the node and the input that is
    // bound to that field do.
    @Test
    fun aFieldShowsDotsOrANumberOnlyByItsOwnNodeOrItsOwnInput() {
        val text = InputType.TYPE_CLASS_TEXT
        val secret = text or InputType.TYPE_TEXT_VARIATION_PASSWORD
        assertEquals(Shown.RESULT, InputTypes.shown(nodePassword = false, text, boundType = null))
        assertEquals(Shown.RESULT, InputTypes.shown(nodePassword = false, text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, boundType = text))
        assertEquals(Shown.DOTS, InputTypes.shown(nodePassword = true, secret, boundType = null))
        // "Show password" takes the node's flag, and a Compose node has no type.
        assertEquals(Shown.DOTS, InputTypes.shown(nodePassword = false, text, boundType = secret))
        assertEquals(Shown.NUMBER, InputTypes.shown(nodePassword = false, InputType.TYPE_CLASS_PHONE, boundType = null))
        assertEquals(Shown.NUMBER, InputTypes.shown(nodePassword = false, InputType.TYPE_NULL, boundType = InputType.TYPE_CLASS_PHONE))
    }
}
