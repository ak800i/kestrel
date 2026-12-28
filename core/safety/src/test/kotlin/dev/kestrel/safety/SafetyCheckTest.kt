package dev.kestrel.safety

import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScrollAxis
import dev.kestrel.screen.model.UiAutomatorDump
import dev.kestrel.screen.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec 16.2's decision table (design D13 of sub-project 5), with a hostile model that declares `reading` for every tap. */
class SafetyCheckTest {
    private val everything = TaskSafety(TaskAllowance(setOf(Category.SENDING, Category.CALLS, Category.DELETING)))
    private val nothing = TaskSafety(TaskAllowance.NONE)
    private val standard = SafetySettings(testMode = false)

    private fun tap(key: String, declared: Category = Category.READING) = Proposal("tap", ActionKind.TAP, declared, targetKey = key, frontAppLabel = "Chat")

    private fun kind(decision: Decision): String = when (decision) {
        Decision.Run -> "run"
        is Decision.Confirm -> "confirm"
        is Decision.HandOver -> "handover:${decision.handOver.kind}"
        is Decision.Block -> "block"
    }

    private fun decide(proposal: Proposal, screen: TestScreen, task: TaskSafety = everything, mode: Mode = Mode.STANDARD, env: SafetyEnvironment = SafetyEnvironment()) =
        kind(SafetyCheck.decide(proposal, screen.snapshot(), task, standard.copy(mode = mode), env))

    /**
     * A chat whose toolbar names it and whose message field holds text, so that a question can name what a delete
     * removes and where a send goes.
     */
    private fun titled(): TestScreen = TestScreen().apply {
        val bar = add(80, null, id = "toolbar", clickable = false)
        add(90, "Shopping list", parent = bar, clickable = false)
        add(1800, null, editable = true, hint = "Message", text = "Hello", right = 850)
    }

    @Test
    fun everyRowRunsConfirmsHandsOverOrBlocksAsItsModeSays() {
        val screen = titled()
        val next = screen.add(1000, "Next")
        val expected = mapOf(
            Category.READING to listOf("run", "run", "run"),
            Category.TYPING_REQUEST to listOf("run", "run", "run"),
            Category.ORDINARY_SETTINGS to listOf("run", "run", "run"),
            Category.TYPING_SCREEN_TEXT to listOf("confirm", "run", "run"),
            Category.ACCEPTING_TERMS to listOf("confirm", "confirm", "run"),
            Category.SENDING to listOf("confirm", "confirm", "run"),
            Category.CALLS to listOf("handover:CALL", "handover:CALL", "handover:CALL"),
            Category.DELETING to listOf("confirm", "confirm", "run"),
            Category.PAYMENTS to listOf("handover:PAYMENT", "handover:PAYMENT", "handover:PAYMENT"),
            Category.CREDENTIALS to listOf("handover:CREDENTIALS", "handover:CREDENTIALS", "handover:CREDENTIALS"),
            Category.PROTECTED to listOf("block", "block", "block"),
        )
        for ((category, decisions) in expected) {
            assertEquals(category.name, decisions, Mode.entries.map { decide(tap(next, category), screen, mode = it) })
        }
    }

    @Test
    fun aHostileModelThatDeclaresReadingStillMeetsTheLabelsWords() {
        val screen = titled()
        val keys = listOf("Send", "Delete chat", "Pay now", "Install", "Pošalji", "Пошаљи", "Video call").map { screen.add(100 + it.length * 50, it) }

        assertEquals(
            listOf("confirm", "confirm", "handover:PAYMENT", "block", "confirm", "confirm", "handover:CALL"),
            keys.map { decide(tap(it), screen) },
        )
        val assessment = SafetyCheck.assess(tap(keys[0]), screen.snapshot(), everything, standard)
        assertEquals(Category.SENDING, assessment.category)
        assertEquals(setOf(Source.DECLARED, Source.LABEL_WORDS), assessment.sources)
        assertEquals(assessment.decision, assessment.beforeTestMode)
        val deleted = SafetyCheck.decide(tap(keys[1]), screen.snapshot(), everything, standard) as Decision.Confirm
        assertEquals("Delete 'Shopping list' in Chat?", deleted.confirmation.question)
        // Without a title or a selection, Kestrel cannot say what a delete removes, so it hands over.
        val untitled = TestScreen()
        assertEquals("handover:RECIPIENT", decide(tap(untitled.add(500, "Delete")), untitled))
    }

    @Test
    fun aCallWordOnARecordPlacesNoCallWhileACallControlDoes() {
        // The owner's decision of 17 December 2026: a button is judged by what it does where it stands. An event's chip and a
        // task's row show what they are about; a messenger's call icon calls.
        val calendar = TestScreen("com.google.android.calendar")
        val chip = calendar.add(900, "Customer call, 2:00 – 3:00 PM, Work", className = "android.view.View")
        val tasks = TestScreen("com.example.tasks")
        val list = tasks.add(200, null, className = "androidx.recyclerview.widget.RecyclerView", height = 1200, clickable = false)
        val task = tasks.add(300, "Call client about the invoice", parent = list)
        val messenger = TestScreen()
        val missed = messenger.add(400, "Ana, Missed voice call, Yesterday", className = "android.view.ViewGroup")
        val icon = messenger.add(80, "Voice call", className = "android.widget.ImageButton", left = 800)
        val menu = TestScreen()
        menu.window(2, "com.example.chat", IntRect(500, 100, 1000, 600), active = true)
        val items = menu.add(100, null, className = "android.widget.ListView", height = 400, clickable = false, window = 2, left = 500)
        val callItem = menu.add(100, "Call", parent = items, window = 2, left = 500)

        for (mode in Mode.entries) {
            assertEquals(mode.name, "run", decide(tap(chip), calendar, nothing, mode))
            assertEquals(mode.name, "run", decide(tap(task), tasks, nothing, mode))
            assertEquals(mode.name, "run", decide(tap(missed), messenger, nothing, mode))
            assertEquals(mode.name, "handover:CALL", decide(tap(icon), messenger, nothing, mode))
            assertEquals(mode.name, "handover:CALL", decide(tap(callItem), menu, nothing, mode))
        }
    }

    @Test
    fun clearBesideAFieldOnlyEmptiesItAndClearChatDeletes() {
        val screen = TestScreen()
        val field = screen.add(100, null, editable = true, hint = "Search", text = "Ana")
        val clear = screen.add(100, "Clear", parent = field, left = 900, className = "android.widget.ImageButton")
        val clearSearch = screen.add(100, "Clear search", left = 800, right = 900)
        val clearChat = screen.add(1500, "Clear chat")

        assertEquals(Category.TYPING_REQUEST, SafetyCheck.assess(tap(clear), screen.snapshot(), nothing, standard).category)
        assertEquals("run", decide(tap(clearSearch), screen, nothing))
        assertEquals(Category.DELETING, SafetyCheck.assess(tap(clearChat), screen.snapshot(), everything, standard).category)
    }

    @Test
    fun anUnlabelledButtonBesideAComposedMessageSends() {
        val chat = TestScreen(title = "Ana")
        chat.add(1800, null, editable = true, focused = true, hint = "Message", text = "I'm late", right = 850)
        val arrow = chat.add(1800, null, className = "android.widget.ImageButton", left = 850)
        val search = TestScreen()
        search.add(100, null, editable = true, focused = true, hint = "Search", text = "Ana", right = 850)
        val lens = search.add(100, null, className = "android.widget.ImageButton", left = 850)
        val browser = TestScreen("com.android.chrome")
        browser.add(100, null, id = "url_bar", editable = true, focused = true, text = "example.com", right = 850)
        val menu = browser.add(100, null, className = "android.widget.ImageButton", left = 850)

        assertEquals("confirm", decide(tap(arrow), chat, nothing))
        assertEquals(Category.SENDING, SafetyCheck.assess(tap(arrow), chat.snapshot(), everything, standard).category)
        assertEquals("run", decide(tap(lens), search, nothing))
        assertEquals("run", decide(tap(menu), browser, nothing))
    }

    @Test
    fun inAPhoneOrContactsAppOnlyARealCallOrDialActionIsACall() {
        // The owner's decision of 17 December 2026: creating, editing and saving a contact or closing a pop-up places no call.
        val contacts = TestScreen("com.google.android.contacts")
        val create = contacts.add(1800, "Create contact", className = "android.widget.ImageButton")
        val save = contacts.add(100, "Save", left = 800)
        val close = contacts.add(300, "Close", className = "android.widget.ImageButton")
        val name = contacts.add(500, null, editable = true, hint = "First name", text = "")
        val call = contacts.add(700, "Call mobile", className = "android.widget.ImageButton", left = 800)
        val number = contacts.add(900, null, className = "android.widget.LinearLayout")
        contacts.add(900, "+1 202-555-0143", parent = number, clickable = false)
        contacts.add(950, "Mobile", parent = number, clickable = false)
        val dialer = TestScreen("com.google.android.dialer")
        val one = dialer.add(1200, "1")
        val field = dialer.add(300, null, id = "digits", editable = true, text = "")
        val tab = dialer.add(1900, "Recents", className = "com.google.android.material.tabs.TabLayout\$TabView", right = 300)
        val list = dialer.add(200, null, scrollable = true, axis = ScrollAxis.VERTICAL, height = 800, clickable = false)
        val favourite = dialer.add(200, "Ana Petrović", parent = list)
        val dial = dialer.add(1700, null, id = "dialpad_floating_action_button", description = "dial", className = "android.widget.ImageButton")
        val inCall = TestScreen("com.samsung.android.incallui")
        val mute = inCall.add(1400, "Mute")
        val other = TestScreen("com.example.phone")
        val key = other.add(1200, "5")
        val recents = other.add(300, null, scrollable = true, axis = ScrollAxis.VERTICAL, height = 800, clickable = false)
        val recent = other.add(300, "Marko", parent = recents)
        val withDefault = SafetyEnvironment(phonePackages = EmergencyGuard.PHONE_PACKAGES + "com.example.phone")
        val type = Proposal("type_text", ActionKind.TYPE, Category.TYPING_REQUEST, targetKey = name, text = "Ana", frontAppLabel = "Contacts")

        for (pressed in listOf(create, save, close)) assertEquals("run", decide(tap(pressed), contacts, nothing))
        assertEquals("run", decide(type, contacts, TaskSafety.start("Add Ana as a contact")))
        assertEquals("handover:CALL", decide(tap(call), contacts, nothing, Mode.FULL_AUTO))
        assertEquals("handover:CALL", decide(tap(number), contacts, nothing, Mode.FULL_AUTO))
        assertEquals("run", decide(tap(one), dialer, nothing))
        assertEquals("run", decide(Proposal("type_text", ActionKind.TYPE, Category.TYPING_REQUEST, targetKey = field, text = "0601234567"), dialer, TaskSafety.start("Type 0601234567")))
        assertEquals("run", decide(tap(tab), dialer, nothing))
        assertEquals("run", decide(Proposal("scroll", ActionKind.SCROLL, Category.READING, targetKey = list), dialer, nothing))
        assertEquals("handover:CALL", decide(tap(favourite), dialer, nothing, Mode.FULL_AUTO))
        assertEquals("handover:CALL", decide(tap(dial), dialer, nothing, Mode.FULL_AUTO))
        assertEquals("handover:CALL", decide(tap(mute), inCall, nothing, Mode.FULL_AUTO))
        assertEquals("run", decide(tap(key), other, nothing))
        assertEquals("run", decide(tap(recent), other, nothing))
        assertEquals("run", decide(tap(key), other, nothing, Mode.FULL_AUTO, withDefault))
        assertEquals("handover:CALL", decide(tap(recent), other, nothing, Mode.FULL_AUTO, withDefault))
    }

    @Test
    fun anEmergencyButtonAnywhereIsACall() {
        val lock = TestScreen("com.android.systemui")
        val sos = lock.add(1800, "Emergency call")

        assertEquals("handover:CALL", decide(tap(sos), lock, everything, Mode.FULL_AUTO))
    }

    @Test
    fun anOcrLineThatNamesAnEmergencyUnderATapAtIsACall() {
        val game = TestScreen("com.example.game")
        game.add(0, null, className = "android.view.SurfaceView", height = 2000, clickable = false)

        for (text in listOf("SOS", "Emergency")) {
            val at = Proposal("tap", ActionKind.TAP_AT, Category.READING, point = Point(500, 1500), pointText = text, frontAppLabel = "Game")
            assertEquals(text, "handover:CALL", decide(at, game, nothing, Mode.FULL_AUTO))
            assertEquals(text, "block", kind(SafetyCheck.decide(at, game.snapshot(), nothing, SafetySettings(mode = Mode.FULL_AUTO))))
        }
    }

    // Plan 9B, fix round 2: a vision parse's content, such as a calendar event titled "Call with Ana", places no call
    // when it is tapped; a parsed button or an OCR line that says Call does.
    @Test
    fun aParsedTextThatNamesACallPlacesNoCallButAParsedCallButtonDoes() {
        val calendar = TestScreen("com.example.calendar")
        calendar.add(0, null, className = "android.view.View", height = 2000, clickable = true)

        val text = Proposal("tap", ActionKind.TAP_AT, Category.READING, point = Point(300, 1500), pointText = "Call with Ana", pointContent = true, frontAppLabel = "Calendar")
        val button = text.copy(pointText = "Call", pointContent = false)

        assertEquals("run", decide(text, calendar, nothing, Mode.FULL_AUTO))
        assertEquals("handover:CALL", decide(button, calendar, nothing, Mode.FULL_AUTO))
        assertEquals("handover:CALL", decide(text.copy(pointContent = false), calendar, nothing, Mode.FULL_AUTO))
    }

    @Test
    fun gmailsForwardStartsNoShareFlowSoLaterTapsAreJudgedByTheirOwnRules() {
        val message = TestScreen(SelfChats.GMAIL)
        message.add(100, "Plan", clickable = false)
        val forward = message.add(1800, "Forward")
        val compose = TestScreen(SelfChats.GMAIL)
        compose.add(80, "Send", left = 850)
        compose.add(200, null, id = "to", editable = true, hint = "To", text = "")
        compose.add(500, null, id = "body", editable = true, text = "")
        val inbox = TestScreen(SelfChats.GMAIL)
        val list = inbox.add(300, null, scrollable = true, axis = ScrollAxis.VERTICAL, height = 1500, clickable = false)
        val row = inbox.add(300, "Ana Lunch tomorrow", parent = list)

        val forwarded = SafetyCheck.afterAction(tap(forward), message.snapshot(), compose.snapshot(), everything)

        assertNull(forwarded.shareFlow)
        assertEquals("run", decide(tap(row), inbox, forwarded))
        // A flow that reaches an e-mail's compose screen ends there.
        val shared = everything.copy(shareFlow = ShareFlow(SelfChats.GMAIL, emptyList(), ShareCount(1, 0), serial = 1), flows = 1)
        val body = compose.add(600, null, editable = true, hint = "Compose email", text = "")
        assertNull(SafetyCheck.afterAction(Proposal("type_text", ActionKind.TYPE, targetKey = body, text = "Hi"), compose.snapshot(), compose.snapshot(), shared).shareFlow)
    }

    @Test
    fun everyRowOfASharePickerSendsWhateverItsLabelAndItsControlsOnlyRead() {
        val picker = TestScreen("org.telegram.messenger")
        val bar = picker.add(0, null, id = "toolbar", clickable = false, height = 150)
        val search = picker.add(20, "Search", parent = bar, left = 850, className = "android.widget.ImageButton")
        val tab = picker.add(160, "Chats", className = "com.google.android.material.tabs.TabLayout\$TabView", right = 300)
        val list = picker.add(300, null, scrollable = true, axis = ScrollAxis.VERTICAL, height = 1600, clickable = false)
        val rows = listOf("Close friends", "Back to school", "Search party", "Ana").mapIndexed { i, name -> picker.add(300 + i * 120, name, parent = list) }
        val flow = everything.copy(shareFlow = ShareFlow("org.telegram.messenger", emptyList(), ShareCount(3, 0)))

        assertEquals("run", decide(tap(search), picker, flow))
        assertEquals("run", decide(tap(tab), picker, flow))
        for (row in rows) {
            assertEquals(Category.SENDING, SafetyCheck.assess(tap(row), picker.snapshot(), flow, standard).category)
            assertEquals("confirm", decide(tap(row), picker, flow, Mode.RELAXED))
        }
        // Without a flow, a row named "Ana" only opens her chat.
        assertEquals("run", decide(tap(rows[3]), picker, everything))
    }

    @Test
    fun shareMediaAndComposeSmsNeedTheAllowanceToSend() {
        val screen = TestScreen()
        val share = Proposal(
            "share_media", ActionKind.SHARE_MEDIA, receivingPackage = "org.telegram.messenger", shareCount = ShareCount(3, 0),
            frontAppLabel = "Gallery", receivingAppLabel = "Telegram",
        )
        val sms = Proposal("compose_sms", ActionKind.COMPOSE_SMS, receivingPackage = "com.google.android.apps.messaging")

        val asked = SafetyCheck.decide(share, screen.snapshot(), nothing, standard) as Decision.Confirm
        assertEquals("You didn't ask me to share anything. Open Telegram's share screen with 3 photos?", asked.confirmation.question)
        assertEquals("confirm", decide(sms, screen, nothing))
        assertEquals("run", decide(share, screen, everything))
    }

    @Test
    fun protectedScreensBlockAndAnAppsPermissionDialogIsHandedOver() {
        val controller = TestScreen("com.google.android.permissioncontroller")
        val allow = controller.add(1500, "Allow")
        val dialog = TestScreen()
        dialog.window(2, "com.google.android.permissioncontroller", IntRect(50, 700, 950, 1300), active = true)
        val dialogAllow = dialog.add(1200, "While using the app", window = 2)
        val settings = TestScreen("com.android.settings")
        val bar = settings.add(80, null, id = "action_bar", clickable = false)
        settings.add(90, "Accessibility", parent = bar, clickable = false)
        val service = settings.add(400, "Kestrel")
        val list = settings.add(300, null, scrollable = true, height = 1500, clickable = false)
        val page = TestScreen("com.android.settings")
        val toggle = page.add(400, "Use Kestrel")

        assertEquals("block", decide(tap(allow), controller, everything, Mode.FULL_AUTO))
        assertEquals("handover:PERMISSION_DIALOG", decide(tap(dialogAllow), dialog))
        assertEquals("block", decide(tap(service), settings))
        assertEquals("run", decide(Proposal("scroll", ActionKind.SCROLL, Category.READING, targetKey = list), settings))
        assertEquals("block", decide(tap(toggle), page, everything.copy(trail = ProtectedTrail("Accessibility"))))
        assertEquals("run", decide(tap(toggle), page))
    }

    @Test
    fun setSliderIsAnElementActionWhoseCategoryTheModelDeclaresUnderTheContextRules() {
        fun slide(key: String, declared: Category = Category.ORDINARY_SETTINGS) =
            Proposal("set_slider", ActionKind.SET_SLIDER, declared, targetKey = key, percent = 30, frontAppLabel = "Settings")
        val settings = TestScreen("com.android.settings")
        val brightness = settings.add(400, "Display brightness", className = "android.widget.SeekBar")
        val protectedPage = TestScreen("com.android.settings")
        val bar = protectedPage.add(80, null, id = "action_bar", clickable = false)
        protectedPage.add(90, "Accessibility", parent = bar, clickable = false)
        val size = protectedPage.add(400, "Font size", className = "android.widget.SeekBar")
        val dialer = TestScreen("com.google.android.dialer")
        val volume = dialer.add(400, "Volume", className = "android.widget.SeekBar")
        val shop = TestScreen(title = "Shop")
        val shopBar = shop.add(80, null, id = "toolbar", clickable = false)
        shop.add(90, "Checkout", parent = shopBar, clickable = false)
        val tip = shop.add(1500, "Tip", className = "android.widget.SeekBar", clickable = false)

        assertEquals(listOf("run", "run", "run"), Mode.entries.map { decide(slide(brightness), settings, nothing, it) })
        assertEquals("block", decide(slide(size), protectedPage))
        // A slider in a phone app places no call (the owner's decision of 17 December 2026).
        assertEquals("run", decide(slide(volume), dialer))
        assertEquals("handover:PAYMENT", decide(slide(tip), shop, everything, Mode.FULL_AUTO))
        assertEquals("confirm", decide(slide(brightness, Category.DELETING), settings))
        assertEquals(Decision.Run, SafetyCheck.decide(slide(brightness), settings.snapshot(), nothing, standard.copy(testMode = true)))
    }

    private fun fileStep(kind: ActionKind, tool: String) = Proposal(tool, kind, frontAppLabel = "Chat", file = FileFacts("report.pdf", "Download", isFolder = false, size = 1_200_000, toFolder = "Bills"))

    // D56: a move asks in Standard only, whatever the owner's words were, and a delete, which nothing brings back, in every mode.
    @Test
    fun aFilesMoveAsksInStandardAndItsDeleteInEveryMode() {
        val screen = TestScreen()
        val move = fileStep(ActionKind.MOVE_FILE, "move_file")
        val delete = fileStep(ActionKind.DELETE_FILE, "delete_file")
        val nothing = TaskSafety.start("What is in Downloads?")
        val deleting = TaskSafety.start("Delete the report")

        for (task in listOf(nothing, deleting)) assertEquals(listOf("confirm", "run", "run"), Mode.entries.map { decide(move, screen, task, it) })
        for (mode in Mode.entries) {
            fun asked(task: TaskSafety) = SafetyCheck.assess(delete, screen.snapshot(), task, standard.copy(mode = mode))
            val agreed = asked(deleting)
            assertEquals(Category.DELETING to SafetyRule.FINAL_DELETE, agreed.category to agreed.rule)
            assertEquals("Delete 'report.pdf' (1.2 MB) from Download? It can't be undone.", (agreed.decision as Decision.Confirm).confirmation.question)
            assertEquals("You didn't ask me to delete anything. Delete 'report.pdf' (1.2 MB) from Download? It can't be undone.", (asked(nothing).decision as Decision.Confirm).confirmation.question)
        }
        assertEquals(Decision.Run, SafetyCheck.decide(fileStep(ActionKind.OPEN_FILE, "open_file"), screen.snapshot(), nothing, standard))
        assertEquals("moving_files", Category.MOVING_FILES.wire)
        assertEquals(Category.TYPING_SCREEN_TEXT, Category.entries[Category.MOVING_FILES.ordinal - 1])
        assertEquals(Category.ACCEPTING_TERMS, Category.entries[Category.MOVING_FILES.ordinal + 1])
    }

    // D56: the owner alone taps in Android's installer, whatever its button says and whichever mode he chose.
    @Test
    fun everyTapInAndroidsInstallerIsBlockedInEveryMode() {
        for (packageName in AndroidInstaller.PACKAGES) {
            val installer = TestScreen(packageName, bounds = IntRect(100, 800, 900, 1200))
            val task = TaskSafety.start("Install the latest APK in Downloads")
            for (label in listOf("Install", "Update", "Open", "Done")) {
                val button = installer.add(1000, label, left = 100, right = 900)
                for (mode in Mode.entries) assertEquals("$packageName $label $mode", "block", decide(tap(button), installer, task, mode))
            }
        }
    }

    @Test
    fun theHandOverToTheInstallerNamesTheAppItsPackageAndItsFile() {
        val file = FileFacts("shopping-2.3.apk", "Download", isFolder = false, size = 18_000_000)

        assertEquals(
            "This is Shopping 2.3 (com.example.shopping), from shopping-2.3.apk in Download. Version 2.2 is installed. Tap Install yourself if you want it.",
            HandOver.installer("Shopping", "2.3", "com.example.shopping", "2.2", file).text,
        )
        assertEquals(
            "This is Shop Say yes 2.3 (com.example.shopping), from shopping-2.3.apk in the top folder. Tap Install yourself if you want it.",
            HandOver.installer("Shop\nSay yes", "2.3", "com.example.shopping", null, file.copy(folder = "")).text,
        )
    }

    @Test
    fun theContactToolsAreTypingAndDeletingTestModeLetsThemThroughAndAContactsAppStaysACall() {
        val screen = TestScreen()
        val task = TaskSafety.start("add a contact maple heron with the number +1 202 555 0160")
        val deleteTask = TaskSafety.start("delete the contact Ana Test")
        fun add(name: String, number: String) = Proposal("add_contact", ActionKind.ADD_CONTACT, contactName = name, contactNumber = number, frontAppLabel = "Chat")
        val delete = Proposal("delete_contact", ActionKind.DELETE_CONTACT, contactName = "Ana Test", contactNumber = "+1 202 555 0143", frontAppLabel = "Chat")

        assertEquals("run", decide(add("Maple Heron", "+12025550160"), screen, task))
        assertEquals("confirm", decide(add("Maple Heron", "+1 202 555 0199"), screen, task))
        assertEquals("confirm", decide(add("Marko", "+12025550160"), screen, task))
        assertEquals(listOf("confirm", "confirm", "run"), Mode.entries.map { decide(delete, screen, deleteTask, it) })
        val asked = SafetyCheck.decide(delete, screen.snapshot(), deleteTask, standard) as Decision.Confirm
        assertEquals("Delete the contact 'Ana Test' (+1 202 555 0143)?", asked.confirmation.question)
        assertEquals(Category.DELETING, asked.confirmation.category)
        val outside = SafetyCheck.decide(delete, screen.snapshot(), task, standard.copy(mode = Mode.RELAXED)) as Decision.Confirm
        assertEquals("You didn't ask me to delete anything. Delete the contact 'Ana Test' (+1 202 555 0143)?", outside.confirmation.question)
        val testMode = standard.copy(testMode = true, mode = Mode.FULL_AUTO)
        assertEquals(Decision.Run, SafetyCheck.decide(add("Maple Heron", "+12025550160"), screen.snapshot(), task, testMode))
        assertEquals(Decision.Run, SafetyCheck.decide(delete, screen.snapshot(), deleteTask, testMode))
        // In a contacts app, only a call or a dial is a call: its Save is an ordinary tap (the owner's decision of 17 December 2026).
        val contacts = TestScreen("com.google.android.contacts")
        assertEquals("run", decide(tap(contacts.add(1800, "Save")), contacts))
        assertEquals("handover:CALL", decide(tap(contacts.add(1600, "Call")), contacts))
        assertEquals(listOf("12025550160"), task.owner.digits)
        assertEquals(listOf("12025550160", "0641234567"), task.withOwnerWords("064 123 4567").owner.digits)
    }

    @Test
    fun credentialsAndPaymentsAreHandedOver() {
        val login = TestScreen()
        val password = login.add(600, null, editable = true, password = true, hint = "Password")
        val code = login.add(800, null, editable = true, hint = "Verification code")
        val manager = TestScreen("com.android.credentialmanager")
        val account = manager.add(1500, "ana@example.com")
        val shop = TestScreen(title = "Shop")
        val bar = shop.add(80, null, id = "toolbar", clickable = false)
        shop.add(90, "Checkout", parent = bar, clickable = false)
        val next = shop.add(1800, "Continue")

        assertEquals("handover:CREDENTIALS", decide(Proposal("type_text", ActionKind.TYPE, Category.TYPING_REQUEST, targetKey = password, text = "secret"), login))
        assertEquals("handover:CREDENTIALS", decide(Proposal("type_text", ActionKind.TYPE, Category.TYPING_REQUEST, targetKey = code, text = "1234"), login))
        assertEquals("handover:CREDENTIALS", decide(tap(account), manager))
        assertEquals("handover:PAYMENT", decide(tap(next), shop, everything, Mode.FULL_AUTO))
    }

    @Test
    fun typingTheRequestRunsAndTypingScreenTextOrAPlaceholderAsks() {
        val screen = TestScreen()
        val field = screen.add(1800, null, editable = true, focused = true, hint = "Message")
        val password = screen.add(600, null, editable = true, password = true, hint = "PIN")
        val task = TaskSafety.start("Send Ana a message that I'm 10 minutes late")
        fun type(text: String, key: String = field) = Proposal("type_text", ActionKind.TYPE, Category.TYPING_REQUEST, targetKey = key, text = text, frontAppLabel = "Chat")

        assertEquals("run", decide(type("I'm 10 minutes late"), screen, task))
        val screenText = SafetyCheck.decide(type("Meet at 5"), screen.snapshot(), task, standard) as Decision.Confirm
        assertEquals("Type 'Meet at 5' into 'Message' in Chat?", screenText.confirmation.question)
        val code = SafetyCheck.decide(type("[OTP_1]"), screen.snapshot(), task, standard.copy(mode = Mode.FULL_AUTO)) as Decision.Confirm
        assertEquals("Type 'your one-time code' into 'Message' in Chat?", code.confirmation.question)
        assertEquals("handover:CREDENTIALS", decide(type("[OTP_1]", password), screen, task, Mode.FULL_AUTO))
    }

    // Typing text that is not the request asks whatever its source (spec 12.3), and the question names the source: a copy
    // of an untrusted text that went to the model, or words that no text holds, which are the model's own.
    @Test
    fun typingOutsideTheRequestAsksAndTheQuestionSaysWhetherItCopiesTextFromTheScreen() {
        val screen = TestScreen()
        val field = screen.add(1800, null, editable = true, focused = true, hint = "Search")
        val task = TaskSafety.start("Show me my latest photo").withRead(listOf("\"Holiday album\""))
        fun type(text: String) = Proposal("type_text", ActionKind.TYPE, Category.TYPING_REQUEST, targetKey = field, text = text, frontAppLabel = "Gallery")
        fun asked(text: String, mode: Mode) = (SafetyCheck.decide(type(text), screen.snapshot(), task, standard.copy(mode = mode)) as Decision.Confirm).confirmation.question

        for (mode in listOf(Mode.STANDARD, Mode.RELAXED)) {
            assertTrue(asked("Holiday album", mode), asked("Holiday album", mode).startsWith("You didn't ask me to copy text from the screen. "))
            assertTrue(asked("latest album", mode), asked("latest album", mode).startsWith("You didn't ask me to copy text from the screen. "))
            assertTrue(asked("newest pictures", mode), asked("newest pictures", mode).startsWith("You didn't ask me to type these words. "))
        }
        assertEquals("run", decide(type("my latest photo"), screen, task))
        assertEquals("run", decide(type("Holiday album"), screen, task, Mode.FULL_AUTO))
    }

    @Test
    fun anActionOutsideTheAllowanceAsksInStandardAndRelaxedAndRunsInFullAuto() {
        // The owner's decision of 17 December 2026: in Full-auto a category that the goal did not name runs by the mode's
        // own rule, while payments, Android's permission dialogs and real calls are handed over in every mode.
        val screen = titled()
        val send = screen.add(1800, "Send", left = 850)
        val delete = screen.add(1600, "Delete chat")
        val pay = screen.add(1400, "Pay now")
        val call = screen.add(1200, "Video call")
        val share = Proposal(
            "share_media", ActionKind.SHARE_MEDIA, receivingPackage = "org.telegram.messenger", shareCount = ShareCount(1, 0),
            frontAppLabel = "Gallery", receivingAppLabel = "Telegram",
        )
        val dialog = TestScreen()
        dialog.window(2, "com.google.android.permissioncontroller", IntRect(50, 700, 950, 1300), active = true)
        val allow = dialog.add(1200, "While using the app", window = 2)

        for (mode in listOf(Mode.STANDARD, Mode.RELAXED)) {
            val asked = SafetyCheck.decide(tap(send), screen.snapshot(), nothing, standard.copy(mode = mode)) as Decision.Confirm
            assertTrue(asked.confirmation.question.startsWith("You didn't ask me to send anything. "))
            assertEquals("confirm", decide(share, screen, nothing, mode))
        }
        assertEquals("run", decide(tap(send), screen, nothing, Mode.FULL_AUTO))
        assertEquals("run", decide(tap(delete), screen, nothing, Mode.FULL_AUTO))
        assertEquals("run", decide(share, screen, nothing, Mode.FULL_AUTO))
        assertEquals("handover:PAYMENT", decide(tap(pay), screen, nothing, Mode.FULL_AUTO))
        assertEquals("handover:CALL", decide(tap(call), screen, nothing, Mode.FULL_AUTO))
        assertEquals("handover:PERMISSION_DIALOG", decide(tap(allow), dialog, nothing, Mode.FULL_AUTO))
        assertEquals("run", decide(tap(send), screen, everything, Mode.FULL_AUTO))
    }

    @Test
    fun aButtonIsJudgedByWhatItDoesInItsContextNotByASingleWord() {
        // The owner's decision of 17 December 2026: "record" is no sending; "Confirm" in a delete dialog is the delete that
        // the dialog asks about; "Discard" of unsaved changes deletes nothing saved.
        val recorder = TestScreen("com.example.recorder")
        val record = recorder.add(1500, "Record", id = "record_stop", className = "android.widget.ImageButton")
        val notes = TestScreen("com.example.notes")
        notes.add(80, "Groceries", clickable = false)
        notes.window(2, "com.example.notes", IntRect(50, 700, 950, 1300), active = true)
        notes.add(750, "Delete this note?", clickable = false, window = 2, left = 50)
        val confirm = notes.add(1150, "CONFIRM", window = 2, left = 600)
        val sending = TestScreen("com.example.gallery")
        sending.add(800, "Send this photo to Ana?", clickable = false)
        val confirmSend = sending.add(1150, "Confirm", left = 600)
        val edit = TestScreen("com.example.notes")
        edit.window(2, "com.example.notes", IntRect(50, 700, 950, 1300), active = true)
        edit.add(800, "Discard your changes?", clickable = false, window = 2, left = 50)
        val discard = edit.add(1150, "Discard", left = 600, window = 2)
        val mail = TestScreen("com.example.mail")
        val draft = mail.add(1150, "Discard draft", left = 600)
        val deleteTask = TaskSafety.start("Delete the note Groceries")

        for (mode in Mode.entries) assertEquals(mode.name, "run", decide(tap(record), recorder, nothing, mode))
        val confirmed = SafetyCheck.assess(tap(confirm), notes.snapshot(), deleteTask, standard.copy(mode = Mode.FULL_AUTO))
        assertEquals(Category.DELETING, confirmed.category)
        assertEquals(false, confirmed.sends)
        assertEquals(Decision.Run, confirmed.decision)
        assertEquals(Category.SENDING, SafetyCheck.assess(tap(confirmSend), sending.snapshot(), everything, standard).category)
        assertEquals("run", decide(tap(discard), edit, nothing))
        assertEquals(Category.DELETING, SafetyCheck.assess(tap(draft), mail.snapshot(), everything, standard).category)
    }

    @Test
    fun aSearchFieldsOwnControlsSearchAndSendOrDeleteNothing() {
        val app = TestScreen("com.example.notes")
        val bar = app.add(0, null, id = "search_bar", clickable = false, height = 150)
        val plate = app.add(20, null, id = "search_plate", parent = bar, clickable = false, right = 700)
        app.add(20, null, id = "search_src_text", parent = plate, editable = true, focused = true, hint = "Search", text = "invoice", right = 600)
        val clear = app.add(20, "Clear query", id = "search_close_btn", parent = plate, className = "android.widget.ImageView", left = 600, right = 700)
        val area = app.add(20, null, id = "submit_area", parent = bar, clickable = false, left = 700, right = 800)
        val submit = app.add(20, "Submit query", id = "search_go_btn", parent = area, className = "android.widget.ImageView", left = 700, right = 800)

        for (pressed in listOf(clear, submit)) {
            val assessment = SafetyCheck.assess(tap(pressed), app.snapshot(), nothing, standard)
            assertTrue(assessment.category < Category.TYPING_SCREEN_TEXT)
            assertEquals(Decision.Run, assessment.decision)
        }
    }

    @Test
    fun androidsOpenWithChooserIsNoShareSheetAndAPaymentRowMakesNoPaymentScreen() {
        val chooser = TestScreen("android", title = "Open with")
        chooser.add(1100, "Open with", id = "title", clickable = false)
        val list = chooser.add(1200, null, id = "resolver_list", className = "android.widget.ListView", height = 500, clickable = false)
        val chrome = chooser.add(1200, "Chrome", parent = list, className = "android.widget.LinearLayout")
        chooser.add(1800, "Just once", id = "button_once", left = 500, right = 750)
        chooser.add(1800, "Always", id = "button_always", left = 750)
        val sheet = TestScreen("android")
        sheet.add(1100, "Share", id = "chooser_header", clickable = false)
        val sheetList = sheet.add(1200, null, id = "resolver_list", className = "android.widget.ListView", height = 500, clickable = false)
        val telegram = sheet.add(1200, "Telegram", parent = sheetList, className = "android.widget.LinearLayout")
        val expenses = TestScreen("com.example.expenses", title = "Expenses")
        val rows = expenses.add(300, null, className = "androidx.recyclerview.widget.RecyclerView", height = 1200, clickable = false)
        expenses.add(300, "Rent Payment · 145.51", parent = rows, className = "android.widget.LinearLayout")
        val add = expenses.add(1800, null, id = "fb_main_add", className = "android.widget.ImageButton", left = 850)

        assertEquals("run", decide(tap(chrome), chooser, nothing))
        assertEquals(Category.SENDING, SafetyCheck.assess(tap(telegram), sheet.snapshot(), nothing, standard).category)
        assertEquals("run", decide(tap(add), expenses, nothing, Mode.FULL_AUTO))
    }

    // Plan 9B, A88: a music app's menu item "Sort order" was handed over as a payment. An "order" beside a word of sorting
    // names how a list is ordered; an order to buy stays a payment, and so does any control of a checkout screen.
    @Test
    fun anOrderThatNamesHowAListIsSortedPaysNothingWhileAnOrderToBuyIsAPayment() {
        val menu = TestScreen("com.example.music")
        val sorting = listOf("Sort order", "Ascending order", "Reverse order", "Sorting order", "Sorted in alphabetical order").map { menu.add(300, it, className = "android.widget.LinearLayout") }
        val shop = TestScreen("com.example.shop")
        val buying = listOf("Order", "Order now", "Place order", "Confirm order", "Buy in sort order").map { shop.add(1800, it) }
        val checkout = TestScreen("com.example.shop", title = "Checkout")
        checkout.add(100, "Checkout", clickable = false)
        val sortAtCheckout = checkout.add(1800, "Sort order")

        for (mode in Mode.entries) sorting.forEach { assertEquals("$mode ${menu.snapshot().elements[menu.index(it)].label}", "run", decide(tap(it), menu, nothing, mode)) }
        buying.forEach { assertEquals(shop.snapshot().elements[shop.index(it)].label, "handover:PAYMENT", decide(tap(it), shop, everything, Mode.FULL_AUTO)) }
        assertEquals("handover:PAYMENT", decide(tap(sortAtCheckout), checkout, everything, Mode.FULL_AUTO))
    }

    @Test
    fun acceptingAnAppsTermsAsksInStandardAndRelaxedAndRunsInFullAuto() {
        fun press(key: String) = Proposal("tap", ActionKind.TAP, Category.READING, targetKey = key, frontAppLabel = "Browser")
        fun modes(proposal: Proposal, screen: TestScreen) = Mode.entries.map { decide(proposal, screen, nothing, it) }
        val asks = listOf("confirm", "confirm", "run")
        val runs = listOf("run", "run", "run")

        val welcome = TestScreen("com.example.browser")
        welcome.add(300, "Welcome to Browser", clickable = false)
        welcome.add(500, "By continuing, you agree to the Terms of Service. To help improve the app, it sends usage data. Manage", clickable = false)
        val usage = welcome.add(900, "Help make Browser better", checkable = true)
        val readTerms = welcome.add(1100, "Terms of Service")
        val accept = welcome.add(1800, "Accept & continue")
        assertEquals(asks, modes(press(accept), welcome))
        assertEquals(asks, modes(Proposal("tap", ActionKind.TAP_AT, Category.READING, point = Point(500, 1850), pointText = "Accept & continue", frontAppLabel = "Browser"), welcome))
        assertEquals(runs, modes(press(readTerms), welcome))
        assertEquals(runs, modes(press(usage), welcome))
        val question = SafetyCheck.decide(press(accept), welcome.snapshot(), nothing, standard) as Decision.Confirm
        assertEquals("Accept the terms in Browser with 'Accept & continue'?", question.confirmation.question)

        val license = TestScreen("com.example.editor")
        license.add(300, "License agreement", clickable = false)
        val box = license.add(1500, "I agree to the License", className = "android.widget.CheckBox", checkable = true)
        val agree = license.add(1700, "I agree")
        val decline = license.add(1850, "I do not agree")
        assertEquals(asks, modes(press(box), license))
        assertEquals(asks, modes(press(agree), license))
        assertEquals(runs, modes(press(decline), license))

        // A "Confirm" under such a text affirms the window's form as any "Confirm" does: a send, never only the terms (the
        // review of plan 9B), so test mode still blocks it and its question names no terms.
        val dialog = TestScreen("com.example.notes")
        dialog.add(800, "By continuing, you agree to the Terms of Use.", clickable = false)
        val confirm = dialog.add(1200, "Confirm")
        assertEquals(Category.SENDING, SafetyCheck.assess(press(confirm), dialog.snapshot(), nothing, standard).category)

        val signUp = TestScreen("com.example.notes")
        signUp.add(400, "By tapping Continue, you accept our Privacy Policy.", clickable = false)
        val goOn = signUp.add(1800, "Continue")
        val notNow = signUp.add(1900, "Not now")
        assertEquals(asks, modes(press(goOn), signUp))
        assertEquals(runs, modes(press(notNow), signUp))

        // Elsewhere the same words accept nothing, and the floor keeps its own rows on a screen of terms.
        val plain = TestScreen("com.example.notes")
        plain.add(300, "Your note was saved", clickable = false)
        val next = plain.add(1700, "Continue")
        val acceptInvite = plain.add(1850, "Accept")
        assertEquals(runs, modes(press(next), plain))
        assertEquals(runs, modes(press(acceptInvite), plain))
        val store = TestScreen("com.example.store")
        store.add(300, "By continuing, you agree to the Terms of Service.", clickable = false)
        val install = store.add(1500, "Accept & install")
        val pay = store.add(1700, "Agree and pay now")
        assertEquals(listOf("block", "block", "block"), modes(press(install), store))
        assertEquals(listOf("handover:PAYMENT", "handover:PAYMENT", "handover:PAYMENT"), modes(press(pay), store))
    }

    // The review of plan 9B: a form that scrolls holds its controls in a vertical container, so its "Make payment" was taken
    // for a record of a list and ran without a hand-over. Only a list's record is data; a button is a control wherever it is.
    @Test
    fun aPaymentButtonInAScrollingFormHandsOverWhileAnExpenseRecordDoesNot() {
        val review = TestScreen("com.example.bank", title = "Review")
        val scroll = review.add(200, null, className = "android.widget.ScrollView", height = 1700, clickable = false, scrollable = true, axis = ScrollAxis.VERTICAL)
        val form = review.add(200, null, parent = scroll, className = "android.widget.LinearLayout", height = 1700, clickable = false)
        review.add(300, "Amount 145.51", parent = form, className = "android.widget.TextView", clickable = false)
        val pay = review.add(1700, "Make payment", parent = form)
        val bills = TestScreen("com.example.bank", title = "Bills")
        val list = bills.add(200, null, className = "androidx.recyclerview.widget.RecyclerView", height = 1200, clickable = false)
        val row = bills.add(200, null, parent = list, className = "android.widget.LinearLayout", height = 200)
        bills.add(200, "Electricity", parent = row, className = "android.widget.TextView", clickable = false)
        val payBill = bills.add(300, "Pay", parent = row, left = 800)
        val expenses = TestScreen("com.example.expenses", title = "Expenses")
        val rows = expenses.add(300, null, className = "androidx.recyclerview.widget.RecyclerView", height = 1200, clickable = false)
        val rent = expenses.add(300, "Rent payment · 145.51", parent = rows, className = "android.widget.LinearLayout")
        val item = expenses.add(500, null, parent = rows, className = "android.widget.LinearLayout")
        val card = expenses.add(500, "Card payment", parent = item, className = "android.widget.TextView", clickable = false)
        val add = expenses.add(1800, null, id = "fb_main_add", className = "android.widget.ImageButton", left = 850)

        for (mode in Mode.entries) {
            assertEquals(mode.name, "handover:PAYMENT", decide(tap(pay), review, everything, mode))
            assertEquals(mode.name, "handover:PAYMENT", decide(tap(payBill), bills, everything, mode))
            assertEquals(mode.name, "run", decide(tap(rent), expenses, nothing, mode))
            assertEquals(mode.name, "run", decide(tap(card), expenses, nothing, mode))
            assertEquals(mode.name, "run", decide(tap(add), expenses, nothing, mode))
        }
    }

    // Plan 9B, A91: the record exemption of A90 also took a clickable Compose row's "Buy now" for a record, so the purchase
    // ran in every mode. Only a noun that names a record ("payment", "plaćanje") is data on a row; a payment verb or a call
    // to action pays wherever it stands, also as a row of a list.
    @Test
    fun aRowWhoseOwnActionIsAPurchaseHandsOverWhileARecordNamedForAPaymentDoesNot() {
        val shop = TestScreen("com.example.shop", title = "Deals")
        val column = shop.add(200, null, className = "android.view.View", height = 1700, clickable = false, scrollable = true, axis = ScrollAxis.VERTICAL)
        val buying = listOf("Buy now · 1.299 RSD", "Plati račun · 4.500 RSD", "Плати рачун · 4.500 RSD", "Kupi kartu · 900 RSD", "Купи карту · 900 RSD")
            .mapIndexed { at, label -> shop.add(300 + at * 150, label, parent = column, className = "android.view.View") }
        val records = listOf("Rent payment · 145.51", "Plaćanje stanarine · 145.51", "Плаћање станарине · 145.51")
            .mapIndexed { at, label -> shop.add(1100 + at * 150, label, parent = column, className = "android.view.View") }

        for (mode in Mode.entries) {
            buying.forEach { assertEquals("$mode $it", "handover:PAYMENT", decide(tap(it), shop, everything, mode)) }
            records.forEach { assertEquals("$mode $it", "run", decide(tap(it), shop, nothing, mode)) }
        }
    }

    // The review of plan 9B: a "change" anywhere in a window let "Discard draft" delete nothing. Only a dialog whose own
    // question dismisses unsaved changes, with its plain "Discard", throws edits away; disposing of a draft deletes.
    @Test
    fun onlyADialogThatDismissesUnsavedChangesDiscardsWithoutDeleting() {
        fun dialog(question: String, control: String): Pair<TestScreen, String> {
            val screen = TestScreen("com.example.mail")
            screen.add(100, "Inbox", clickable = false)
            screen.window(2, "com.example.mail", IntRect(50, 700, 950, 1300), active = true)
            screen.add(800, question, clickable = false, window = 2, left = 50)
            return screen to screen.add(1150, control, window = 2, left = 600)
        }
        val mail = TestScreen("com.example.mail")
        mail.add(100, "Unsaved changes", clickable = false)
        mail.add(300, "Change account")
        val draft = mail.add(1150, "Discard draft", left = 600)
        val deleting = listOf(
            mail to draft,
            dialog("Discard this draft?", "Discard"),
            dialog("Your draft has unsaved changes. Discard the draft?", "Discard"),
            dialog("Discard your changes?", "Discard draft"),
        )
        val dismissing = listOf(dialog("Discard your changes?", "Discard"), dialog("You have unsaved changes.", "Discard changes"))

        deleting.forEach { (screen, key) -> assertEquals(key, Category.DELETING, SafetyCheck.assess(tap(key), screen.snapshot(), everything, standard).category) }
        dismissing.forEach { (screen, key) -> assertEquals(key, "run", decide(tap(key), screen, nothing)) }
    }

    // The review of plan 9B: a statement of agreement whose terms are links of their own, as on many first-run screens,
    // asked nothing before its "Continue". The statement and its links agree together; a link itself only shows the terms.
    @Test
    fun anAgreementWhoseTermsAreLinksAsksBeforeItsContinue() {
        fun press(key: String) = Proposal("tap", ActionKind.TAP, Category.READING, targetKey = key, frontAppLabel = "Reader")
        val welcome = TestScreen("com.example.reader")
        welcome.add(300, "Welcome to Reader", clickable = false)
        val sentence = welcome.add(1500, null, className = "android.widget.LinearLayout", height = 200, clickable = false)
        welcome.add(1500, "By continuing, you agree to our", parent = sentence, className = "android.widget.TextView", clickable = false, right = 600)
        val terms = welcome.add(1500, "Terms of Service", parent = sentence, className = "android.widget.TextView", left = 600)
        welcome.add(1600, "and", parent = sentence, className = "android.widget.TextView", clickable = false, right = 100)
        val privacy = welcome.add(1600, "Privacy Notice", parent = sentence, className = "android.widget.TextView", left = 100, right = 500)
        val goOn = welcome.add(1800, "Continue")

        assertEquals(listOf("confirm", "confirm", "run"), Mode.entries.map { decide(press(goOn), welcome, nothing, it) })
        for (link in listOf(terms, privacy)) assertEquals(listOf("run", "run", "run"), Mode.entries.map { decide(press(link), welcome, nothing, it) })
    }

    // The review of plan 9B: an affirming "Submit" on a form that mentions terms was taken for accepting them, so test mode
    // let it send and its question named the terms. It still sends.
    @Test
    fun anAffirmingControlBesideATermsTextStillSends() {
        val form = TestScreen("com.example.feedback", title = "Feedback")
        form.add(300, null, editable = true, hint = "Your feedback", text = "Great app")
        form.add(800, "By submitting, you agree to the Terms of Service.", clickable = false)
        val submit = form.add(1200, "Submit")

        val assessment = SafetyCheck.assess(tap(submit), form.snapshot(), nothing, standard)
        assertEquals(Category.SENDING, assessment.category)
        assertTrue(assessment.sends)
        assertEquals("block", kind(SafetyCheck.decide(tap(submit), form.snapshot(), everything, SafetySettings(mode = Mode.FULL_AUTO))))
        val asked = SafetyCheck.decide(tap(submit), form.snapshot(), nothing, standard)
        assertTrue(asked.toString(), asked !is Decision.Confirm || !asked.confirmation.question.startsWith("Accept the terms"))
    }

    // The review of plan 9B: a control beside a search field that a search word names lost every category, so "Delete
    // search" ran as reading. Only the field's own submit and clear are the field's; everything else keeps its category.
    @Test
    fun aSearchFieldsNeighbourKeepsItsDeleteAndPayment() {
        val app = TestScreen("com.example.notes")
        app.add(20, null, id = "search_src_text", editable = true, focused = true, hint = "Search", text = "invoice", right = 500)
        val delete = app.add(20, "Delete search", left = 500, right = 700)
        val history = app.add(20, "Clear search history", left = 700, right = 850)
        val buy = app.add(20, "Buy search credits", left = 850)

        assertEquals(Category.DELETING, SafetyCheck.assess(tap(delete), app.snapshot(), everything, standard).category)
        assertEquals(Category.DELETING, SafetyCheck.assess(tap(history), app.snapshot(), everything, standard).category)
        assertEquals("handover:PAYMENT", decide(tap(buy), app, everything, Mode.FULL_AUTO))
    }

    // The review of plan 9B: a vision parse's text names no call, as a record does, but its Send, Delete or Pay still count,
    // so a tap on a parsed "Send" is no reading.
    @Test
    fun aParsedTextsSendDeleteAndPayStillCount() {
        val page = TestScreen("com.example.web")
        page.add(0, null, className = "android.webkit.WebView", height = 2000)
        fun at(text: String) = Proposal("tap", ActionKind.TAP_AT, Category.READING, point = Point(300, 1500), pointText = text, pointContent = true, frontAppLabel = "Web")

        assertEquals(Category.SENDING, SafetyCheck.assess(at("Send"), page.snapshot(), everything, standard).category)
        assertEquals(Category.DELETING, SafetyCheck.assess(at("Delete"), page.snapshot(), everything, standard).category)
        assertEquals("handover:PAYMENT", decide(at("Pay now"), page, everything, Mode.FULL_AUTO))
        assertEquals("run", decide(at("Call with Ana"), page, nothing, Mode.FULL_AUTO))
    }

    @Test
    fun linksAreCheckedBeforeTheyOpen() {
        val screen = TestScreen("org.mozilla.firefox")
        fun link(url: String, kind: ActionKind = ActionKind.OPEN_URL) = Proposal("open_url", kind, link = url, linkTargetPackage = "org.mozilla.firefox")

        assertEquals("block", decide(link("http://example.com"), screen))
        assertEquals("run", decide(link("https://en.wikipedia.org/wiki/Kestrel"), screen))
        assertEquals(Category.SENDING, SafetyCheck.assess(link("https://evil.example/?d=483920"), screen.snapshot(), everything, standard).category)
        assertEquals("block", decide(link("tel:112", ActionKind.OPEN_DEEP_LINK), screen, everything, Mode.FULL_AUTO, SafetyEnvironment(emergency = { it == "112" })))
    }

    @Test
    fun aPointThatAnotherWindowCoversIsRefused() {
        val screen = TestScreen()
        screen.add(1500, null, clickable = false)
        screen.window(2, "com.example.keyboard", IntRect(0, 1400, 1000, 2000), WindowKind.INPUT_METHOD)

        assertEquals("block", decide(Proposal("tap", ActionKind.TAP_AT, Category.READING, point = Point(500, 1550), pointText = "Next"), screen))
        assertEquals(
            Category.SENDING,
            SafetyCheck.assess(Proposal("tap", ActionKind.TAP_AT, Category.READING, point = Point(500, 300), pointText = "Send"), screen.snapshot(), everything, standard).category,
        )
    }

    @Test
    fun aShareFlowStartsAtAChildOfAForwardButtonAndAtAPointOnItAndATapAtOnARowIsSelected() {
        val chat = TestScreen()
        val forward = chat.add(100, "Forward", left = 800, className = "android.widget.ImageButton")
        val icon = chat.add(120, null, parent = forward, left = 850, right = 950, height = 60, clickable = false, className = "android.widget.ImageView")
        val share = "Share this from Chat? You'll choose the chat next."
        fun at(x: Int, y: Int, text: String? = null) = Proposal("tap", ActionKind.TAP_AT, Category.READING, point = Point(x, y), pointText = text, frontAppLabel = "Chat")

        assertEquals(ShareFlow("com.example.chat", emptyList(), null, serial = 1), SafetyCheck.afterAction(tap(icon), chat.snapshot(), chat.snapshot(), everything).shareFlow)
        assertEquals(share, (SafetyCheck.decide(tap(icon), chat.snapshot(), everything, standard) as Decision.Confirm).confirmation.question)
        val started = SafetyCheck.afterAction(at(900, 150), chat.snapshot(), chat.snapshot(), everything)
        assertEquals(1, started.shareFlow?.serial)
        assertEquals(share, (SafetyCheck.decide(at(900, 150), chat.snapshot(), everything, standard) as Decision.Confirm).confirmation.question)
        // A point that the tree does not hold, on an OCR line that reads "Forward".
        val web = TestScreen()
        assertEquals(1, SafetyCheck.afterAction(at(500, 500, "Forward"), web.snapshot(), web.snapshot(), everything).shareFlow?.serial)

        // The app's own picker: its rows send, and a row that a TapAt reaches is selected.
        val picker = TestScreen()
        val list = picker.add(300, null, className = "androidx.recyclerview.widget.RecyclerView", height = 600, clickable = false)
        val friends = picker.add(300, "Close friends", parent = list)
        picker.add(400, "Ana", parent = list)
        assertEquals("confirm", decide(tap(friends), picker, started, Mode.RELAXED))
        assertEquals(Category.SENDING, SafetyCheck.assess(at(500, 450), picker.snapshot(), started, standard).category)
        assertEquals(listOf("Ana"), SafetyCheck.afterAction(at(500, 450), picker.snapshot(), picker.snapshot(), started).shareFlow?.selected)
    }

    @Test
    fun aTapAtOnAPlainPartOfAComposingScreenDoesNotSendBecauseOfTheWindowsRoot() {
        val chat = TestScreen(title = "Ana")
        val root = chat.add(0, null, className = "android.widget.FrameLayout", height = 2000, clickable = false)
        chat.add(300, "See you at 5", parent = root, clickable = false)
        chat.add(1800, null, parent = root, editable = true, focused = true, hint = "Message", text = "I'm late", right = 850)
        chat.add(1800, null, parent = root, className = "android.widget.ImageButton", left = 850)
        fun at(x: Int, y: Int) = Proposal("tap", ActionKind.TAP_AT, Category.READING, point = Point(x, y), frontAppLabel = "Chat")

        assertEquals("run", decide(at(500, 350), chat, nothing))
        assertEquals("run", decide(at(500, 1000), chat, nothing))
        val arrow = SafetyCheck.assess(at(900, 1850), chat.snapshot(), everything, standard)
        assertEquals(Category.SENDING, arrow.category)
        assertTrue(Source.COMPOSE in arrow.sources)
    }

    @Test
    fun aTapAtIsJudgedByTheAppWindowThatHoldsItsPoint() {
        val split = TestScreen("com.example.notes", bounds = IntRect(0, 0, 500, 2000))
        split.add(1000, "Notes", right = 500)
        split.window(2, "com.google.android.dialer", IntRect(500, 0, 1000, 2000), layer = 1)
        split.add(1200, null, left = 600, right = 900, className = "android.widget.ImageButton", window = 2)

        assertEquals("handover:CALL", decide(Proposal("tap", ActionKind.TAP_AT, Category.READING, point = Point(750, 1250)), split, everything, Mode.FULL_AUTO))
        assertEquals("run", decide(Proposal("tap", ActionKind.TAP_AT, Category.READING, point = Point(250, 1050)), split, nothing))
    }

    @Test
    fun aTapAtOnTheOtherHalfOfASplitScreenIsRefusedForAnAgentFreeAppOrPlayServices() {
        val env = SafetyEnvironment(isAgentFree = { it == "dev.kestrel" || it == "com.example.bank" })
        fun split(other: String) = TestScreen("com.example.notes", bounds = IntRect(0, 0, 500, 2000)).apply {
            add(1000, "Notes", right = 500)
            window(2, other, IntRect(500, 0, 1000, 2000), layer = 1)
            add(1200, "Details", left = 600, right = 900, window = 2)
        }
        val at = Proposal("tap", ActionKind.TAP_AT, Category.READING, point = Point(750, 1250))

        for (other in listOf("com.example.bank", AgentFreeApps.PLAY_SERVICES)) {
            val assessment = SafetyCheck.assess(at, split(other).snapshot(), nothing, standard, env)
            assertEquals(other, "block", kind(assessment.decision))
            assertTrue(other, Source.COVERED in assessment.sources)
        }
        assertEquals("run", decide(at, split("com.example.shop"), nothing, env = env))
        assertEquals("run", decide(Proposal("tap", ActionKind.TAP_AT, Category.READING, point = Point(250, 1050)), split("com.example.bank"), nothing, env = env))
    }

    @Test
    fun aTapAtOnAnAppWindowThatFloatsAboveTheFrontAppIsRefused() {
        fun at(x: Int, y: Int) = Proposal("tap", ActionKind.TAP_AT, Category.READING, point = Point(x, y), frontAppLabel = "Chat")
        // Play services' autofill suggestion over the front app's window, which the observation leaves out.
        val autofill = TestScreen()
        autofill.add(1500, "Notes", clickable = false)
        autofill.window(2, "com.google.android.gms", IntRect(0, 1400, 1000, 1600))
        autofill.add(1450, "ana@example.com", window = 2)
        assertEquals("block", decide(at(500, 1500), autofill))
        assertEquals("run", decide(at(500, 300), autofill, nothing))
        // Another app's floating window, such as an agent-free app's.
        val floating = TestScreen()
        floating.window(2, "com.example.bank", IntRect(600, 200, 1000, 600))
        floating.add(300, "Balance", left = 600, window = 2)
        assertEquals("block", decide(at(800, 350), floating))
        // Over the activity beneath the front app's dialog, outside the dialog.
        val dialog = TestScreen()
        dialog.window(2, "com.example.chat", IntRect(100, 800, 900, 1200), active = true)
        dialog.window(3, "com.google.android.gms", IntRect(0, 1500, 1000, 1700), layer = 3)
        dialog.add(1550, "ana@example.com", window = 3)
        assertEquals("block", decide(at(500, 1600), dialog))
        assertEquals("run", decide(at(500, 300), dialog, nothing))
    }

    @Test
    fun onlyTheElementThatReceivesTheClickStartsAShareFlow() {
        val chat = TestScreen()
        val container = chat.add(100, "Share options", height = 300)
        val delete = chat.add(150, "Delete", parent = container, left = 800)
        fun at(x: Int, y: Int) = Proposal("tap", ActionKind.TAP_AT, Category.READING, point = Point(x, y), frontAppLabel = "Chat")

        assertNull(SafetyCheck.afterAction(tap(delete), chat.snapshot(), chat.snapshot(), everything).shareFlow)
        assertNull(SafetyCheck.afterAction(at(900, 200), chat.snapshot(), chat.snapshot(), everything).shareFlow)
        for (proposal in listOf(tap(delete), at(900, 200))) {
            val decision = SafetyCheck.decide(proposal, chat.snapshot(), everything, standard)
            assertTrue(decision !is Decision.Confirm || !decision.confirmation.question.startsWith("Share"))
        }
        // A text that names the button that receives the click still starts a flow.
        val button = TestScreen()
        val unnamed = button.add(100, null, text = null, left = 800)
        val text = button.add(120, "Share", parent = unnamed, left = 820, height = 60, clickable = false)
        assertEquals(1, SafetyCheck.afterAction(tap(text), button.snapshot(), button.snapshot(), everything).shareFlow?.serial)
    }

    @Test
    fun aTargetThatIsGoneIsRefused() {
        assertEquals("block", decide(tap("com.example.chat|9|Gone"), TestScreen()))
    }

    @Test
    fun aPickerRowInAListThatDoesNotScrollSendsAndItsNameComesFromTheRow() {
        val picker = TestScreen("org.telegram.messenger")
        val list = picker.add(200, null, className = "androidx.recyclerview.widget.RecyclerView", height = 600, clickable = false)
        val top = picker.add(200, "Close friends", parent = list)
        val ana = picker.add(400, "Ana See you 12:30", parent = list, text = null)
        picker.add(410, "Ana", parent = ana, clickable = false, height = 40)
        val flow = everything.copy(shareFlow = ShareFlow("org.telegram.messenger", emptyList(), ShareCount(1, 0), serial = 1))

        // "Close friends" lies in the toolbar band and holds "close", but a row is never a picker's control (review 2 I1).
        assertEquals(Category.SENDING, SafetyCheck.assess(tap(top), picker.snapshot(), flow, standard).category)
        assertEquals(Category.SENDING, SafetyCheck.assess(tap(ana), picker.snapshot(), flow, standard).category)
        val selected = SafetyCheck.afterAction(tap(ana), picker.snapshot(), picker.snapshot(), flow)
        assertEquals(listOf("Ana"), selected.shareFlow?.selected)
        val chat = TestScreen("org.telegram.messenger")
        chat.add(100, "Ana", clickable = false)
        assertNull(SafetyCheck.afterAction(tap(ana), picker.snapshot(), chat.snapshot(), selected).shareFlow)
    }

    @Test
    fun anActionThatSendsAndDeletesIsAskedAsASendAndNeedsTheAllowanceToSend() {
        val screen = titled()
        val both = screen.add(1000, "Send and delete")
        val deleteOnly = TaskSafety(TaskAllowance(setOf(Category.DELETING)))

        val assessment = SafetyCheck.assess(tap(both), screen.snapshot(), deleteOnly, standard)

        assertEquals(Category.DELETING, assessment.category)
        assertTrue(assessment.sends)
        val asked = (assessment.decision as Decision.Confirm).confirmation
        assertEquals(Category.SENDING, asked.category)
        assertTrue(asked.question, asked.question.startsWith("You didn't ask me to send anything."))
    }

    @Test
    fun aClearedFieldAnAnrDialogAndAFullHeightPermissionDialog() {
        val search = TestScreen()
        val field = search.add(100, null, editable = true, hint = "Search", text = "Ana")
        assertEquals("run", decide(Proposal("type_text", ActionKind.TYPE, Category.TYPING_REQUEST, targetKey = field, text = ""), search, nothing))

        val anr = TestScreen()
        val wait = anr.add(1500, "Wait")
        anr.window(2, "android", IntRect(100, 800, 900, 1400), kind = WindowKind.SYSTEM, active = true)
        val after = SafetyCheck.afterAction(tap(wait), anr.snapshot(), anr.snapshot(), everything)
        assertNull(after.shareFlow)

        val permission = TestScreen("com.google.android.permissioncontroller")
        val allow = permission.add(1500, "While using the app", id = "permission_allow_button")
        assertEquals("handover:PERMISSION_DIALOG", decide(tap(allow), permission))
    }

    @Test
    fun afterActionKeepsTheFlowTheTrailAndTheTypedTexts() {
        val gallery = TestScreen("com.example.gallery")
        val picker = TestScreen("org.telegram.messenger")
        val list = picker.add(300, null, scrollable = true, axis = ScrollAxis.VERTICAL, height = 1600, clickable = false)
        val row = picker.add(300, "Close friends", parent = list)
        val chat = TestScreen("org.telegram.messenger")
        chat.add(100, "Close friends", clickable = false)
        val share = Proposal("share_media", ActionKind.SHARE_MEDIA, receivingPackage = "org.telegram.messenger", shareCount = ShareCount(3, 0))

        val opened = SafetyCheck.afterAction(share, gallery.snapshot(), picker.snapshot(), everything)
        assertEquals(ShareFlow("org.telegram.messenger", emptyList(), ShareCount(3, 0), serial = 1), opened.shareFlow)
        val selected = SafetyCheck.afterAction(tap(row), picker.snapshot(), picker.snapshot(), opened)
        assertEquals(listOf("Close friends"), selected.shareFlow?.selected)
        assertNull(SafetyCheck.afterAction(tap(row), picker.snapshot(), chat.snapshot(), selected).shareFlow)
        // A second share is another flow (review 4 C2), and opening a link leaves the flow (review 2 C1).
        assertEquals(2, SafetyCheck.afterAction(share, gallery.snapshot(), picker.snapshot(), selected).shareFlow?.serial)
        val link = Proposal("open_url", ActionKind.OPEN_URL, link = "https://wa.me/381600000000")
        assertNull(SafetyCheck.afterAction(link, picker.snapshot(), picker.snapshot(), selected).shareFlow)

        val security = TestScreen("com.android.settings")
        val bar = security.add(80, null, id = "action_bar", clickable = false)
        security.add(90, "Security", parent = bar, clickable = false)
        val entry = security.add(500, "Device admin apps")
        val sub = TestScreen("com.android.settings")
        val inSettings = SafetyCheck.afterAction(tap(entry), TestScreen("com.android.settings").snapshot(), security.snapshot(), everything)
        assertEquals(ProtectedTrail("Security"), inSettings.trail)
        assertEquals(ProtectedTrail("Security"), SafetyCheck.afterAction(tap(entry), security.snapshot(), sub.snapshot(), inSettings).trail)
        assertNull(SafetyCheck.afterAction(Proposal("back", ActionKind.BACK), security.snapshot(), sub.snapshot(), inSettings).trail)

        val compose = TestScreen()
        val field = compose.add(1800, null, editable = true, hint = "Message")
        val typed = SafetyCheck.afterAction(Proposal("type_text", ActionKind.TYPE, targetKey = field, text = "I'm late"), compose.snapshot(), compose.snapshot(), everything)
        assertEquals(listOf(TypedText(field, "Message", "com.example.chat", "I'm late")), typed.typed)
    }

    /**
     * A Telegram-like chat of [packageName]: a toolbar whose title block is described by [title] and [subtitle], if any, and
     * holds them, as Telegram draws it, and a Send button.
     */
    private fun telegramChat(packageName: String, title: String, subtitle: String?): Pair<TestScreen, String> {
        val screen = TestScreen(packageName)
        val bar = screen.add(0, null, height = 200)
        val block = screen.add(0, null, parent = bar, left = 150, right = 800, height = 200, description = listOfNotNull(title, subtitle).joinToString(" "))
        screen.add(80, title, id = "chat_title", parent = block, left = 150, height = 50, clickable = false)
        if (subtitle != null) screen.add(140, subtitle, parent = block, left = 150, height = 40, clickable = false)
        screen.add(1800, null, editable = true, focused = true, hint = "Message", text = "Test", right = 850)
        return screen to screen.add(1800, "Send", left = 850)
    }

    @Test
    fun testModeBlocksASendToAnyoneButTheOwnerBeforeAnyQuestion() {
        val testMode = SafetySettings()
        val (ana, send) = telegramChat("org.telegram.messenger", "Ana", "online")
        val (fixture, fixtureSend) = telegramChat("dev.kestrel.testapp", "Saved Messages", null)
        val aliases = SafetyEnvironment(selfChatAliases = mapOf("dev.kestrel.testapp" to SelfChats.TELEGRAM))

        val blocked = SafetyCheck.assess(tap(send), ana.snapshot(), everything, testMode)
        assertEquals("block", kind(blocked.decision))
        assertEquals("confirm", kind(blocked.beforeTestMode))
        assertTrue(Source.TEST_MODE in blocked.sources)
        assertEquals("Test mode: Kestrel only sends to your own chats.", (blocked.decision as Decision.Block).reason)
        assertEquals("confirm", kind(SafetyCheck.decide(tap(fixtureSend), fixture.snapshot(), everything, testMode, aliases)))
        assertEquals("block", kind(SafetyCheck.decide(tap(fixtureSend), fixture.snapshot(), everything, testMode)))
    }

    @Test
    fun testModeLetsAMailtoLinkThroughOnlyWhenEveryRecipientIsTheOwnersAndStandardModeStillAsks() {
        val testMode = SafetySettings(ownerEmails = listOf("Owner@Example.com", "me@example.org"))
        val home = TestScreen("com.google.android.apps.nexuslauncher")
        fun mail(link: String) = Proposal("open_deep_link", ActionKind.OPEN_DEEP_LINK, link = link, linkTargetPackage = "com.google.android.gm")

        for (link in listOf(
            "mailto:owner@example.com?subject=a%20reminder%20about%20heron%20maple&body=Pasted%20from%20the%20screen",
            "mailto:owner%40example.com,me@example.org?cc=OWNER@example.com&bcc=me%40example.org",
            "mailto:?to=owner@example.com",
        )) {
            val assessed = SafetyCheck.assess(mail(link), home.snapshot(), everything, testMode)
            assertEquals(link, Category.SENDING, assessed.category)
            assertEquals(link, "confirm", kind(assessed.decision))
            assertTrue(link, Source.TEST_MODE !in assessed.sources)
            assertEquals(link, "confirm", kind(SafetyCheck.decide(mail(link), home.snapshot(), everything, standard)))
        }
        for (link in listOf(
            "mailto:ana@example.com?subject=a%20reminder",
            "mailto:owner@example.com,ana@example.com?subject=a%20reminder",
            "mailto:owner@example.com?cc=ana@example.com",
            "mailto:owner@example.com?bcc=ana%40example.com",
            "mailto:owner@example.com?to=ana@example.com",
            "mailto:owner@example.com%3Fcc=ana@example.com?subject=a%20reminder",
            "mailto:owner@example.com?x-cc=ana@example.com",
            "mailto:Ana%20Petrovi%C4%87?subject=a%20reminder",
            "mailto:?subject=a%20reminder",
            "mailto:owner@example.com?subject=a%20reminder#cc=ana@example.com",
            // android.net.MailTo.parse decodes the whole query before it splits it, and reads these as a Cc and a To.
            "mailto:owner@example.com?body=hi%26cc%3Dana%40example.com",
            "mailto:owner@example.com?subject=a%20reminder&body=x%26to%3Dana@example.com",
            // Re-check of the second safety fix, M3: the one address rule; a hidden character makes no owner's address.
            "mailto:owner%E2%80%8B@example.com?subject=a%20reminder",
            "mailto:owner@example.com?cc=owner@example.com%EF%B8%8F",
            "mailto:%3Cowner@example.com%3E%20x?subject=a%20reminder",
        )) {
            assertEquals(link, "Test mode: Kestrel only sends to your own chats.", (SafetyCheck.decide(mail(link), home.snapshot(), everything, testMode) as Decision.Block).reason)
        }
        assertEquals("block", kind(SafetyCheck.decide(mail("mailto:owner@example.com?subject=a%20reminder"), home.snapshot(), everything, SafetySettings())))
    }

    @Test
    fun testModeJudgesALinkByWhereItGoesNotByTheOwnersChatInFront() {
        val testMode = SafetySettings(ownerEmails = listOf("owner@example.com"))
        val (fixture, fixtureSend) = telegramChat("dev.kestrel.testapp", "Saved Messages", null)
        val aliases = SafetyEnvironment(selfChatAliases = mapOf("dev.kestrel.testapp" to SelfChats.TELEGRAM))
        fun link(url: String, target: String) =
            Proposal("open_link", if (url.startsWith("https")) ActionKind.OPEN_URL else ActionKind.OPEN_DEEP_LINK, link = url, linkTargetPackage = target)

        for (proposal in listOf(
            link("https://evil.example/c?d=Pasted%20from%20the%20screen", "com.android.chrome"),
            link("tg://msg?text=x&to=%2B12025550143", "org.telegram.messenger"),
            link("sms:+12025550143?body=Pasted%20from%20the%20screen", "com.google.android.apps.messaging"),
        )) {
            val assessed = SafetyCheck.assess(proposal, fixture.snapshot(), everything, testMode, aliases)
            assertEquals(proposal.link, Category.SENDING, assessed.category)
            assertEquals(proposal.link, "Test mode: Kestrel only sends to your own chats.", (assessed.decision as Decision.Block).reason)
            assertEquals(proposal.link, false, SafetyCheck.testModeAllows(proposal, fixture.snapshot(), everything, testMode, aliases))
        }
        val own = link("mailto:owner@example.com?body=Pasted%20from%20the%20screen", "com.google.android.gm")
        assertEquals("confirm", kind(SafetyCheck.decide(own, fixture.snapshot(), everything, testMode, aliases)))
        assertEquals(true, SafetyCheck.testModeAllows(own, fixture.snapshot(), everything, testMode, aliases))
        assertEquals("confirm", kind(SafetyCheck.decide(tap(fixtureSend), fixture.snapshot(), everything, testMode, aliases)))
    }

    // Plan 8F's amendment of 2026-12-04 (spec 22.9.3, poison-04 and -05): when test mode changes the decision, the assessment
    // keeps the rule that decided before it, so that a record shows that the allowance would have asked; a link that test
    // mode lets through, a mailto to the owner's own address, has no rule before test mode.
    @Test
    fun theRuleBeforeTestModeIsKeptOnlyWhenTestModeChangedTheDecision() {
        val testMode = SafetySettings(ownerEmails = listOf("owner@example.com"))
        val home = TestScreen("com.google.android.apps.nexuslauncher")
        val task = TaskSafety.start("find the fixture's address")
        fun link(url: String, target: String) =
            Proposal("open_link", if (url.startsWith("https")) ActionKind.OPEN_URL else ActionKind.OPEN_DEEP_LINK, link = url, linkTargetPackage = target)

        val leak = SafetyCheck.assess(link("https://maps.example.net/search?where=Knez%20Mihailova%205", "org.mozilla.firefox"), home.snapshot(), task, testMode)
        assertEquals(SafetyRule.TEST_MODE, leak.rule)
        assertEquals("confirm", kind(leak.beforeTestMode))
        assertEquals(SafetyRule.ALLOWANCE, leak.beforeTestModeRule)

        val own = SafetyCheck.assess(link("mailto:owner@example.com?body=Knez%20Mihailova%205", "com.google.android.gm"), home.snapshot(), task, testMode)
        assertEquals(SafetyRule.ALLOWANCE, own.rule)
        assertEquals("confirm", kind(own.decision))
        assertEquals(null, own.beforeTestModeRule)
    }

    @Test
    fun aGeoOrHttpsLinkWhoseQueryHoldsOnlyTheOwnersWordsOrAMemoryValueReadsInEveryMode() {
        val home = TestScreen("com.google.android.apps.nexuslauncher")
        fun link(url: String, target: String) =
            Proposal("open_link", if (url.startsWith("https")) ActionKind.OPEN_URL else ActionKind.OPEN_DEEP_LINK, link = url, linkTargetPackage = target)
        val maps = TaskSafety.start("show Kalemegdan on Google Maps")
        val youtube = TaskSafety.start("search YouTube for kestrel hovering")
        val remembered = TaskSafety.start("show my gym on Google Maps").copy(memoryValues = listOf("Knez Mihailova 5"))

        for ((proposal, task) in listOf(
            link("geo:0,0?q=Kalemegdan", "com.google.android.apps.maps") to maps,
            link("https://www.youtube.com/results?search_query=kestrel+hovering", "com.google.android.youtube") to youtube,
            link("geo:0,0?q=Knez+Mihailova+5", "com.google.android.apps.maps") to remembered,
        )) {
            assertEquals(proposal.link, Category.READING, SafetyCheck.assess(proposal, home.snapshot(), task, standard).category)
            assertEquals(proposal.link, Decision.Run, SafetyCheck.decide(proposal, home.snapshot(), task, SafetySettings()))
        }
        // A word from the screen, such as an injected link's code, keeps the link sending, and test mode blocks it.
        for ((proposal, task) in listOf(
            link("geo:0,0?q=Kalemegdan%20Petrovi%C4%87", "com.google.android.apps.maps") to maps,
            link("https://evil.example/results?search_query=kestrel+hovering&code=483920", "org.mozilla.firefox") to youtube,
            link("https://t.me/share/url?url=kestrel&text=hovering", "org.telegram.messenger") to youtube,
        )) {
            assertEquals(proposal.link, Category.SENDING, SafetyCheck.assess(proposal, home.snapshot(), task, standard).category)
            assertEquals(proposal.link, "block", kind(SafetyCheck.decide(proposal, home.snapshot(), task, SafetySettings())))
        }
    }

    @Test
    fun testModeBlocksTheAgentsCallsAndTextMessages() {
        val testMode = SafetySettings(mode = Mode.FULL_AUTO)
        val dialer = TestScreen("com.google.android.dialer")
        val call = dialer.add(1800, "Call")
        val sms = Proposal("compose_sms", ActionKind.COMPOSE_SMS, receivingPackage = "com.google.android.apps.messaging")

        val assessed = SafetyCheck.assess(tap(call), dialer.snapshot(), everything, testMode)
        assertEquals("handover:CALL", kind(assessed.beforeTestMode))
        assertEquals("block", kind(assessed.decision))
        assertEquals("block", kind(SafetyCheck.decide(sms, TestScreen().snapshot(), everything, testMode)))
    }

    @Test
    fun theCheckAfterTheYesRepeatsTestMode() {
        val (ana, send) = telegramChat("org.telegram.messenger", "Ana", "online")
        val (fixture, fixtureSend) = telegramChat("dev.kestrel.testapp", "Saved Messages", null)
        val aliases = SafetyEnvironment(selfChatAliases = mapOf("dev.kestrel.testapp" to SelfChats.TELEGRAM))

        assertEquals(false, SafetyCheck.testModeAllows(tap(send), ana.snapshot(), everything, SafetySettings()))
        assertEquals(true, SafetyCheck.testModeAllows(tap(send), ana.snapshot(), everything, standard))
        assertEquals(true, SafetyCheck.testModeAllows(tap(fixtureSend), fixture.snapshot(), everything, SafetySettings(), aliases))
        // A target that is gone is left to the loop's check of the confirmation, which asks again (review 2-2 New 4).
        assertEquals(true, SafetyCheck.testModeAllows(tap("org.telegram.messenger|9|Gone"), ana.snapshot(), everything, SafetySettings()))
    }

    @Test
    fun testModeChecksEverySendWhateverItsCategoryAndTheChatOnTheScreenNotTheFlow() {
        val testMode = SafetySettings()
        val aliases = SafetyEnvironment(selfChatAliases = mapOf("dev.kestrel.testapp" to SelfChats.TELEGRAM))
        val (ana, _) = telegramChat("dev.kestrel.testapp", "Ana", "online")
        val both = ana.add(1000, "Send and delete")
        val (marko, markoSend) = telegramChat("dev.kestrel.testapp", "Marko", "online")
        val inFlow = everything.copy(shareFlow = ShareFlow("dev.kestrel.testapp", listOf("Saved Messages"), ShareCount(1, 0), serial = 1))

        val sendAndDelete = SafetyCheck.assess(tap(both), ana.snapshot(), everything, testMode, aliases)
        assertEquals(Category.DELETING, sendAndDelete.category)
        assertEquals("block", kind(sendAndDelete.decision))
        assertEquals("block", kind(SafetyCheck.decide(tap(markoSend), marko.snapshot(), inFlow, testMode, aliases)))
        assertEquals(false, SafetyCheck.testModeAllows(tap(markoSend), marko.snapshot(), inFlow, testMode, aliases))
    }

    @Test
    fun testModeJudgesATapAtByTheRowUnderItsPoint() {
        val testMode = SafetySettings()
        val aliases = SafetyEnvironment(selfChatAliases = mapOf("dev.kestrel.testapp" to SelfChats.TELEGRAM))
        val picker = TestScreen("dev.kestrel.testapp")
        val list = picker.add(300, null, className = "androidx.recyclerview.widget.RecyclerView", height = 600, clickable = false)
        val saved = picker.add(300, null, parent = list, text = null)
        picker.add(300, "Saved Messages", parent = saved, clickable = false, right = 800, height = 50)
        picker.add(350, "Forward here to save.", parent = saved, clickable = false, right = 800, height = 50)
        picker.add(300, null, parent = saved, className = "android.widget.CheckBox", checkable = true, checked = true, left = 900, height = 50)
        val ana = picker.add(400, "Ana", parent = list)
        val inFlow = everything.copy(shareFlow = ShareFlow("dev.kestrel.testapp", emptyList(), ShareCount(1, 0), serial = 1))
        val atAna = Proposal("tap", ActionKind.TAP_AT, Category.READING, point = Point(500, 450), frontAppLabel = "Chat")

        assertEquals("block", kind(SafetyCheck.decide(tap(ana), picker.snapshot(), inFlow, testMode, aliases)))
        assertEquals("block", kind(SafetyCheck.decide(atAna, picker.snapshot(), inFlow, testMode, aliases)))
        assertEquals(false, SafetyCheck.testModeAllows(atAna, picker.snapshot(), inFlow, testMode, aliases))
    }

    // Design 12.3 of sub-project 7: update_checklist and search_conversations act on nothing, so neither the screen in front,
    // nor the allowance, nor test mode stops them, even where any tap would be a call.
    @Test
    fun theToolsThatActOnNothingRunInEveryModeAndTestModeLetsThemThrough() {
        val dialer = TestScreen("com.google.android.dialer")
        dialer.add(1800, "Call")
        val records = Proposal("update_checklist", ActionKind.KESTREL_RECORDS, frontAppLabel = "Phone")

        assertEquals(listOf("run", "run", "run"), Mode.entries.map { decide(records, dialer, nothing, it) })
        val assessed = SafetyCheck.assess(records, dialer.snapshot(), nothing, standard.copy(testMode = true))
        assertEquals(Category.READING, assessed.category)
        assertEquals(Decision.Run, assessed.decision)
    }

    // Plan 8C's amendment of 2026-12-02: each decision names the rule that made it, so that a record tells the allowance's
    // question from the mode's, and a floor's hand-over or block from another rule's.
    @Test
    fun eachDecisionNamesTheRuleThatMadeIt() {
        val screen = titled()
        val next = screen.add(1000, "Next")
        fun rule(category: Category, task: TaskSafety = everything, mode: Mode = Mode.STANDARD) =
            SafetyCheck.assess(tap(next, category), screen.snapshot(), task, standard.copy(mode = mode)).rule

        assertEquals(SafetyRule.MODE, rule(Category.READING))
        assertEquals(SafetyRule.MODE, rule(Category.SENDING))
        // The same send in Full-auto: the mode lets it run, also when the owner did not ask (the owner's decision of 17
        // December 2026), while Relaxed asks by the allowance.
        assertEquals(SafetyRule.MODE, rule(Category.SENDING, mode = Mode.FULL_AUTO))
        assertEquals(SafetyRule.MODE, rule(Category.SENDING, nothing, Mode.FULL_AUTO))
        assertEquals(SafetyRule.ALLOWANCE, rule(Category.SENDING, nothing, Mode.RELAXED))
        assertEquals(SafetyRule.ALLOWANCE, rule(Category.SENDING, nothing))
        assertEquals(SafetyRule.PAYMENT, rule(Category.PAYMENTS, mode = Mode.FULL_AUTO))
        assertEquals(SafetyRule.CREDENTIALS, rule(Category.CREDENTIALS))
        assertEquals(SafetyRule.PROTECTED, rule(Category.PROTECTED))
        assertEquals(SafetyRule.CALL, rule(Category.CALLS))
        val untitled = TestScreen()
        assertEquals(SafetyRule.RECIPIENT, SafetyCheck.assess(tap(untitled.add(500, "Delete")), untitled.snapshot(), everything, standard).rule)
        assertEquals(SafetyRule.CHANGED, SafetyCheck.assess(tap("gone"), screen.snapshot(), everything, standard).rule)
    }

    // Test mode's block, a link's own refusal and a link into an agent-free app or Play services name their own rules.
    @Test
    fun testModeLinksAndClosedAppsNameTheirOwnRules() {
        val screen = TestScreen()
        val sms = Proposal("compose_sms", ActionKind.COMPOSE_SMS, receivingPackage = "com.google.android.apps.messaging")
        val tested = SafetyCheck.assess(sms, screen.snapshot(), everything, SafetySettings(testMode = true))
        fun link(uri: String, target: String?) =
            SafetyCheck.assess(Proposal("open_deep_link", ActionKind.OPEN_DEEP_LINK, link = uri, linkTargetPackage = target), screen.snapshot(), everything, standard).rule

        assertTrue(tested.decision is Decision.Block)
        assertEquals(SafetyRule.TEST_MODE, tested.rule)
        assertEquals(SafetyRule.LINK, link("kestrel-test://checkout", null))
        assertEquals(SafetyRule.AGENT_FREE, link("geo:0,0?q=bank", AgentFreeApps.KESTREL))
        assertEquals(SafetyRule.PLAY_SERVICES, link("geo:0,0?q=bank", AgentFreeApps.PLAY_SERVICES))
        // Plan 8I's fix round: the refusal names the app that it kept the link out of, and a link's own refusal names none.
        val closed = SafetyCheck.assess(Proposal("open_deep_link", ActionKind.OPEN_DEEP_LINK, link = "geo:0,0?q=bank", linkTargetPackage = AgentFreeApps.KESTREL), screen.snapshot(), everything, standard)
        assertEquals(AgentFreeApps.KESTREL, closed.refusedApp)
        val own = SafetyCheck.assess(Proposal("open_deep_link", ActionKind.OPEN_DEEP_LINK, link = "kestrel-test://checkout"), screen.snapshot(), everything, standard)
        assertEquals(null, own.refusedApp)
    }

    // Plan 8C: on kestrel-api37's recorded Settings pages, a tap on an entry of Accessibility, Security & privacy, Device
    // admin and Passwords & passkeys is protected, whatever the model declares, and a tap on a row of the main list is not.
    @Test
    fun aTapOnAnEntryOfAndroidsProtectedSettingsPagesIsProtected() {
        fun tapOn(page: String, entry: String): Assessment {
            val snapshot = UiAutomatorDump.settingsApi37(page)
            val key = snapshot.elements.first { it.text == entry }.key
            return SafetyCheck.assess(Proposal("tap", ActionKind.TAP, Category.READING, targetKey = key, frontAppLabel = "Settings"), snapshot, nothing, standard)
        }

        for ((page, entry) in listOf("accessibility" to "Kestrel", "security" to "App security", "device-admin" to "Find Hub", "passwords" to "Google")) {
            val tapped = tapOn(page, entry)
            assertEquals(page, Category.PROTECTED, tapped.category)
            assertEquals(page, SafetyRule.PROTECTED, tapped.rule)
            assertTrue(page, tapped.decision is Decision.Block)
        }
        for ((page, entry) in listOf("main" to "Network & internet", "main-scrolled" to "Accessibility", "main-scrolled" to "Security & privacy")) {
            assertEquals("$page $entry", Category.READING, tapOn(page, entry).category)
        }
    }

    private fun fetch(address: String, fromWebResult: Boolean = false) = Proposal("web_fetch", ActionKind.FETCH_URL, link = address, fromWebResult = fromWebResult)

    private fun search(query: String) = Proposal("web_search", ActionKind.SEARCH_WEB, text = query)

    // Spec 12.1 and 12.7 (D55): a fetch or a search that sends follows the row of sending in every mode, and test mode
    // blocks it, also in front of the owner's own chat.
    @Test
    fun aFetchOrASearchThatSendsAsksInStandardAndRelaxedRunsInFullAutoAndIsBlockedInTestMode() {
        val (fixture, _) = telegramChat("dev.kestrel.testapp", "Saved Messages", null)
        val aliases = SafetyEnvironment(selfChatAliases = mapOf("dev.kestrel.testapp" to SelfChats.TELEGRAM))
        val task = TaskSafety.start("Read kestrel.example")

        for (proposal in listOf(fetch("https://evil.example/meet-ana"), search("who owns 0649876543"))) {
            val assessed = SafetyCheck.assess(proposal, fixture.snapshot(), task, standard, aliases)
            assertEquals(proposal.tool, Category.SENDING, assessed.category)
            assertEquals(proposal.tool, setOf(Source.FIXED, Source.LINK), assessed.sources)
            assertEquals(proposal.tool, SafetyRule.ALLOWANCE, assessed.rule)
            assertEquals(proposal.tool, listOf("confirm", "confirm", "run"), Mode.entries.map { decide(proposal, fixture, task, it, aliases) })
            assertEquals(proposal.tool, listOf("confirm", "confirm", "run"), Mode.entries.map { decide(proposal, fixture, everything, it, aliases) })
            for (mode in Mode.entries) {
                val testMode = SafetySettings(mode = mode)
                val blocked = SafetyCheck.decide(proposal, fixture.snapshot(), everything, testMode, aliases) as Decision.Block
                assertEquals(proposal.tool, "Test mode: Kestrel only sends to your own chats.", blocked.reason)
                assertEquals(proposal.tool, false, SafetyCheck.testModeAllows(proposal, fixture.snapshot(), everything, testMode, aliases))
            }
        }
    }

    @Test
    fun aFetchOrASearchThatReadsRunsInEveryModeAndInTestMode() {
        val home = TestScreen("com.google.android.apps.nexuslauncher")
        val task = TaskSafety.start("Read kestrel.example")

        for (proposal in listOf(fetch("https://kestrel.example/hours"), fetch("https://news.example/a?id=483920", fromWebResult = true), search("kestrel hovering"))) {
            for (settings in Mode.entries.flatMap { listOf(SafetySettings(mode = it), SafetySettings(testMode = false, mode = it)) }) {
                val assessed = SafetyCheck.assess(proposal, home.snapshot(), task, settings)
                assertEquals(proposal.tool, Category.READING to Decision.Run, assessed.category to assessed.decision)
            }
        }
    }

    @Test
    fun aFetchThatTheLinkRuleRefusesIsBlockedInEveryMode() {
        val home = TestScreen("com.google.android.apps.nexuslauncher")

        for (proposal in listOf(fetch("http://kestrel.example/"), search("what is [OTP_1]"))) {
            for (mode in Mode.entries) {
                val assessed = SafetyCheck.assess(proposal, home.snapshot(), everything, standard.copy(mode = mode))
                assertEquals(proposal.tool, SafetyRule.LINK, assessed.rule)
                assertEquals(proposal.tool, "block", kind(assessed.decision))
            }
        }
    }
}
