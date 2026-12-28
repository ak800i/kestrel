package dev.kestrel.app.commands

import dev.kestrel.screen.model.ElementAction
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The dial pad that Kestrel's presses act on, and what it checks right before each of them (design spec, section 8.7). */
class DialPadTest {
    private fun field(id: String, phone: Boolean = false, editable: Boolean = true, window: Int = 1) = ScreenElement(
        key = "$id$window", windowId = window, packageName = DIALER, viewId = "$DIALER:id/$id", editable = editable, phone = phone,
        bounds = IntRect(0, 0, 1080, 2400),
    )

    private fun button(id: String, name: String?, window: Int = 1, live: Boolean = true) =
        field(id, editable = false, window = window).copy(contentDescription = name, label = name, clickable = live, enabled = live)

    private class Named(override val element: ScreenElement) : DialPart {
        override fun read() = null
        override fun ready() = false
        override fun click() = false
        override fun longClick() = false
        override suspend fun clear(held: String) = false
    }

    // The keys of the parts, or why there is no dial pad.
    private fun found(vararg elements: ScreenElement): Any = when (val pad = DialPad.of(ScreenSnapshot(0, emptyList(), elements.toList()), DIALER, ::Named)) {
        is DialPad -> listOfNotNull(pad.call, pad.field, pad.deleteKey).map { it.element.key }
        else -> pad
    }

    @Test
    fun theDialPadHasOneFieldForTheNumber() {
        val call = button("dial", "Call")
        assertEquals(listOf("dial1", "digits1"), found(field("search_box", phone = true), field("digits", editable = false), call))
        // An app without the ID `digits`: only a field for phone numbers, and only one, also when it is not editable.
        assertEquals(listOf("dial1", "number1"), found(field("search_box"), field("number", phone = true, editable = false), call))
        assertEquals("no such field", NoPad, found(field("search_box"), call))
        assertEquals("two", NoPad, found(field("number", phone = true), field("search_box", phone = true), call))
        assertEquals("two, one not editable", NoPad, found(field("search_box", phone = true), field("number", phone = true, editable = false), call))
        assertEquals("two windows", NoPad, found(field("digits"), field("digits", window = 2), call))
    }

    @Test
    fun theDialPadHasOneCallButtonInTheWindowOfTheNumber() {
        val digits = field("digits")
        val row = button("history_call", "Call")
        val google = button("dialpad_voice_call_button", "dial")
        for (name in listOf("Call", "dial", "Voice call")) assertEquals(listOf("dial1", "digits1"), found(digits, button("dial", name)))
        // A row of the call history calls someone else, whichever comes first, and also when the dial pad's own is disabled.
        assertEquals(SeveralCallButtons, found(digits, row, button("dial", "Call")))
        assertEquals(SeveralCallButtons, found(button("dial", "Dial"), digits, row))
        assertEquals("a disabled button", SeveralCallButtons, found(digits, button("dial", "Call", live = false), row))
        assertEquals("Google's by its ID", listOf("dialpad_voice_call_button1", "digits1"), found(row, digits, google))
        assertEquals("a row in another window", listOf("dial1", "digits1"), found(button("history_call", "Call", window = 2), digits, button("dial", "Call")))
        assertEquals("none", NoPad, found(digits))
        assertEquals("only in another window", NoPad, found(digits, button("history_call", "Call", window = 2)))
        assertEquals("only Google's in another window", NoPad, found(digits, google.copy(windowId = 2)))
        // The text inside a button is the same button, and the button is the one that takes the press.
        val text = button("text", "Call", live = false).copy(parent = 1)
        assertEquals("its text", listOf("dial1", "digits1"), found(digits, button("dial", "Call"), text.copy(enabled = true)))
    }

    // Two buttons can stand one inside the other, as a Call button in a call-history row that calls someone else.
    @Test
    fun aButtonInsideAnotherOneCountsAsItsOwn() {
        val digits = field("digits")
        fun inside(name: String) = button("inner", name, live = false).copy(parent = 1, enabled = true)
        val row = button("history_call", "Call")
        for (inner in listOf(inside("Call").copy(clickable = true), inside("Call").copy(longClickable = true), inside("Call").copy(actions = setOf(ElementAction.CLICK)))) {
            assertEquals(SeveralCallButtons, found(digits, row, inner))
        }
        assertEquals("a disabled one", SeveralCallButtons, found(digits, row, inside("Call").copy(enabled = false)))
        assertEquals("a text in a group that is no button", SeveralCallButtons, found(digits, row.copy(clickable = false), inside("Call")))
        val delete = button("history_delete", "Delete")
        val call = button("dial", "Call")
        assertEquals("Delete", NoPad, found(digits, delete, inside("Delete").copy(clickable = true), call))
        assertEquals("the text of Delete", listOf("dial1", "digits1", "history_delete1"), found(digits, delete, inside("Delete"), call))
    }

    @Test
    fun theDialPadHasAtMostOneDeleteKeyInTheWindowOfTheNumber() {
        val digits = field("digits")
        val call = button("dial", "Call")
        val key = button("deleteButton", null)
        val row = button("history_delete", "Delete")
        assertEquals(listOf("dial1", "digits1", "deleteButton1"), found(digits, call, key))
        assertEquals("in another window", listOf("dial1", "digits1"), found(digits, call, button("history_delete", "Delete", window = 2)))
        assertEquals("two", NoPad, found(digits, call, key, row))
        assertEquals("a disabled one", NoPad, found(digits, call, button("key", "Backspace", live = false), row))
        // A field in a window without a Call button is no dial pad, so the Delete there is no delete key.
        assertEquals(NoPad, found(field("digits", window = 2), button("history_delete", "Delete", window = 2), call))
    }

    /**
     * A phone app with a dial pad's [number] and a search field's [search], null for a field that Kestrel cannot read, and what
     * Kestrel [did]. [beforeRead] runs before each read with its count: a look reads the search field, a name and the number.
     */
    private class PhoneApp(
        var number: String?,
        var search: String? = "",
        val takesText: Boolean = false,
        val longPress: PhoneApp.() -> Boolean = { false },
        val press: PhoneApp.() -> Boolean = { true.also { this.number = this.number?.dropLast(1) } },
        val ready: PhoneApp.() -> Boolean = { true },
        val beforeFind: PhoneApp.(Int) -> Unit = {},
        val beforeRead: PhoneApp.(Int) -> Unit = {},
    ) {
        val did = mutableListOf<String>()
        var window = 1
        private var finds = 0
        private var reads = 0
        private val changes = mutableMapOf<Int, PhoneApp.() -> Unit>()

        fun onRead(read: Int, change: PhoneApp.() -> Unit) {
            changes[read] = change
        }

        private inner class Part(val id: String, val window: Int) : DialPart {
            override val element = ScreenElement(key = id, windowId = window, viewId = "$DIALER:id/$id", editable = true, bounds = IntRect(0, 0, 1, 1))

            override fun read(): String? {
                beforeRead(++reads)
                changes[reads]?.invoke(this@PhoneApp)
                return when (id) {
                    "digits" -> number
                    "search_box" -> search
                    else -> "Ana"
                }
            }

            override fun ready() = this@PhoneApp.ready()

            override fun click(): Boolean {
                did += if (id == "call") "call $number" else "delete"
                return press()
            }

            override fun longClick(): Boolean {
                did += "long"
                return longPress()
            }

            override suspend fun clear(held: String): Boolean {
                if (!takesText || held != number) return false
                did += "clear $id"
                number = ""
                return true
            }

            override fun equals(other: Any?) = other is Part && id == other.id && window == other.window

            override fun hashCode() = id.hashCode()
        }

        private fun pad() = DialPad(Part("call", window), Part("digits", window), Part("delete", window), listOf(Part("search_box", window), Part("name", window)))

        private val first = pad()

        private fun find(): FoundPad {
            beforeFind(++finds)
            return pad()
        }

        suspend fun call(digits: String) = first.press(digits, ::find)

        suspend fun empty(digits: String) = first.empty(digits, ::find)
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
        assertEquals("the button refused", Pressed.REFUSED, PhoneApp("12345", press = { false }).call("12345"))
    }

    // Finding the dial pad again, the question to the button and each read can wait for 5 s, and the number can change in each.
    @Test
    fun callIsNeverPressedForANumberThatChangedBeforeIt() = runTest {
        val apps = (1..3).map { at -> PhoneApp("12345", beforeRead = { if (it == at) number = "54321" }) } +
            PhoneApp("12345", ready = { true.also { number = "54321" } }) + PhoneApp("12345", beforeFind = { number = "54321" })
        for ((index, app) in apps.withIndex()) {
            assertEquals("$index", Pressed.OTHER_NUMBER, app.call("12345"))
            assertEquals("$index", emptyList<String>(), app.did)
        }
    }

    @Test
    fun aFieldThatShowsTheNumberIsEmptiedByItsOwnActionElseByTheDeleteKey() = runTest {
        val text = PhoneApp("064 123 4567", takesText = true)
        text.empty("0641234567")
        assertEquals("" to listOf("clear digits"), text.number to text.did)
        val long = PhoneApp("112", longPress = { true.also { number = "" } })
        long.empty("112")
        assertEquals("" to listOf("long"), long.number to long.did)
        // An app that refuses the long press gets one press for each character, its separators too.
        val keys = PhoneApp("+11-2")
        keys.empty("+112")
        assertEquals("" to listOf("long") + List(5) { "delete" }, keys.number to keys.did)
        // Another number, also one that only the search field does not show, an empty field and an unreadable one stay.
        for (number in listOf("064 123 4568", "+064 123 4567", "", null)) {
            val other = PhoneApp(number, search = "0641234567", takesText = true)
            other.empty("0641234567")
            assertEquals("$number", number to emptyList<String>(), other.number to other.did)
        }
    }

    @Test
    fun theDeleteKeyIsPressedOnlyWhileEachChangeIsKestrelsOwn() = runTest {
        fun at(read: Int, longPress: PhoneApp.() -> Boolean = { false }, change: PhoneApp.() -> Unit) =
            PhoneApp("12345", longPress = longPress, beforeRead = { if (it == read) change() })
        // Reads 1 to 3 come first, 4 to 6 before the long press, 7 to 9 before the first press, and 10 after it.
        val long = listOf("long")
        val once = listOf("long", "delete")
        val cases = listOf(
            Triple("shortened before the long press", at(4) { number = "1234" }, emptyList()),
            Triple("the same digits in another form", at(4) { number = "1234-5" }, emptyList()),
            Triple("unread before the long press", at(4) { number = null }, emptyList()),
            Triple("the search field changed", at(4) { search = "1" }, emptyList()),
            Triple("the search field cannot be read", at(4) { search = null }, emptyList()),
            Triple("shortened after a refused long press", at(7) { number = "1234" }, long),
            Triple("a long press that took one character", at(0, { true.also { number = "1234" } }) {}, long),
            Triple("a long press that took nothing", at(0, { true }) {}, long),
            Triple("two characters gone after a press", at(10) { number = "123" }, once),
            Triple("another number after a press", at(10) { number = "9234" }, once),
            Triple("unread after a press", at(10) { number = null }, once),
            Triple("the search field changed after a press", at(11) { search = "1" }, once),
            Triple("shortened between two presses", at(11) { number = "123" }, once),
        )
        for ((name, app, did) in cases) {
            app.empty("12345")
            assertEquals(name, did, app.did)
        }
        for (app in listOf(PhoneApp("12345", press = { false }), PhoneApp("12345", press = { true }))) {
            app.empty("12345")
            assertEquals("a press that is refused or takes nothing", once, app.did)
        }
        // The press of the dash earns no second character later: the number that someone swapped in stays.
        val swapped = PhoneApp("1234-5", press = { true.also { number = if (number == "1234") "12" else number?.dropLast(1) } })
        swapped.empty("12345")
        assertEquals("12", swapped.number)
        // Another number shows first and then the one that the press would leave: only the first change counts.
        val passing = at(10) { number = "9234" }.also { app -> app.onRead(11) { number = "1234" } }
        passing.empty("12345")
        assertEquals("another number that passes", once, passing.did)
        val asked = PhoneApp("12345", ready = { false })
        asked.empty("12345")
        assertEquals("the key cannot be pressed", emptyList<String>(), asked.did)
    }

    @Test
    fun aPressThatShowsLateIsAwaitedForASecond() = runTest {
        @OptIn(ExperimentalCoroutinesApi::class)
        fun late(millis: Long): PhoneApp {
            var pressedAt: Long? = null
            return PhoneApp(
                "12345",
                press = { true.also { pressedAt = currentTime } },
                beforeRead = {
                    if (pressedAt?.let { currentTime - it >= millis } == true) {
                        pressedAt = null
                        number = number?.dropLast(1)
                    }
                },
            )
        }
        val soon = late(500)
        soon.empty("12345")
        assertEquals("" to 5, soon.number to soon.did.count { it == "delete" })
        val never = late(2_000)
        never.empty("12345")
        assertEquals("12345" to listOf("long", "delete"), never.number to never.did)
    }

    // The app can put another screen up between any two steps, with a look-alike at each place.
    @Test
    fun nothingIsPressedOnceTheDialPadIsAnotherOne() = runTest {
        fun moved(at: Int) = PhoneApp("12345", beforeFind = { if (it == at) window = 2 })
        val call = moved(1)
        assertEquals(Pressed.REFUSED, call.call("12345"))
        assertEquals(emptyList<String>(), call.did)
        for ((at, did) in listOf(1 to emptyList(), 2 to emptyList(), 3 to listOf("long"), 4 to listOf("long", "delete"))) {
            val app = moved(at)
            app.empty("12345")
            assertEquals("look $at", did, app.did)
        }
    }

    @Test
    fun aStoppedCommandPressesNothing() = runTest {
        suspend fun stoppedAt(read: Int, run: suspend PhoneApp.() -> Unit): List<String> {
            var job: Job? = null
            val app = PhoneApp("12345", beforeRead = { now -> if (now == read) job!!.cancel() })
            launch {
                job = coroutineContext.job
                app.run()
            }.join()
            return app.did
        }
        for (read in 1..3) assertEquals("Call, read $read", emptyList<String>(), stoppedAt(read) { call("12345") })
        for (read in 4..6) assertEquals("read $read", emptyList<String>(), stoppedAt(read) { empty("12345") })
        for (read in 7..9) assertEquals("read $read", listOf("long"), stoppedAt(read) { empty("12345") })
    }

    private companion object {
        const val DIALER = "com.google.android.dialer"
    }
}
