package dev.kestrel.app.commands

import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.model.WindowSummary
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The number that a phone app's Call and delete keys act on, read last and right before each press (design spec, section 8.7). */
class DialPadTest {
    private val screen = IntRect(0, 0, 1080, 2400)

    private fun field(id: String, phone: Boolean = false, editable: Boolean = true, window: Int = 1) = ScreenElement(
        key = "$id$window", windowId = window, packageName = DIALER, viewId = "$DIALER:id/$id", editable = editable, phone = phone, bounds = screen,
    )

    private fun pad(vararg fields: ScreenElement): DialPad? {
        val windows = fields.map { it.windowId }.distinct().map { WindowSummary(it, WindowKind.APPLICATION, packageName = DIALER, bounds = screen) }
        return DialPad.of(ScreenSnapshot(0, windows, fields.toList()), DIALER)
    }

    /**
     * A phone app with a dial pad's [number] and a search field's [search], null for a field that Kestrel cannot read, and what
     * Kestrel [did]. [beforeRead] runs before each read, with the field's name and the number of the read.
     */
    private inner class PhoneApp(
        var number: String?,
        var search: String? = "",
        val takesText: Boolean = false,
        val longPress: PhoneApp.() -> Boolean = { false },
        val press: PhoneApp.() -> Boolean = { true.also { this.number = this.number?.dropLast(1) } },
        val ready: PhoneApp.() -> Boolean = { true },
        val beforeRead: PhoneApp.(String, Int) -> Unit = { _, _ -> },
    ) {
        val did = mutableListOf<String>()
        var reads = 0

        // Other fields come before and after the number's on the screen, which must not decide the order of the reads.
        val pad = pad(field("search_box"), field("digits"), field("name"))!!

        private fun read(field: ScreenElement): String? {
            val name = field.viewId!!.substringAfter(":id/")
            beforeRead(name, ++reads)
            return when (name) {
                "digits" -> number
                "search_box" -> search
                else -> "Ana"
            }
        }

        suspend fun call(digits: String, taken: Boolean = true) = pad.press(digits, read = ::read, ready = { ready() }) {
            did += "call $number"
            taken
        }

        suspend fun empty(digits: String) = pad.empty(
            digits,
            read = ::read,
            clear = { takesText.also { if (it) number = "" } },
            ready = { ready() },
            longDelete = {
                did += "long"
                longPress()
            },
            delete = {
                did += "delete"
                press()
            },
        )
    }

    @Test
    fun theNumberFieldIsTheOneThatIsIdentifiedWithoutDoubt() {
        assertEquals("digits1", pad(field("search_box", phone = true), field("digits", editable = false))?.field?.key)
        // An app without the ID `digits`: only a field that takes a phone number, and only one.
        assertEquals("number1", pad(field("search_box"), field("number", phone = true))?.field?.key)
        assertNull("no phone number field", pad(field("search_box")))
        assertNull("two phone number fields", pad(field("number", phone = true), field("search_box", phone = true)))
        assertNull("two dial pads", pad(field("digits"), field("digits", window = 2)))
        assertNull("no field", pad())
    }

    private fun button(id: String, name: String?, window: Int = 1, enabled: Boolean = true) =
        field(id, editable = false, window = window).copy(contentDescription = name, label = name, clickable = true, enabled = enabled)

    private fun callButton(vararg elements: ScreenElement): Any = when (val button = DialPad.callButton(ScreenSnapshot(0, emptyList(), elements.toList()), DIALER)) {
        is CallButton.One -> button.element.key
        else -> button
    }

    @Test
    fun callIsTheOnlySuchButtonInTheWindowOfTheNumber() {
        val digits = field("digits")
        val row = button("history_call", "Call")
        for (name in listOf("Call", "dial", "Voice call")) assertEquals("dial1", callButton(digits, button("dial", name)))
        // A row of the call history calls someone else, whichever comes first.
        assertEquals(CallButton.Several, callButton(digits, row, button("dial", "Call")))
        assertEquals(CallButton.Several, callButton(button("dial", "Dial"), digits, row))
        assertEquals("a row in another window", "dial1", callButton(button("history_call", "Call", window = 2), digits, button("dial", "Call")))
        // A disabled button still counts, so a row is never left as the only one.
        assertEquals("a disabled button", CallButton.Several, callButton(digits, button("dial", "Call", enabled = false), row))
        assertEquals("only a disabled button", CallButton.None, callButton(digits, button("dial", "Call", enabled = false)))
        assertEquals("Google's disabled", CallButton.None, callButton(row, digits, button("dialpad_voice_call_button", "dial", enabled = false)))
        assertEquals("Google's by its ID", "dialpad_voice_call_button1", callButton(row, digits, button("dialpad_voice_call_button", "dial")))
        assertEquals("only another window has one", CallButton.None, callButton(digits, button("history_call", "Call", window = 2)))
        assertEquals("only Google's of another window", CallButton.None, callButton(digits, button("dialpad_voice_call_button", "dial", window = 2)))
        assertEquals("no dial pad", CallButton.None, callButton(field("search_box"), row))
    }

    @Test
    fun callIsPressedOnlyWhileTheNumberFieldShowsExactlyTheAnnouncedNumber() = runTest {
        for (shown in listOf("064 123 4567", "064-123-4567")) assertNull(PhoneApp(shown).call("0641234567"))
        assertNull(PhoneApp("+381 64 123 4567").call("+381641234567"))
        assertNull(PhoneApp("\u0661\u0661\u0662").call("112"))
        // Exactly the announced number: its "+", "*", "#", pause and wait count, not only its digits.
        for (text in listOf("064 123 4568", "*064 123 4567#", "064 123 4567,112", "+064 123 4567", "abc")) {
            assertEquals(text, Pressed.OTHER_NUMBER, PhoneApp(text).call("0641234567"))
        }
        for (text in listOf(null, "", " ")) assertEquals(Pressed.REFUSED, PhoneApp(text).call("0641234567"))
        assertEquals("the search field alone shows it", Pressed.OTHER_NUMBER, PhoneApp("54321", search = "12345").call("12345"))
        assertEquals("the search field shows another", Pressed.OTHER_NUMBER, PhoneApp("12345", search = "54321").call("12345"))
        assertEquals("the search field cannot be read", Pressed.REFUSED, PhoneApp("12345", search = null).call("12345"))
        assertNull("a name in the search field", PhoneApp("12345", search = "Ana").call("12345"))
        assertEquals("the button cannot be pressed", Pressed.REFUSED, PhoneApp("12345", ready = { false }).call("12345"))
        assertEquals("the button refused", Pressed.REFUSED, PhoneApp("12345").call("12345", taken = false))
    }

    // Each read and the question to the button can wait for 5 s, and the number can change in each of them.
    @Test
    fun callIsNeverPressedForANumberThatChangedDuringAnyReadBeforeIt() = runTest {
        for (atRead in 1..6) {
            val app = PhoneApp("12345", beforeRead = { _, read -> if (read == atRead) number = "54321" })
            assertEquals("read $atRead", Pressed.OTHER_NUMBER, app.call("12345"))
            assertEquals("read $atRead", emptyList<String>(), app.did)
        }
        val asked = PhoneApp("12345", ready = { true.also { number = "54321" } })
        assertEquals(Pressed.OTHER_NUMBER, asked.call("12345"))
        assertEquals(emptyList<String>(), asked.did)
    }

    @Test
    fun aFieldThatShowsTheNumberIsEmptiedByItsOwnActionElseByTheDeleteKey() = runTest {
        val text = PhoneApp("064 123 4567", takesText = true)
        assertTrue(text.empty("0641234567"))
        assertEquals("" to emptyList<String>(), text.number to text.did)
        val long = PhoneApp("112", longPress = { true.also { number = "" } })
        assertTrue(long.empty("112"))
        assertEquals("" to listOf("long"), long.number to long.did)
        // The phone app removes a separator with its own press, and may take the long press for a short one.
        val keys = PhoneApp("11-2", longPress = { true.also { number = "11-" } })
        assertTrue(keys.empty("112"))
        assertEquals("" to listOf("long", "delete", "delete", "delete"), keys.number to keys.did)
        val plus = PhoneApp("+381")
        assertTrue(plus.empty("+381"))
        assertEquals("", plus.number)
        // Another number, an empty field and one that Kestrel cannot read stay as they are.
        for (number in listOf("064 123 4568", "+064 123 4567", "", null)) {
            val other = PhoneApp(number, takesText = true)
            assertEquals("$number", number != null, other.empty("0641234567"))
            assertEquals("$number", number to emptyList<String>(), other.number to other.did)
        }
    }

    // The search field shows the number of the DIAL, and the dial pad another one: the delete key acts on the dial pad.
    @Test
    fun theDeleteKeyNeverActsForANumberThatOnlyAnotherFieldShows() = runTest {
        val app = PhoneApp("54321", search = "12345", takesText = true, longPress = { true.also { number = "" } })
        assertTrue(app.empty("12345"))
        assertEquals("54321" to emptyList<String>(), app.number to app.did)
    }

    @Test
    fun theDeleteKeyIsPressedOnlyWhileEachChangeIsKestrelsOwn() = runTest {
        // What happens before the first read after a step (each look reads three fields, the dial pad last), and what was pressed.
        fun app(look: Int, change: PhoneApp.() -> Unit, longPress: PhoneApp.() -> Boolean = { false }) =
            PhoneApp("12345", longPress = longPress, beforeRead = { _, read -> if (read == look * 3 + 1) change() })
        val cases = listOf(
            Triple("shortened before the first press", app(1, { number = "123" }), emptyList()),
            Triple("unread before the first press", app(1, { number = null }), emptyList()),
            Triple("the search field changed", app(1, { search = "1" }), emptyList()),
            Triple("the search field cannot be read", app(1, { search = null }), emptyList()),
            Triple("shortened after a long press that was refused", app(2, { number = "123" }), listOf("long")),
            Triple("another number after an accepted long press", app(2, { number = "923" }, { true }), listOf("long")),
            Triple("unread after the long press", app(2, { number = null }), listOf("long")),
            Triple("two digits gone after one press", app(3, { number = "123" }), listOf("long", "delete")),
            Triple("another number after a press", app(3, { number = "9234" }), listOf("long", "delete")),
            Triple("the search field changed after a press", app(3, { search = "1" }), listOf("long", "delete")),
        )
        for ((name, app, did) in cases) {
            app.empty("12345")
            assertEquals(name, did, app.did)
        }
        val unread = PhoneApp("12345", search = null)
        assertFalse(unread.empty("12345"))
        assertEquals("the search field could not be read at the start", emptyList<String>(), unread.did)
        val refused = PhoneApp("12345", press = { false })
        assertFalse(refused.empty("12345"))
        assertEquals("a refused press ends it", listOf("long", "delete"), refused.did)
        val asked = PhoneApp("12345", ready = { false })
        asked.empty("12345")
        assertEquals("the key cannot be pressed", emptyList<String>(), asked.did)
    }

    // The field shows the effect of a press later: two digits then go at once, by two presses of Kestrel's.
    @Test
    fun aLateEffectOfKestrelsOwnPressesIsExplained() = runTest {
        var presses = 0
        val app = PhoneApp("12345", press = { true.also { if (++presses % 2 == 0) number = number?.dropLast(2) } })
        assertTrue(app.empty("12345"))
        assertEquals("" to 6, app.number to presses)
    }

    @Test
    fun aStoppedCommandPressesNothing() = runTest {
        suspend fun stoppedAt(read: Int, run: suspend PhoneApp.() -> Unit): List<String> {
            var job: Job? = null
            val app = PhoneApp("12345", longPress = { true }, beforeRead = { _, now -> if (now == read) job!!.cancel() })
            launch {
                job = coroutineContext.job
                app.run()
            }.join()
            return app.did
        }
        for (read in 1..6) assertEquals("Call, read $read", emptyList<String>(), stoppedAt(read) { call("12345") })
        for (read in 4..6) assertEquals("read $read", emptyList<String>(), stoppedAt(read) { empty("12345") })
        for (read in 7..9) assertEquals("read $read", listOf("long"), stoppedAt(read) { empty("12345") })
    }

    private companion object {
        const val DIALER = "com.google.android.dialer"
    }
}
