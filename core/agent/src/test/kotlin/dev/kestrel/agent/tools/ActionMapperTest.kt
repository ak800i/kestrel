package dev.kestrel.agent.tools

import dev.kestrel.agent.ModelUsage
import dev.kestrel.agent.observe.ObservationBuilder
import dev.kestrel.agent.observe.ObservationInput
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.observe.TestTree
import dev.kestrel.agent.port.CalendarFilter
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataPort
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.port.Expect
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.MediaAction
import dev.kestrel.agent.port.MediaKinds
import dev.kestrel.agent.port.NavigationApp
import dev.kestrel.agent.port.NoFiles
import dev.kestrel.agent.port.NotificationWanted
import dev.kestrel.agent.port.OcrLine
import dev.kestrel.agent.port.Press
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.port.TravelMode
import dev.kestrel.safety.ActionKind
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Category
import dev.kestrel.safety.Point
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.TextPlace
import dev.kestrel.safety.Vault
import dev.kestrel.screen.model.ElementAction
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScrollAxis
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

/** Design D10 to D13 and D32 items 27 and 29 of sub-project 5: calls onto proposals, screen actions and data tools. */
class ActionMapperTest {
    private val builder = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), Quoting.OFF)

    /** [1] a pager that scrolls sideways, [2] a list, [3] its row, [4] a field, [5] Send and [6] an OCR line. */
    private val tree = TestTree().apply {
        add(100, description = "Photos", scrollable = true, actions = setOf(ElementAction.SCROLL_FORWARD), axis = ScrollAxis.HORIZONTAL, height = 200)
        val list = add(400, description = "Chats", scrollable = true, actions = setOf(ElementAction.SCROLL_FORWARD), axis = ScrollAxis.VERTICAL, height = 1200)
        add(500, "Ana Petrović", clickable = true, parent = list)
        add(1800, hint = "Message", editable = true, className = "android.widget.EditText", right = 900)
        add(1800, "Send", clickable = true, className = "android.widget.Button", left = 900)
    }
    private val table = builder.build(ObservationInput(1, tree.snapshot(), "Chat", ocr = listOf(OcrLine("Pay", IntRect(100, 2000, 300, 2100), 0.9)))).table

    @Test
    fun aTapCarriesTheElementsExpectAndAnOcrLineIsTappedAtItsCentre() {
        val send = AgentCall.Tap(5, "send", Category.SENDING)
        val pay = AgentCall.Tap(6, "pay", Category.PAYMENTS)

        assertEquals(
            ScreenAction.Tap(tree.key(4), Expect("Send", "android.widget.Button", "com.example.chat", editable = false, password = false, checkable = false), Press.ONCE),
            ActionMapper.screenAction(send, table, press = Press.ONCE),
        )
        assertEquals(ScreenAction.TapAt(200, 2050), ActionMapper.screenAction(pay, table, press = Press.ONCE))
        val proposal = ActionMapper.proposal(send, table, "Chat")
        assertEquals(listOf(ActionKind.TAP, Category.SENDING, tree.key(4), "Chat"), listOf(proposal.kind, proposal.declared, proposal.targetKey, proposal.frontAppLabel))
        val ocr = ActionMapper.proposal(pay, table, "Chat")
        assertEquals(listOf(ActionKind.TAP_AT, Point(200, 2050), "Pay"), listOf(ocr.kind, ocr.point, ocr.pointText))
    }

    // Plan 9B, fix round 2: a vision parse's text or list item is content, whose words name no action; its button is not.
    @Test
    fun aParsedTextIsTappedAsContentAndAParsedButtonAsAControl() {
        val parsed = builder.build(
            ObservationInput(
                1, tree.snapshot(), "Chat",
                ocr = listOf(
                    OcrLine("Call with Ana", IntRect(100, 2000, 300, 2100), 1.0, vision = "text"),
                    OcrLine("Call", IntRect(400, 2000, 600, 2100), 1.0, vision = "button"),
                    OcrLine("Call", IntRect(700, 2000, 900, 2100), 0.9),
                ),
            ),
        ).table

        val content = (6..8).map { ActionMapper.proposal(AgentCall.Tap(it, "open", Category.READING), parsed, "Chat").pointContent }

        assertEquals(listOf(true, false, false), content)
    }

    @Test
    fun typingUsesTheRevealedTextAndAScrollWithoutATargetTakesTheLargestList() {
        val typed = ActionMapper.screenAction(AgentCall.TypeText(4, "Code [OTP_1]", "type", Category.TYPING_SCREEN_TEXT), table, "Code 483920", press = Press.ONCE)
        assertEquals("Code 483920", (typed as ScreenAction.SetText).text)
        assertEquals(tree.key(3), typed.key)
        assertEquals("Code [OTP_1]", ActionMapper.proposal(AgentCall.TypeText(4, "Code [OTP_1]", "type", Category.TYPING_SCREEN_TEXT), table, "Chat").text)
        // Plan 9B, fix round 2: the place of an added text reaches the screen and the safety check.
        val added = AgentCall.TypeText(4, " later", "add", Category.TYPING_REQUEST, TextPlace.END)
        assertEquals(TextPlace.END, (ActionMapper.screenAction(added, table, press = Press.ONCE) as ScreenAction.SetText).place)
        assertEquals(TextPlace.END, ActionMapper.proposal(added, table, "Chat").place)

        val scroll = ActionMapper.screenAction(AgentCall.Scroll(Direction.DOWN, null, "more", Category.READING), table, press = Press.VERIFIED)
        assertEquals(tree.key(1), (scroll as ScreenAction.Scroll).key)
        assertEquals("Chats", scroll.expect?.label)
        val empty = builder.build(ObservationInput(1, TestTree().snapshot(), "Chat")).table
        assertEquals(ScreenAction.Scroll(null, Direction.DOWN, null), ActionMapper.screenAction(AgentCall.Scroll(Direction.DOWN, null, "more", Category.READING), empty, press = Press.VERIFIED))
        // Plan 9B, A77: a far scroll reaches the screen as a fling.
        val far = ActionMapper.screenAction(AgentCall.Scroll(Direction.UP, null, "top", Category.READING, far = true), empty, press = Press.VERIFIED)
        assertEquals(ScreenAction.Scroll(null, Direction.UP, null, fling = true), far)
        assertNull(ActionMapper.screenAction(AgentCall.Wait(2, "load"), table, press = Press.VERIFIED))
    }

    @Test
    fun aScrollWithoutATargetTakesTheLargestListOfTheFrontWindow() {
        val scroll = AgentCall.Scroll(Direction.DOWN, null, "more", Category.READING)
        val dialog = TestTree().apply {
            add(200, description = "Chats", scrollable = true, actions = setOf(ElementAction.SCROLL_FORWARD), axis = ScrollAxis.VERTICAL, height = 2000)
            window(2, "com.example.chat", IntRect(100, 800, 980, 1600), active = true)
            add(900, description = "Ringtones", scrollable = true, actions = setOf(ElementAction.SCROLL_FORWARD), axis = ScrollAxis.VERTICAL, height = 500, left = 100, right = 980, window = 2)
        }
        val inFront = builder.build(ObservationInput(1, dialog.snapshot(), "Chat")).table
        assertEquals(dialog.key(1), (ActionMapper.screenAction(scroll, inFront, press = Press.VERIFIED) as ScreenAction.Scroll).key)
        assertEquals(dialog.key(1), ActionMapper.proposal(scroll, inFront, "Chat").targetKey)

        // A front dialog without a list: the largest list of the observation.
        val plain = TestTree().apply {
            add(200, description = "Chats", scrollable = true, actions = setOf(ElementAction.SCROLL_FORWARD), axis = ScrollAxis.VERTICAL, height = 2000)
            window(2, "com.example.chat", IntRect(100, 800, 980, 1600), active = true)
            add(900, "Delete this chat?", left = 100, right = 980, window = 2)
        }
        val noList = builder.build(ObservationInput(1, plain.snapshot(), "Chat")).table
        assertEquals(plain.key(0), (ActionMapper.screenAction(scroll, noList, press = Press.VERIFIED) as ScreenAction.Scroll).key)
    }

    @Test
    fun aPressIsOnceFromTypingScreenTextAndAfterAConfirmation() {
        assertEquals(
            listOf(Press.VERIFIED, Press.VERIFIED, Press.VERIFIED, Press.ONCE, Press.ONCE, Press.ONCE),
            listOf(
                ActionMapper.press(Category.READING, confirmed = false),
                ActionMapper.press(Category.TYPING_REQUEST, confirmed = false),
                ActionMapper.press(Category.ORDINARY_SETTINGS, confirmed = false),
                ActionMapper.press(Category.TYPING_SCREEN_TEXT, confirmed = false),
                ActionMapper.press(Category.SENDING, confirmed = false),
                ActionMapper.press(Category.READING, confirmed = true),
            ),
        )
    }

    @Test
    fun aSidewaysSwipeOnAListRowIsRefused() {
        val snapshot = tree.snapshot()
        fun refusal(direction: Direction, target: Int?) = ActionMapper.swipeRefusal(AgentCall.Swipe(direction, target, "r", Category.READING), table, snapshot)
        val plain = TestTree().apply { add(500, "Next photo", clickable = true) }

        assertEquals(ActionMapper.SWIPE_REFUSAL, refusal(Direction.LEFT, 3))
        assertEquals(ActionMapper.SWIPE_REFUSAL, refusal(Direction.RIGHT, null))
        assertNull(refusal(Direction.LEFT, 1))
        assertNull(refusal(Direction.UP, 3))
        assertNull(ActionMapper.swipeRefusal(AgentCall.Swipe(Direction.LEFT, null, "r", Category.READING), table, plain.snapshot()))
    }

    @Test
    fun dataToolsRunOnThePortWithTheirDays() = runTest {
        val port = RecordingData()
        val now = LocalDate.of(2026, 11, 20).atTime(12, 0)

        ActionMapper.runData(AgentCall.FindMedia("yesterday", null, MediaKinds.PHOTOS), port, now, shown)
        ActionMapper.runData(AgentCall.ShareMedia("telegram", listOf("m1", "m2")), port, now, shown, sharePackage = "org.telegram.messenger")
        ActionMapper.runData(AgentCall.CreateEvent("Dentist", "2026-11-21T10:00", null, null), port, now, shown)
        val refused = ActionMapper.runData(AgentCall.ShareMedia("unknown", listOf("m1")), port, now, shown)

        assertEquals(listOf("findMedia 2026-11-19 2026-11-19 PHOTOS", "shareMedia org.telegram.messenger 2", "createEvent 2026-11-21T10:00"), port.calls)
        assertEquals(DataResult.Failed("Kestrel can't share with that app."), refused)
        assertNull(ActionMapper.runData(AgentCall.Say("Hi"), port, now, shown))
        val share = ActionMapper.proposal(AgentCall.ShareMedia("telegram", listOf("m1")), table, "Gallery", "org.telegram.messenger", "Telegram")
        assertEquals(listOf(ActionKind.SHARE_MEDIA, "org.telegram.messenger", "Telegram"), listOf(share.kind, share.receivingPackage, share.receivingAppLabel))
        assertEquals(ActionKind.READ_DATA, ActionMapper.proposal(AgentCall.ListSms(null, 5), table, "Chat").kind)
        assertEquals(ActionKind.SETTINGS_DATA, ActionMapper.proposal(AgentCall.SetTimer(60, null), table, "Chat").kind)
        assertEquals("Hi", ActionMapper.proposal(AgentCall.ComposeSms("+381 60 000 0000", "Hi"), table, "Chat").text)
        val link = ActionMapper.proposal(AgentCall.OpenUrl("https://example.com/?q=1", Browser.FIREFOX, "read"), table, "Chat", receivingAppLabel = "Firefox", linkTargetPackage = "org.mozilla.firefox")
        assertEquals(listOf("https://example.com/?q=1", "org.mozilla.firefox", "Firefox"), listOf(link.link, link.linkTargetPackage, link.receivingAppLabel))
        // The A71 runs Telegram's website build (review 3 I2).
        assertEquals(listOf("org.telegram.messenger", "org.telegram.messenger.web"), SharePackages.of(" Telegram "))
        assertEquals(emptyList<String>(), SharePackages.of("Signal"))
    }

    @Test
    fun theContactToolsRunThroughThePortAndADeleteNeedsTheContactsHandle() = kotlinx.coroutines.test.runTest {
        val data = RecordingData()
        val now = LocalDate.of(2026, 11, 24).atTime(12, 0)

        ActionMapper.runData(AgentCall.AddContact("Maple Heron", "+1 202 555 0160"), data, now, shown)
        ActionMapper.runData(AgentCall.DeleteContact(1), data, now, shown, contactRef = "41")
        val missing = ActionMapper.runData(AgentCall.DeleteContact(1), data, now, shown)

        assertEquals(listOf("addContact", "deleteContact 41"), data.calls)
        assertEquals(dev.kestrel.agent.port.DataResult.Failed("Call find_contact first."), missing)
        assertEquals(dev.kestrel.safety.ActionKind.DELETE_CONTACT, ActionMapper.proposal(AgentCall.DeleteContact(1), table, "Chat").kind)
        assertEquals("+1 202 555 0160", ActionMapper.proposal(AgentCall.AddContact("Maple Heron", "+1 202 555 0160"), table, "Chat").contactNumber)
    }

    // A result line's values as they are, as a request without secrets shows them.
    private val shown: (DataLine) -> List<String> = { line -> line.fields.map { it.value } }

    /** Records each call; answers every tool with an empty result. */
    private class RecordingData : DataPort {
        val calls = mutableListOf<String>()
        private val ok = DataResult.Ok(emptyList())

        override suspend fun findContact(name: String) = ok.also { calls += "findContact" }
        override suspend fun findMedia(from: LocalDate, until: LocalDate, kinds: MediaKinds) = ok.also { calls += "findMedia $from $until $kinds" }
        override suspend fun shareMedia(packageName: String, items: List<String>) = ok.also { calls += "shareMedia $packageName ${items.size}" }
        override suspend fun listEvents(from: LocalDate, to: LocalDate, calendars: CalendarFilter?, page: Int) = ok.also { calls += "listEvents" }
        override suspend fun createEvent(title: String, start: LocalDateTime, end: LocalDateTime?, location: String?) = ok.also { calls += "createEvent $start" }
        override suspend fun setAlarm(hour: Int, minute: Int, label: String?, days: List<DayOfWeek>, showClock: Boolean) = ok.also { calls += "setAlarm" }
        override fun showAlarms() = IntentSpec("android.intent.action.SHOW_ALARMS")
        override suspend fun setTimer(seconds: Int, label: String?) = ok.also { calls += "setTimer" }
        override suspend fun listNotifications() = ok.also { calls += "listNotifications" }
        override suspend fun watchNotifications(wanted: NotificationWanted) = ok
        override suspend fun listSms(from: String?, limit: Int) = ok.also { calls += "listSms" }
        override suspend fun composeSms(number: String, text: String) = ok.also { calls += "composeSms" }
        override suspend fun listCalls(limit: Int) = ok.also { calls += "listCalls" }
        override suspend fun getLocation() = ok.also { calls += "getLocation" }
        override suspend fun mediaControl(action: MediaAction) = ok.also { calls += "mediaControl" }
        override suspend fun navigate(app: NavigationApp, to: String, mode: TravelMode?) = ok.also { calls += "navigate" }
        override suspend fun addContact(name: String, number: String) = ok.also { calls += "addContact" }
        override suspend fun deleteContact(ref: String) = ok.also { calls += "deleteContact $ref" }
        override suspend fun webSearch(query: String, spent: (ModelUsage) -> Unit) = ok.also { calls += "webSearch $query" }
        override suspend fun webFetch(address: String) = ok.also { calls += "webFetch $address" }
        override val webAddresses = emptyMap<String, String>()
        override val files = NoFiles
        override fun forgetTask() = Unit
    }
}
