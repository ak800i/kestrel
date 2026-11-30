package dev.kestrel.app.commands

import dev.kestrel.app.orchestrator.InputFocus
import dev.kestrel.safety.SensitiveKind
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.model.WindowSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** What has the focus, from a snapshot (design spec, sections 9.7, 13.5 and 22.7.2), as the Orchestrator reads it per event. */
class FocusReadingTest {
    private val app = WindowSummary(1, WindowKind.APPLICATION, "com.example.mail", bounds = IntRect(0, 0, 1080, 2000), active = true, focused = true)
    private val keyboard = WindowSummary(2, WindowKind.INPUT_METHOD, "com.example.keyboard", bounds = IntRect(0, 1200, 1080, 2000), layer = 1)

    private fun element(key: String, editable: Boolean = true, focused: Boolean = false, hint: String? = null, password: Boolean = false, dataSensitive: Boolean = false, enabled: Boolean = true) =
        ScreenElement(
            key = key, windowId = 1, packageName = "com.example.mail", bounds = IntRect(0, 100, 1080, 200), editable = editable,
            enabled = enabled, focused = focused, hint = hint, password = password, dataSensitive = dataSensitive,
        )

    private fun snapshot(vararg elements: ScreenElement, keyboardShows: Boolean = false) =
        ScreenSnapshot(0, listOfNotNull(app, keyboard.takeIf { keyboardShows }), elements.toList())

    private fun read(snapshot: ScreenSnapshot, editing: EditingState = EditingState(), typingPassword: Boolean = false) =
        FocusReading.of(snapshot, editing) { typingPassword }

    @Test
    fun aFocusedFieldOfEachSensitiveKindIsPrivateInputWithOrWithoutTheKeyboard() {
        assertEquals(SensitiveKind.PASSWORD, read(snapshot(element("p", focused = true, password = true))).privateInput)
        assertEquals(SensitiveKind.PASSWORD, read(snapshot(element("p", focused = true)), typingPassword = true).privateInput)
        assertEquals(SensitiveKind.CREDENTIAL, read(snapshot(element("c", focused = true, hint = "Card number"), keyboardShows = true)).privateInput)
        assertEquals(SensitiveKind.DATA_SENSITIVE, read(snapshot(element("d", focused = true, dataSensitive = true))).privateInput)
        assertEquals(SensitiveKind.DATA_SENSITIVE, read(snapshot(element("v", editable = false, focused = true, dataSensitive = true))).privateInput)
        // A focused element that is no text field that dictation types into is read by the same one definition.
        assertEquals(SensitiveKind.PASSWORD, read(snapshot(element("x", focused = true, password = true, enabled = false))).privateInput)
        assertEquals(SensitiveKind.CREDENTIAL, read(snapshot(element("y", focused = true, hint = "PIN", enabled = false))).privateInput)
        // A sensitive field without the focus is no private input.
        assertEquals(null, read(snapshot(element("p", password = true), element("m", focused = true, hint = "Message"))).privateInput)
    }

    @Test
    fun dictationTypingAndTheAppInFrontAreRead() {
        val focused = read(snapshot(element("m", focused = true, hint = "Message"), keyboardShows = true))
        assertEquals(InputFocus(privateInput = null, dictating = true, typing = true, front = "com.example.mail"), focused)

        val stopped = EditingState().apply { stop(element("m", focused = true, hint = "Message")) }
        val hidden = read(snapshot(element("m", focused = true, hint = "Message")), editing = stopped)
        assertEquals(InputFocus(dictating = false, typing = false, front = "com.example.mail"), hidden)

        assertEquals(InputFocus(front = "com.example.mail"), read(snapshot(element("b", editable = false))))
    }

    @Test
    fun theTextFormNamesNoApp() {
        assertFalse(read(snapshot()).toString().contains("example"))
    }
}
