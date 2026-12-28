package dev.kestrel.app.commands

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.kestrel.app.commands.TextFieldTests.WEB_MILLIS
import dev.kestrel.app.commands.TextFieldTests.awaitLine
import dev.kestrel.app.commands.TextFieldTests.field
import dev.kestrel.app.commands.TextFieldTests.keepClipboard
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.screen.act.ActionMethod
import dev.kestrel.screen.act.ActionResult
import dev.kestrel.screen.act.ClipboardKind
import dev.kestrel.screen.act.TextEditor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Kestrel's text editor in every kind of field (design spec, section 9.7, and prototype P4): `EditText`, the three
 * Compose text fields and the web page's input, textarea and contenteditable. It runs only through
 * scripts\command-test.ps1, like every test of this package; the first rule skips it before the second turns anything on.
 */
@RunWith(AndroidJUnit4::class)
class TextEditorTest {
    @get:Rule(order = 0)
    val only = CommandTests.only

    @get:Rule(order = 1)
    val screen = ScreenServiceRule()

    private val editor: TextEditor get() = screen.session.text

    private val throughInputMethod = ActionResult.Done(ActionMethod.INPUT_METHOD)

    @Test
    fun readGivesAnEmptyFieldWithoutItsHintAndTheFieldsKind() = runBlocking<Unit> {
        screen.open("EditActivity", "Edit fixture")

        val search = checkNotNull(editor.read(screen.field("text_search").key))
        assertEquals("", search.text)
        assertEquals(0, search.selectionStart)
        assertFalse(search.password)
        assertFalse(search.multiLine)
        assertTrue(checkNotNull(editor.read(screen.field("text_notes").key)).multiLine)
        assertTrue(checkNotNull(editor.read(screen.field("text_password").key)).password)
    }

    // Spec 11.4: the agent leaves a line break out of a field that has one line, so each kind of field must tell.
    @Test
    fun everyKindOfFieldTellsWhetherItTakesALineBreak() = runBlocking<Unit> {
        suspend fun takes(name: String, millis: Long = WEB_MILLIS) = editor.takesLineBreaks(screen.field(name, millis).key) { it.editable }
        screen.open("EditActivity", "Edit fixture")
        assertFalse(takes("text_search"))
        assertTrue(takes("text_notes"))
        screen.open("ComposeEditActivity", "Compose edit fixture")
        assertFalse(takes("compose_search"))
        assertTrue(takes("compose_notes"))
        screen.open("WebEditActivity", "Web edit fixture")
        assertFalse(takes("web_search"))
        assertTrue(takes("web_notes"))
        assertTrue(takes("web_rich"))
    }

    @Test
    fun anEditTextTakesEditsAndSelectionsThroughTheInputMethod() = runBlocking<Unit> {
        screen.open("EditActivity", "Edit fixture")
        val search = screen.field("text_search").key

        assertEquals(throughInputMethod, editor.replace(search, "", 0, 0, "hello world", 11, 11))
        screen.awaitLine("Search: \"hello world\" 11-11")
        // Only the changed range goes in, and the selection afterwards is Kestrel's.
        assertEquals(throughInputMethod, editor.replace(search, "hello world", 6, 11, "there", 6, 11))
        screen.awaitLine("Search: \"hello there\" 6-11")
        assertTrue(editor.select(search, "hello there", 0, 5) is ActionResult.Done)
        screen.awaitLine("Search: \"hello there\" 0-5")
        assertEquals("hello there", checkNotNull(editor.read(search)).text)
    }

    @Test
    fun aNewLineNeedsAFieldWithMoreLinesAndSubmitUsesTheFieldsAction() = runBlocking<Unit> {
        screen.open("EditActivity", "Edit fixture")
        val search = screen.field("text_search").key
        val notes = screen.field("text_notes").key

        assertEquals(TextEditor.ONE_LINE, editor.newLine(search, ""))
        editor.replace(notes, "", 0, 0, "first", 5, 5)
        // The notes field has the focus, and its input has no search action.
        assertFalse(editor.searches(notes))
        assertFalse(editor.phone(notes))
        assertTrue(editor.phone(screen.field("text_phone").key))
        assertTrue(editor.newLine(notes, "first") is ActionResult.Done)
        editor.replace(notes, "first\n", 6, 6, "second", 12, 12)
        screen.awaitLine("Notes: \"first\\nsecond\" 12-12")
        assertEquals(TextEditor.NO_ACTION, editor.submit(notes, "first\nsecond"))

        editor.replace(search, "", 0, 0, "kestrel", 7, 7)
        assertTrue(editor.searches(search))
        assertTrue(editor.submit(search, "kestrel") is ActionResult.Done)
        // The app's listener gets the search action (3), not the action 0 that the IME-enter action sends (P4).
        screen.awaitLine("Action 3: \"kestrel\"")
    }

    @Test
    fun cutCopyAndPasteActOnTheFocusedField() = screen.keepClipboard("other") {
        runBlocking<Unit> {
            screen.open("EditActivity", "Edit fixture")
            val search = screen.field("text_search").key
            val paste = screen.field("text_paste").key
            editor.replace(search, "", 0, 0, "copy me", 7, 7)

            assertEquals(TextEditor.SELECT_FIRST, editor.clipboard(search, "copy me", ClipboardKind.COPY))
            editor.select(search, "copy me", 0, 4)
            assertTrue(editor.clipboard(search, "copy me", ClipboardKind.COPY) is ActionResult.Done)
            assertTrue(editor.clipboard(paste, "", ClipboardKind.PASTE) is ActionResult.Done)
            screen.awaitLine("Paste: \"copy\"")
            // The paste field has the focus now, and cut needs no more.
            editor.select(paste, "copy", 0, 2)
            assertTrue(editor.clipboard(paste, "copy", ClipboardKind.CUT) is ActionResult.Done)
            screen.awaitLine("Paste: \"py\"")
        }
    }

    @Test
    fun aPasswordFieldTypesAndDeletesAtTheCursor() = runBlocking<Unit> {
        screen.open("EditActivity", "Edit fixture")
        val password = screen.field("text_password").key

        assertEquals(throughInputMethod, editor.typeAtCursor(password, "", "abc1"))
        screen.awaitLine("Password: 4 characters")
        assertEquals(throughInputMethod, editor.deleteBeforeCursor(password, "abc1", 1))
        screen.awaitLine("Password: 3 characters")
        val dots = checkNotNull(editor.read(password)).text
        assertTrue(editor.replace(password, dots, 0, dots.length, "", 0, 0) is ActionResult.Done)
        screen.awaitLine("Password: 0 characters")
    }

    @Test
    fun anEditOfATextThatTheAppChangedWhileTheFieldConnectedChangesNothing() = runBlocking<Unit> {
        screen.open("EditActivity", "Edit fixture")
        val draft = screen.field("text_draft").key
        assertEquals("", checkNotNull(editor.read(draft)).text)

        // The app fills in its draft when the field gets the focus, after Kestrel read the field and before its input
        // started. The edit was planned on the empty field, so it would land elsewhere in the draft: Kestrel refuses it,
        // and no fallback writes the text that it read over the draft.
        assertEquals(TextEditor.CHANGED, editor.replace(draft, "", 0, 0, "Hi ", 3, 3))
        screen.awaitLine("Draft: \"Dear team,\" 0-0")
    }

    @Test
    fun losingFocusDuringAnEditLeavesBothFieldsAlone() = runBlocking<Unit> {
        screen.open("EditActivity", "Edit fixture", "--ez switchFocus true")
        val legacy = screen.field("text_legacy").key
        val search = screen.field("text_search").key
        assertTrue(editor.focusField(legacy) { it.editable })

        val result = editor.replace(legacy, "", 0, 0, "typed", 5, 5)
        val other = checkNotNull(editor.read(search))
        assertTrue(other.focused)
        assertEquals("", other.text)
        assertEquals(TextEditor.UNVERIFIED, result)
        assertEquals("", checkNotNull(editor.read(legacy)).text)
    }

    @Test
    fun losingPasswordFocusDuringAnEditNeverTypesInTheSearchField() = runBlocking<Unit> {
        screen.open("EditActivity", "Edit fixture", "--ez switchPasswordFocus true")
        val password = screen.field("text_password").key
        val search = screen.field("text_search").key
        assertTrue(editor.focusField(password) { it.editable })
        assertTrue(checkNotNull(editor.read(password)).password)

        val result = editor.insert(password, false, "abc1", "") { it.editable }
        val other = checkNotNull(editor.read(search))
        assertTrue(other.focused)
        assertFalse(other.password)
        assertEquals("", other.text)
        assertEquals(0, checkNotNull(editor.read(password)).text.length)
        assertEquals(ActionResult.OTHER_TEXT, result)
    }

    @Test
    fun insertingWithOutdatedTextLeavesTheCurrentTextAlone() = runBlocking<Unit> {
        screen.open("EditActivity", "Edit fixture")
        val search = screen.field("text_search").key
        assertEquals(throughInputMethod, editor.replace(search, "", 0, 0, "new", 3, 3))

        for (atStart in listOf(true, false)) {
            assertEquals(ActionResult.HELD_CHANGED, editor.insert(search, atStart, "other", "old") { it.editable })
            assertEquals("new", checkNotNull(editor.read(search)).text)
        }
    }

    @Test
    fun settingWithOutdatedTextLeavesTheCurrentTextAlone() = runBlocking<Unit> {
        screen.open("EditActivity", "Edit fixture")
        val search = screen.field("text_search").key
        assertEquals(throughInputMethod, editor.replace(search, "", 0, 0, "new", 3, 3))

        assertEquals(ActionResult.HELD_CHANGED, editor.setText(search, "other", "old"))
        assertEquals("new", checkNotNull(editor.read(search)).text)
    }

    @Test
    fun replacingWithOutdatedTextLeavesTheCurrentTextAlone() = runBlocking<Unit> {
        screen.open("EditActivity", "Edit fixture")
        val search = screen.field("text_search").key
        assertEquals(throughInputMethod, editor.replace(search, "", 0, 0, "new", 3, 3))

        assertEquals(TextEditor.CHANGED, editor.replace(search, "old", 0, 3, "other", 5, 5))
        assertEquals("new", checkNotNull(editor.read(search)).text)
        screen.awaitLine("Search: \"new\" 3-3")
    }

    @Test
    fun insertingAtEitherEndLeavesADraftRestoredOnFocusAlone() = runBlocking<Unit> {
        for (atStart in listOf(true, false)) {
            screen.open("EditActivity", "Edit fixture")
            val draft = screen.field("text_draft").key
            val held = checkNotNull(editor.read(draft)).text
            assertEquals("", held)

            val result = editor.insert(draft, atStart, "Hi ", held) { it.editable }
            assertEquals("atStart=$atStart", ActionResult.HELD_CHANGED, result)
            screen.awaitLine("Draft: \"Dear team,\" 0-0")
            assertEquals("Dear team,", checkNotNull(editor.read(draft)).text)
        }
    }

    @Test
    fun aFieldThatIgnoresTheInputMethodTakesTheWholeTextThroughSetText() = runBlocking<Unit> {
        screen.open("EditActivity", "Edit fixture")
        val legacy = screen.field("text_legacy").key

        assertEquals(ActionResult.Done(ActionMethod.ACTION), editor.replace(legacy, "", 0, 0, "typed", 5, 5))
        screen.awaitLine("Legacy: \"typed\" 5-5")
        assertEquals(ActionResult.Done(ActionMethod.ACTION), editor.replace(legacy, "typed", 0, 5, "Typed", 1, 1))
        screen.awaitLine("Legacy: \"Typed\" 1-1")
    }

    @Test
    fun theSetTextFallbackNeverWritesOverATextThatTheFieldChanged() = runBlocking<Unit> {
        screen.open("EditActivity", "Edit fixture")
        val capitals = screen.field("text_capitals").key

        // The field takes the input method's text in capitals, so it never shows what Kestrel expects. It no longer shows
        // the text from before the edit either, so the set-text fallback leaves the field's own text.
        assertEquals(TextEditor.UNVERIFIED, editor.replace(capitals, "", 0, 0, "typed", 5, 5))
        screen.awaitLine("Capitals: \"TYPED\" 5-5")
    }

    @Test
    fun composeFieldsTakeEditsAndTheInputTellsWhichHasMoreLines() = runBlocking<Unit> {
        screen.open("ComposeEditActivity", "Compose edit fixture")
        val search = screen.field("compose_search").key
        val notes = screen.field("compose_notes").key
        val state = screen.field("compose_state").key

        assertEquals(throughInputMethod, editor.replace(notes, "", 0, 0, "one two", 7, 7))
        screen.awaitLine("Compose notes: \"one two\" 7-7")
        // Compose's node says one line for every field; the input that the app started knows better.
        assertTrue(checkNotNull(editor.read(notes)).multiLine)
        assertTrue(editor.newLine(notes, "one two") is ActionResult.Done)
        screen.awaitLine("Compose notes: \"one two\\n\" 8-8")
        assertTrue(editor.select(notes, "one two\n", 0, 3) is ActionResult.Done)
        screen.awaitLine("Compose notes: \"one two\\n\" 0-3")

        assertEquals(throughInputMethod, editor.replace(state, "", 0, 0, "state", 5, 5))
        screen.awaitLine("Compose state: \"state\" 5-5")
        assertEquals(throughInputMethod, editor.replace(search, "", 0, 0, "tea", 3, 3))
        screen.awaitLine("Compose search: \"tea\"")
        assertFalse(checkNotNull(editor.read(search)).multiLine)
        assertEquals(TextEditor.ONE_LINE, editor.newLine(search, "tea"))
        assertTrue(editor.submit(search, "tea") is ActionResult.Done)
        screen.awaitLine("Searched: \"tea\"")
    }

    @Test
    fun webFieldsTakeEditsSelectionsLinesAndSubmit() = runBlocking<Unit> {
        screen.open("WebEditActivity", "Web edit fixture")
        val search = screen.field("web_search", WEB_MILLIS).key
        val notes = screen.field("web_notes", WEB_MILLIS).key
        val rich = screen.field("web_rich", WEB_MILLIS).key

        assertEquals(throughInputMethod, editor.replace(notes, "", 0, 0, "a", 1, 1))
        assertTrue(editor.newLine(notes, "a") is ActionResult.Done)
        screen.awaitLine("Web notes: \"a\\n\" 2-2")
        assertEquals(throughInputMethod, editor.replace(rich, "", 0, 0, "rich", 4, 4))
        screen.awaitLine("Web rich text: \"rich\"")

        assertEquals(throughInputMethod, editor.replace(search, "", 0, 0, "hello", 5, 5))
        screen.awaitLine("Web search: \"hello\" 5-5")
        assertTrue(editor.select(search, "hello", 0, 2) is ActionResult.Done)
        screen.awaitLine("Web search: \"hello\" 0-2")
        assertTrue(editor.submit(search, "hello") is ActionResult.Done)
        screen.awaitLine("Submitted: \"hello\"")
    }
}
