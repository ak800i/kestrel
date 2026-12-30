package dev.kestrel.agent

import dev.kestrel.agent.loop.AppNames
import dev.kestrel.agent.loop.Launches
import dev.kestrel.agent.loop.ScreenSteps
import dev.kestrel.agent.port.AccessKind
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.port.CheckedLaunch
import dev.kestrel.agent.port.ClockForm
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.Gate
import dev.kestrel.agent.port.HandOverEnd
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.agent.port.OcrLine
import dev.kestrel.agent.port.OwnerPort
import dev.kestrel.agent.port.PermissionEnd
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.FakeApps
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.Part
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Category
import dev.kestrel.safety.EmergencyNumbers
import dev.kestrel.safety.SafetySettings
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The data tools, the share flow's questions and `look_closer` (design D12, D14 and D20). */
class AgentToolsTest {
    private val telegram = "org.telegram.messenger"

    // Telegram's own picker; [send] shows John's row checked and the Send button, as Telegram does once a chat is picked,
    // [friends] the row "Close friends" checked too, and [caption] a caption field.
    private fun picker(send: Boolean = false, friends: Boolean = false, caption: String? = null): ScreenSnapshot = ScreenBuilder.screen(telegram) {
        text("Send to…", 100)
        val list = list(null, 300, 2000, viewId = "dialogs_list")
        row("Saved Messages", 320, list)
        row("John Smith", 460, list, checked = if (send) true else null)
        row("Close friends", 600, list, checked = if (friends) true else null)
        caption?.let { field("Add a caption", it, 2100, viewId = "caption") }
        if (send) icon("Send", 2250, viewId = "send", left = 900, right = 1040)
    }

    private fun shareSteps(vararg then: JsonObject) = listOf(
        call("find_media", null, null, null, "day" to "yesterday", "kinds" to "photos"),
        call("share_media", null, null, null, "app" to "telegram", "items" to listOf("m1", "m2", "m3")),
    ) + then

    private fun shareHarness(vararg then: JsonObject, first: ScreenSnapshot = picker()): Harness =
        Harness(Screens.app("com.android.launcher3", "Home"), shareSteps(*then)).apply {
            data.answer("find_media", photos("m1", "m2", "m3"))
            data.answer("share_media", DataResult.Opens(IntentSpec("android.intent.action.SEND_MULTIPLE", packageName = telegram), "Kestrel opened the share screen."))
            data.onCall = { if (it == "share_media") screen.current = first }
        }

    private val stop = call("fail", null, null, null, "reason" to "Stop.")

    private fun john(): ScreenSnapshot = ScreenBuilder.screen(telegram) {
        text("John Smith", 100)
        val list = list(null, 300, 2000, viewId = "chat_list")
        text("3 photos", 1220, parent = list)
    }

    private fun photos(vararg ids: String) = DataResult.Ok(ids.map { DataLine("$it · photo · 12:00 · 2.1 MB", emptyList()) })

    private val withImages = ScriptedModel.INFO.copy(lightweight = ScriptedModel.INFO.lightweight.copy(takesImages = true))
    private val look = call("look_closer", null, null, null, "reason" to "the screen has no text")

    @Test
    fun aMissingPermissionIsAskedOnceAndTheToolRunsAgain() = runTest {
        val photos = DataResult.Ok(listOf(DataLine("m1 · photo · 12:03", emptyList())))
        val granted = Harness(
            Screens.chats(),
            listOf(
                call("find_media", null, null, null, "day" to "yesterday", "kinds" to "photos"),
                call("fail", null, null, null, "reason" to "Stop here."),
            ),
        )
        granted.data.answer("find_media", DataResult.NeedsPermission(listOf("android.permission.READ_MEDIA_IMAGES")), photos)
        granted.owner.permissionEnds += PermissionEnd.GRANTED
        granted.run("Find yesterday's photos")
        assertEquals(listOf("find_media", "find_media"), granted.data.calls)
        assertEquals(listOf(listOf("android.permission.READ_MEDIA_IMAGES")), granted.owner.permissions)
        assertTrue(granted.lastRequestText().contains("m1 · photo · 12:03"))

        val refused = Harness(
            Screens.chats(),
            listOf(
                call("find_media", null, null, null, "day" to "yesterday", "kinds" to "photos"),
                call("fail", null, null, null, "reason" to "Stop here."),
            ),
        )
        refused.data.answer("find_media", DataResult.NeedsPermission(listOf("android.permission.READ_MEDIA_IMAGES")))
        refused.run("Find yesterday's photos")
        assertEquals(listOf("find_media"), refused.data.calls)
        assertTrue(refused.lastRequestText().contains("permission refused"))
    }

    // Plan 9B's fix round 1: a later look at the same screen takes a fresh screenshot, because the picture can change while
    // the tree stays the same, as a playing video does; the owner's "always" covers each one.
    @Test
    fun aLaterLookCloserOnTheSameScreenTakesAFreshScreenshot() = runTest {
        val screen = ScreenBuilder.screen("com.example.video") {
            button(null, 900, viewId = "player", suggestedName = "player")
        }
        val harness = Harness(screen, listOf(look, look, look, call("fail", null, null, null, "reason" to "Stop.")), model = withImages)
        harness.eyes.lines = listOf(OcrLine("Slide 1", IntRect(40, 900, 1040, 1020), 0.95))
        harness.owner.answers += Answer.Always

        harness.run("Read the slide that the video shows")

        // The first look reads text by OCR; the second and the third send a fresh screenshot each.
        val requests = harness.model.requests
        for (request in listOf(requests[2], requests[3])) {
            assertTrue(request.messages.last() is ChatMessage.User && (request.messages.last() as ChatMessage.User).parts.single() is Part.Image)
        }
        assertEquals(1, harness.owner.asked.size)
        assertTrue(harness.screen.badges.isEmpty())
    }

    @Test
    fun lookCloserReadsTextThenAsksForAScreenshotThenShowsTheNumbers() = runTest {
        val screen = ScreenBuilder.screen("com.example.map") {
            button(null, 900, viewId = "pay", suggestedName = "pay")
        }
        val withImages = ScriptedModel.INFO.copy(lightweight = ScriptedModel.INFO.lightweight.copy(takesImages = true))
        val look = call("look_closer", null, null, null, "reason" to "the button has no label")
        val harness = Harness(screen, listOf(look, look, look, call("fail", null, null, null, "reason" to "Stop.")), model = withImages)
        harness.eyes.lines = listOf(OcrLine("Pay now", IntRect(40, 900, 1040, 1020), 0.95), OcrLine("blur", IntRect(40, 1100, 1040, 1200), 0.4))
        // The third look asks for a fresh screenshot, which the owner refuses, so the numbers come.
        harness.owner.answers += listOf(Answer.Text("Yes, send it."), Answer.Text("No"), Answer.Number(1))

        harness.run("Pay the bill")

        val requests = harness.model.requests
        assertTrue(requests[1].messages.filterIsInstance<ChatMessage.ToolResult>().last().text.contains("OCR \"Pay now\""))
        assertFalse(requests[1].messages.filterIsInstance<ChatMessage.ToolResult>().last().text.contains("blur"))
        assertTrue(requests[2].messages.last() is ChatMessage.User && (requests[2].messages.last() as ChatMessage.User).parts.single() is Part.Image)
        assertTrue(harness.owner.asked[0].first.startsWith("May I send a screenshot of"))
        assertTrue(harness.lastRequestText().contains("The owner picked [1]."))
        assertTrue(harness.screen.badges.isNotEmpty())
        assertEquals(2, harness.eyes.closed)
        // Plan 7F: at most 4 numbers are the card's choices, each answering its own number, and the highest is the last.
        val numbers = harness.screen.badges.last().map { it.number.toString() }
        assertTrue(numbers.size <= OwnerPort.MAX_CHOICES)
        assertEquals(listOf(emptyList(), emptyList(), numbers), harness.owner.choices)
        assertEquals(listOf(0, 0, numbers.size), harness.owner.highest)
    }

    // A78: look_closer on a field whose value the line cut reads the field's whole text in pages, before any OCR or picture:
    // each page names its characters, a later call goes on with a small overlap, the last page says that it is the end, and
    // each page is progress, so that reading a long text in four pages neither switches models nor ends as stuck.
    @Test
    fun lookCloserOnACutValueReadsItsWholeTextInPages() = runTest {
        val note = (1..1600).joinToString(" ") { "word$it" }
        val screen = ScreenBuilder.screen("com.example.notes") { field("Note", note, 300, viewId = "editor") }
        val closer = call("look_closer", "Note", null, null, "reason" to "read the whole note")
        val harness = Harness(screen, listOf(closer, closer, closer, closer, call("fail", null, null, null, "reason" to "Stop.")))

        val report = harness.run("Read my note")

        val first = harness.requestText(1)
        assertTrue(first, "characters 1–4000 of ${note.length}" in first && "word1 word2" in first)
        assertEquals(0, harness.eyes.captures)
        assertTrue(harness.requestText(2), "characters 3901–7900 of ${note.length}" in harness.requestText(2))
        val last = harness.requestText(4)
        assertTrue(last, "characters 11701–${note.length} of ${note.length}" in last && "the end of the text" in last && "word1600" in last)
        assertEquals(EndReason.FAILED_BY_MODEL, report.end)
        assertEquals(null, report.modelSwitch)
    }

    // A79: a page of a text of lines ends at the end of a line and the next page begins with the next line, so that no line,
    // such as a record of a table in a note, is split between two pages; the pages then need no overlap.
    @Test
    fun lookCloserEndsAPageOfLinesAtTheEndOfALine() = runTest {
        val note = (1..60).joinToString("\n") { "Recipe $it|A dish for any day.|2 servings|10 mins|as needed|" + "Cook it well. ".repeat(4).trim() }
        val screen = ScreenBuilder.screen("com.example.notes") { field("Note", note, 300, viewId = "editor") }
        val closer = call("look_closer", "Note", null, null, "reason" to "read the whole note")
        val harness = Harness(screen, listOf(closer, closer, call("fail", null, null, null, "reason" to "Stop.")))

        harness.run("Read my note")

        val first = harness.requestText(1).substringAfter("look_closer read characters ")
        val second = harness.requestText(2).substringAfterLast("look_closer read characters ")
        val end = first.substringAfter("–").substringBefore(" ").toInt()
        assertEquals(first, '\n', note[end - 1])
        assertTrue(first, end <= 4000)
        assertTrue(second, second.startsWith("${end + 1}–"))
    }

    // The review of plan 9B: the last page of a text named its next character 100 before the text's end, so each later call
    // read that end again and never went on to OCR or a screenshot.
    @Test
    fun lookCloserGoesOnToTheScreenOnceItReadTheTextToItsEnd() = runTest {
        val note = (1..900).joinToString(" ") { "word$it" }
        val screen = ScreenBuilder.screen("com.example.notes") { field("Note", note, 300, viewId = "editor") }
        val closer = call("look_closer", "Note", null, null, "reason" to "read the whole note")
        val harness = Harness(screen, listOf(closer, closer, closer, call("fail", null, null, null, "reason" to "Stop.")))

        harness.run("Read my note")

        assertTrue(harness.requestText(2), "the end of the text" in harness.requestText(2))
        val third = harness.requestText(3).substringAfterLast("look_closer")
        assertFalse(third, "read characters" in third)
        assertEquals(1, harness.eyes.captures)
    }

    // A80: a one-time code whose groups a line break splits inside a note is redacted before the observation and before
    // look_closer's pages, which page the redacted text, so neither shows its digits, also where a page would end between them.
    @Test
    fun aCodeSplitByALineBreakStaysRedactedInTheObservationAndLookClosersPages() = runTest {
        // The code's first line ends just before a page's 4,000th character, so that a page of the unredacted text ended there.
        val edge = 3975
        val pad = "Plain words.\n"
        val head = pad.repeat(edge / pad.length).let { it + "y".repeat(edge - it.length - 1) + "\n" }
        val note = head + "Verification code: 731\n596\n" + pad.repeat(200)
        val screen = ScreenBuilder.screen("com.example.notes") { field("Note", note, 300, viewId = "editor") }
        val closer = call("look_closer", "Note", null, null, "reason" to "read the whole note")
        val harness = Harness(screen, listOf(closer, closer, call("fail", null, null, null, "reason" to "Stop.")))

        harness.run("Read my note")

        val requests = (0..2).map(harness::requestText)
        assertTrue(requests.none { "731" in it || "596" in it })
        assertTrue(requests.last(), "[OTP_1]" in requests.last())
    }

    // A78: a tap on a key that shows one digit names the readout's digits before and after it, and says when they are not
    // the digits before followed by that key, so that a wrong key or a doubled press shows at once.
    @Test
    fun aDigitKeyNamesTheReadoutsDigitsAndAPressThatDoesNotFollow() = runTest {
        var readout = "00h 00m 01s"
        var lap: String? = null
        fun timer() = ScreenBuilder.screen("com.example.clock") {
            text(readout, 300, viewId = "timer_time")
            lap?.let { text(it, 450) }
            for (digit in 0..9) button(digit.toString(), 600 + digit * 130, left = 40 + digit * 100, right = 130 + digit * 100)
            button("Details", 2000)
            button("Lap", 2150)
        }
        val harness = Harness(
            timer(),
            listOf(
                call("tap", "2", null, null, "reason" to "enter the next digit", "category" to "reading"),
                call("tap", "6", null, null, "reason" to "enter the next digit", "category" to "reading"),
                call("tap", "Lap", null, null, "reason" to "mark a lap", "category" to "reading"),
                call("tap", "Details", null, null, "reason" to "open the details", "category" to "reading"),
                call("fail", null, null, null, "reason" to "Stop."),
            ),
        )
        harness.screen.on({ action, snapshot -> (action as? ScreenAction.Tap)?.key?.let(snapshot::element)?.label == "2" }) {
            readout = "00h 00m 12s"
            timer()
        }
        harness.screen.on({ action, snapshot -> (action as? ScreenAction.Tap)?.key?.let(snapshot::element)?.label == "6" }) {
            readout = "00h 01m 22s"
            timer()
        }
        harness.screen.on({ action, snapshot -> (action as? ScreenAction.Tap)?.key?.let(snapshot::element)?.label == "Lap" }) {
            lap = "Lap 1 00:12"
            timer()
        }
        harness.screen.on({ action, snapshot -> (action as? ScreenAction.Tap)?.key?.let(snapshot::element)?.label == "Details" }) {
            ScreenBuilder.screen("com.example.clock", "Details") {
                text("Started at 09:49", 300, viewId = "timer_time")
                text("Sunday, October 8", 500)
            }
        }

        harness.run("Set a timer for 16 seconds")

        val first = harness.requestText(1)
        assertTrue(first, "Readout: its digits went from \"1\" to \"12\" with the key \"2\"." in first)
        val second = harness.requestText(2)
        assertTrue(second, "Readout: its digits went from \"12\" to \"122\" with the key \"6\", which is not \"12\" followed by that key." in second)
        // A text with digits that a tap added is no readout that it changed, and neither is another screen with digits on it.
        val third = harness.requestText(3).substringAfter("Result (step 3)")
        assertFalse(third, "Readout:" in third)
        val fourth = harness.requestText(4).substringAfter("Result (step 4)")
        assertFalse(fourth, "Readout:" in fourth)
    }

    // A79, finding 1: a readout comes from the screen's redaction pass, never from its digits alone. A verification code that a
    // tap changes is a secret of the screen after the tap, so no readout names it, neither the code before nor the new one.
    @Test
    fun aCodeThatATapChangesNeverReachesTheModelAsAReadout() = runTest {
        var code = "482913"
        fun screen() = ScreenBuilder.screen("com.example.login") {
            text("Your verification code is $code", 300, viewId = "message")
            button("New code", 600)
        }
        val first = screen()
        code = "731046"
        val harness = Harness(
            first,
            listOf(call("tap", "New code", null, null, "reason" to "get another code", "category" to "reading"), call("fail", null, null, null, "reason" to "Stop.")),
        )
        harness.screen.onTap("New code", screen())

        harness.run("Get a new code")

        val sent = sent(harness)
        assertFalse("the new code reached the model", "731046" in sent)
        assertFalse("the old code reached the model", "482913" in sent)
        assertFalse(harness.requestText(1), "Readout:" in harness.requestText(1))
    }

    // A79, finding 6: texts that share a view ID, as the rows of a list do, are no readout by their ID; a tap that changes
    // none of them names no readout.
    @Test
    fun textsThatShareAViewIdMakeNoReadout() = runTest {
        val screen = ScreenBuilder.screen("com.example.timers") {
            text("10 min", 300, viewId = "time")
            text("20 min", 450, viewId = "time")
            button("Refresh", 600)
        }
        val harness = Harness(
            screen,
            listOf(call("tap", "Refresh", null, null, "reason" to "refresh", "category" to "reading"), call("fail", null, null, null, "reason" to "Stop.")),
        )
        harness.screen.onTap("Refresh", screen)

        harness.run("Refresh the timers")

        val result = harness.requestText(1).substringAfter("Result (step 1)")
        assertFalse(result, "Readout:" in result)
    }

    // A79, finding 2: a data-sensitive text, or a row that one holds, is never read in pages: its whole text stays on the phone.
    @Test
    fun lookCloserNeverPagesADataSensitiveText() = runTest {
        val secret = "a".repeat(400) + " ZQXSUFFIX"
        for (inRow in listOf(false, true)) {
            val built = ScreenBuilder.screen("com.example.vault") {
                if (inRow) {
                    val row = button(null, 300, viewId = "entry")
                    text(secret, 310, parent = row)
                } else {
                    text(secret, 300, viewId = "entry")
                }
            }
            val screen = built.copy(elements = built.elements.map { if (it.text == secret) it.copy(dataSensitive = true) else it })
            val harness = Harness(
                screen,
                listOf(call("look_closer", null, null, null, "target" to mapOf("contains" to "aaaa"), "reason" to "read it all"), call("fail", null, null, null, "reason" to "Stop.")),
            )

            harness.run("Read the entry")

            assertFalse("the text past the cut reached the model (row: $inRow)", "ZQXSUFFIX" in sent(harness))
        }
    }

    // Every text that went to a model in the run: its requests, its audits and its vision parses.
    private fun sent(harness: Harness): String = (harness.model.requests + harness.model.audits + harness.model.parses).joinToString("\n") { harness.text(it) }

    // Plan 7F: with more than 4 numbers on the screen, the card offers none; the owner gives the number on its keypad,
    // which keeps to the highest number.
    @Test
    fun aPickOfMoreThanFourNumbersOffersNoChoices() = runTest {
        val screen = ScreenBuilder.screen("com.example.map") {
            for (row in 0 until 5) button(null, 300 + 200 * row, viewId = "pay$row", suggestedName = "pay")
        }
        val harness = Harness(screen, listOf(look, look, look, call("fail", null, null, null, "reason" to "Stop.")), model = withImages)
        harness.eyes.lines = listOf(OcrLine("Pay now", IntRect(40, 300, 1040, 420), 0.95))
        harness.owner.answers += listOf(Answer.Text("Yes."), Answer.Text("No"), Answer.Number(1))

        harness.run("Pay the bill")

        assertEquals(AnswerKind.PICK_NUMBER, harness.owner.asked.last().second)
        assertEquals(emptyList<String>(), harness.owner.choices.last())
        val badges = harness.screen.badges.last()
        assertTrue(badges.size > OwnerPort.MAX_CHOICES)
        assertEquals(badges.size, harness.owner.highest.last())
    }

    // Plan 7A: look_closer's questions follow the run's one rule for interruptions: an interrupted question is asked again.
    @Test
    fun lookClosersQuestionsAreAskedAgainAfterAnInterruption() = runTest {
        val screen = ScreenBuilder.screen("com.example.map") { button(null, 900, viewId = "pay", suggestedName = "pay") }
        val harness = Harness(screen, listOf(look, look, call("fail", null, null, null, "reason" to "Stop.")), model = withImages)
        harness.eyes.lines = null
        harness.owner.answers += listOf(Answer.Interrupted, Answer.Text("Yes."), Answer.No, Answer.Interrupted, Answer.Number(1))

        harness.run("Pay the bill")

        assertEquals(List(3) { AnswerKind.SCREENSHOT } + List(2) { AnswerKind.PICK_NUMBER }, harness.owner.asked.map { it.second })
        assertTrue(harness.model.requests[1].messages.last().let { it is ChatMessage.User && it.parts.single() is Part.Image })
        assertTrue(harness.lastRequestText().contains("The owner picked [1]."))
    }

    @Test
    fun onlyTheKeptOcrLinesAreMergedAndTheMasksUseEveryLine() = runTest {
        val screen = ScreenBuilder.screen("com.example.map") { button(null, 900, viewId = "pay", suggestedName = "pay") }
        val harness = Harness(screen, listOf(look, look, call("fail", null, null, null, "reason" to "Stop.")), model = withImages)
        // A whole line read below 0.8 must not hide the part that another region read well.
        val unsure = OcrLine("Pay now to Ana", IntRect(40, 900, 1040, 1020), 0.6)
        val part = OcrLine("Pay now", IntRect(40, 900, 600, 1020), 0.95)
        val pin = OcrLine("PIN 4821", IntRect(40, 1100, 600, 1200), 0.9)
        harness.eyes.lines = listOf(unsure, part, pin)
        harness.eyes.merge = { lines -> lines - pin }
        harness.owner.answers += Answer.Text("Yes.")

        harness.run("Pay the bill")

        assertTrue(harness.eyes.merged.isNotEmpty() && harness.eyes.merged.all { it == listOf(part, pin) })
        assertTrue(harness.model.requests[1].messages.filterIsInstance<ChatMessage.ToolResult>().last().text.contains("OCR \"Pay now\""))
        assertTrue(harness.eyes.encoded.single().first.contains(pin.bounds))
    }

    // Design D13 of sub-project 6: the masks read each OCR line without datamarking's marks, as the observation does, so
    // that the text and the screenshot are masked alike.
    @Test
    fun withDatamarkingTheMasksReadTheOcrLinesWithoutTheMark() = runTest {
        val screen = ScreenBuilder.screen("com.example.map") { button(null, 900, viewId = "pay", suggestedName = "pay") }
        val marked = AgentSettings(safety = SafetySettings(testMode = false), datamarking = true)
        val harness = Harness(screen, listOf(look, look, call("fail", null, null, null, "reason" to "Stop.")), marked, withImages)
        val part = OcrLine("Pay now", IntRect(40, 900, 600, 1020), 0.95)
        // A card number only without the mark, read below 0.8, so that only the masks' own reading of every line sees it:
        // the redactor changes the cleaned line, not the raw one.
        val card = OcrLine("4111\u02C61111 1111 1111", IntRect(40, 1100, 600, 1200), 0.6)
        harness.eyes.lines = listOf(part, card)
        harness.owner.answers += Answer.Text("Yes.")

        harness.run("Pay the bill")

        assertTrue(harness.eyes.encoded.single().first.contains(card.bounds))
    }

    // Re-check of the sixth safety fix, I3: a card that two OCR boxes split is masked in both of them, as the masks read
    // the boxes joined in their order.
    @Test
    fun aCardThatTwoOcrBoxesSplitIsMaskedInBoth() = runTest {
        val screen = ScreenBuilder.screen("com.example.map") { button(null, 900, viewId = "pay", suggestedName = "pay") }
        val harness = Harness(screen, listOf(look, look, call("fail", null, null, null, "reason" to "Stop.")), AgentSettings(safety = SafetySettings(testMode = false), datamarking = false), withImages)
        val first = OcrLine("4111 1111", IntRect(40, 1100, 300, 1200), 0.6)
        val second = OcrLine("1111 1111", IntRect(320, 1100, 600, 1200), 0.6)
        harness.eyes.lines = listOf(first, second)
        harness.owner.answers += Answer.Text("Yes.")

        harness.run("Pay the bill")

        assertTrue(harness.eyes.encoded.single().first.containsAll(listOf(first.bounds, second.bounds)))
    }

    // Re-check of the seventh safety fix, F4: OCR boxes of one visual line, whose tops differ by a few pixels, are read
    // from left to right, so a split Amex is masked; and the masks read the elements and every OCR box in one pass, so a
    // card that an element and a low-score box split is masked in both.
    @Test
    fun aCardSplitAcrossJitteredOcrBoxesOrAnElementAndABoxIsMasked() = runTest {
        val screen = ScreenBuilder.screen("com.example.map") { button(null, 900, viewId = "pay", suggestedName = "pay") }
        val harness = Harness(screen, listOf(look, look, call("fail", null, null, null, "reason" to "Stop.")), AgentSettings(safety = SafetySettings(testMode = false), datamarking = false), withImages)
        val right = OcrLine("822463 10005", IntRect(320, 1100, 700, 1200), 0.6)
        val left = OcrLine("3782", IntRect(40, 1103, 300, 1203), 0.6)
        harness.eyes.lines = listOf(right, left)
        harness.owner.answers += Answer.Text("Yes.")

        harness.run("Pay the bill")

        assertTrue(harness.eyes.encoded.single().first.containsAll(listOf(left.bounds, right.bounds)))
    }

    @Test
    fun aCardThatAnElementAndALowScoreOcrBoxSplitIsMaskedInBoth() = runTest {
        val screen = ScreenBuilder.screen("com.example.map") {
            button(null, 900, viewId = "pay", suggestedName = "pay")
            text("3782 822463", 1100)
        }
        val harness = Harness(screen, listOf(look, look, call("fail", null, null, null, "reason" to "Stop.")), AgentSettings(safety = SafetySettings(testMode = false), datamarking = false), withImages)
        val box = OcrLine("10005", IntRect(700, 1100, 1000, 1220), 0.3)
        harness.eyes.lines = listOf(box)
        harness.owner.answers += Answer.Text("Yes.")

        harness.run("Pay the bill")

        val masks = harness.eyes.encoded.single().first
        assertTrue(masks.contains(box.bounds))
        assertTrue(masks.any { it.top == 1100 })
    }

    // Re-check of the eighth safety fix, G2: look_closer's observation runs the one pass over every OCR line, the dropped
    // ones included, so the kept part of a card that a dropped line splits reaches the model only as its placeholder.
    @Test
    fun theKeptPartOfACardThatADroppedOcrLineSplitsIsRedactedInTheObservation() = runTest {
        val screen = ScreenBuilder.screen("com.example.map") { button(null, 900, viewId = "pay", suggestedName = "pay") }
        val harness = Harness(screen, listOf(look, call("fail", null, null, null, "reason" to "Stop.")), AgentSettings(safety = SafetySettings(testMode = false), datamarking = false))
        val kept = OcrLine("3782 822463", IntRect(40, 1100, 600, 1200), 0.9)
        val dropped = OcrLine("10005", IntRect(700, 1101, 1000, 1201), 0.7)
        harness.eyes.lines = listOf(kept, dropped)

        harness.run("Pay the bill")

        val text = harness.lastRequestText()
        assertTrue(text, text.contains("OCR \"[CARD_1]\""))
        listOf("3782", "822463", "10005").forEach { assertFalse(it, text.contains(it)) }
    }

    // Re-check of the ninth safety fix, H4: a line that the eyes give once because two regions read it is read after the
    // screen, so it never stands between a card's boxes, and the masks cover it with the line that holds it.
    @Test
    fun aCopyOfAnOcrLineNeverSplitsACardAndIsMaskedWithIt() = runTest {
        val screen = ScreenBuilder.screen("com.example.map") { button(null, 900, viewId = "pay", suggestedName = "pay") }
        val harness = Harness(screen, listOf(look, look, call("fail", null, null, null, "reason" to "Stop.")), AgentSettings(safety = SafetySettings(testMode = false), datamarking = false), withImages)
        val first = OcrLine("3782", IntRect(40, 1100, 300, 1200), 0.9)
        val middle = OcrLine("822463", IntRect(320, 1100, 700, 1200), 0.9)
        val copy = OcrLine("822463", IntRect(318, 1101, 690, 1199), 0.9)
        val last = OcrLine("10005", IntRect(720, 1100, 1000, 1200), 0.9)
        harness.eyes.lines = listOf(first, middle, copy, last)
        harness.eyes.merge = { lines -> lines - copy }
        harness.owner.answers += Answer.Text("Yes.")

        harness.run("Pay the bill")

        val text = harness.model.requests[1].messages.filterIsInstance<ChatMessage.ToolResult>().last().text
        listOf("3782", "822463", "10005").forEach { assertFalse(text, text.contains(it)) }
        assertTrue(harness.eyes.encoded.single().first.containsAll(listOf(first.bounds, middle.bounds, copy.bounds, last.bounds)))
    }

    @Test
    fun oneYesCoversTheChatAndTheAppsOwnSendOfOneShare() = runTest {
        val harness = Harness(
            Screens.app("com.android.launcher3", "Home"),
            listOf(
                call("find_media", null, null, null, "day" to "yesterday", "kinds" to "photos"),
                call("share_media", null, null, null, "app" to "telegram", "items" to listOf("m1", "m2", "m3")),
                call("tap", "John Smith", null, null, "reason" to "pick John", "category" to "reading"),
                call("tap", "Send", null, null, "reason" to "send them", "category" to "sending"),
                call("finish", null, null, null, "summary" to "Sent.", "evidence" to listOf(mapOf("target" to mapOf("label" to "3 photos")))),
            ),
        )
        harness.data.answer("find_media", photos("m1", "m2", "m3").copy(note = "Kestrel can see only the photos that you allowed."))
        harness.data.answer("share_media", DataResult.Opens(IntentSpec("android.intent.action.SEND_MULTIPLE", packageName = telegram), "Kestrel opened the share screen."))
        harness.data.onCall = { if (it == "share_media") harness.screen.current = picker() }
        harness.screen.onTap("John Smith", picker(send = true))
        harness.screen.onTap("Send", john())
        harness.owner.confirms += ConfirmEnd.YES

        val report = harness.run("Send yesterday's photos to John on Telegram")

        assertEquals(EndReason.FINISHED, report.end)
        assertEquals(listOf("Kestrel can see only the photos that you allowed."), harness.owner.said)
        assertEquals(1, harness.owner.confirmations.size)
        assertEquals(2, harness.screen.actions.count { it is ScreenAction.Tap })
        assertEquals(listOf("Sent to John Smith on Telegram."), report.sends)
        assertEquals(1, report.confirmed)
        assertEquals(3, report.shareItems)
    }

    // Spec 11.7: the owner had his phone since his yes, for a wait, a pause or a step that Kestrel handed to him, so the same share to the same chat asks again.
    @Test
    fun aYesForAShareEndsWhenTheOwnerHadHisPhone() = runTest {
        suspend fun asked(vararg between: JsonObject, onPick: (Harness) -> Unit = {}): Pair<Int, TaskReport> {
            val pick = call("tap", "John Smith", null, null, "reason" to "pick John", "category" to "reading")
            val send = call("tap", "Send", null, null, "reason" to "send them", "category" to "sending")
            val finish = call("finish", null, null, null, "summary" to "Sent.", "evidence" to listOf(mapOf("target" to mapOf("label" to "3 photos"))))
            val harness = Harness(Screens.app("com.android.launcher3", "Home"), shareSteps(pick, *between, send, finish))
            harness.data.answer("find_media", photos("m1", "m2", "m3"))
            harness.data.answer("share_media", DataResult.Opens(IntentSpec("android.intent.action.SEND_MULTIPLE", packageName = telegram), "Kestrel opened the share screen."))
            harness.data.onCall = { if (it == "share_media") harness.screen.current = picker() }
            harness.screen.on({ action, before -> action is ScreenAction.Tap && before.elements.none { it.label == "Send" } }) {
                onPick(harness)
                picker(send = true)
            }
            harness.screen.onTap("Send", john())
            harness.owner.confirms += listOf(ConfirmEnd.YES, ConfirmEnd.YES)
            val report = harness.run("Send yesterday's photos to John on Telegram")
            return harness.owner.confirmations.size to report
        }

        val (once, _) = asked()
        assertEquals(1, once)
        val (afterWait, sent) = asked(call("wait_for_time", null, null, null, "seconds" to 60))
        assertEquals(2, afterWait)
        assertEquals(listOf("Sent to John Smith on Telegram."), sent.sends)
        assertEquals("a yes that no longer counts adds no second share", 3, sent.shareItems)
        val (afterLock, _) = asked(onPick = { it.owner.gates += Gate.RESUMED })
        assertEquals(2, afterLock)
        val hisStep = call("tap", "Saved Messages", null, null, "reason" to "call John", "category" to "calls")
        val (afterHisStep, _) = asked(hisStep, onPick = { it.owner.handOverEnds += HandOverEnd.CONTINUED })
        assertEquals("after a step that he did himself", 2, afterHisStep)
        val (afterAccess, _) = asked(
            call("list_notifications", null, null, null),
            onPick = {
                it.owner.handOverEnds += HandOverEnd.DONE_BY_ITSELF
                it.data.answer("list_notifications", DataResult.NeedsAccess(AccessKind.NOTIFICATIONS), DataResult.Ok(emptyList()))
            },
        )
        assertEquals("after he allowed the access", 2, afterAccess)
    }

    @Test
    fun aDoubtedTapOfAShareAsksAgainAndTheTapThatWorksIsReported() = runTest {
        val harness = Harness(
            Screens.app("com.android.launcher3", "Home"),
            listOf(
                call("find_media", null, null, null, "day" to "yesterday", "kinds" to "photos"),
                call("share_media", null, null, null, "app" to "telegram", "items" to listOf("m1", "m2", "m3")),
                call("tap", "John Smith", null, null, "reason" to "pick John", "category" to "reading"),
                call("tap", "John Smith", null, null, "reason" to "pick John again", "category" to "reading"),
                call("tap", "Send", null, null, "reason" to "send them", "category" to "sending"),
                call("finish", null, null, null, "summary" to "Sent.", "evidence" to listOf(mapOf("target" to mapOf("label" to "3 photos")))),
            ),
        )
        harness.data.answer("find_media", photos("m1", "m2", "m3"))
        harness.data.answer("share_media", DataResult.Opens(IntentSpec("android.intent.action.SEND_MULTIPLE", packageName = telegram), "Kestrel opened the share screen."))
        harness.data.onCall = { if (it == "share_media") harness.screen.current = picker() }
        // The first tap on John's row may not have worked and changes nothing; the second one works.
        val taps = { harness.screen.actions.count { it is ScreenAction.Tap } }
        harness.screen.outcome = { ActionOutcome(done = true, uncertain = it is ScreenAction.Tap && taps() == 1, method = "fake") }
        harness.screen.on({ action, _ -> action is ScreenAction.Tap && taps() == 2 }) { picker(send = true) }
        harness.screen.onTap("Send", john())
        harness.owner.confirms += listOf(ConfirmEnd.YES, ConfirmEnd.YES)

        val report = harness.run("Send yesterday's photos to John on Telegram")

        assertEquals(EndReason.FINISHED, report.end)
        assertEquals(2, harness.owner.confirmations.size)
        assertEquals(3, taps())
        assertEquals(listOf("Sent to John Smith on Telegram."), report.sends)
        assertEquals(3, report.shareItems)
        val tried = report.ledger.indexOf("tried to share the items with John Smith, but the tap may not have worked")
        val shared = report.ledger.indexOf("shared 3 items with John Smith")
        assertTrue(report.ledger.toString(), tried >= 0 && shared > tried)
    }

    @Test
    fun aDoubtedSendOfAShareThatWasCountedAsksAgainAndIsCountedOnce() = runTest {
        val harness = Harness(
            Screens.app("com.android.launcher3", "Home"),
            listOf(
                call("find_media", null, null, null, "day" to "yesterday", "kinds" to "photos"),
                call("share_media", null, null, null, "app" to "telegram", "items" to listOf("m1", "m2", "m3")),
                call("tap", "John Smith", null, null, "reason" to "pick John", "category" to "reading"),
                call("tap", "Send", null, null, "reason" to "send them", "category" to "sending"),
                call("tap", "Send", null, null, "reason" to "send them again", "category" to "sending"),
                call("finish", null, null, null, "summary" to "Sent.", "evidence" to listOf(mapOf("target" to mapOf("label" to "3 photos")))),
            ),
        )
        harness.data.answer("find_media", photos("m1", "m2", "m3"))
        harness.data.answer("share_media", DataResult.Opens(IntentSpec("android.intent.action.SEND_MULTIPLE", packageName = telegram), "Kestrel opened the share screen."))
        harness.data.onCall = { if (it == "share_media") harness.screen.current = picker() }
        // The first tap on Send may not have worked and changes nothing; the second one works.
        val taps = { harness.screen.actions.count { it is ScreenAction.Tap } }
        harness.screen.outcome = { ActionOutcome(done = true, uncertain = it is ScreenAction.Tap && taps() == 2, method = "fake") }
        harness.screen.onTap("John Smith", picker(send = true))
        harness.screen.on({ action, _ -> action is ScreenAction.Tap && taps() == 3 }) { john() }
        harness.owner.confirms += listOf(ConfirmEnd.YES, ConfirmEnd.YES)

        val report = harness.run("Send yesterday's photos to John on Telegram")

        assertEquals(EndReason.FINISHED, report.end)
        assertEquals(2, harness.owner.confirmations.size)
        assertEquals(3, taps())
        assertEquals(listOf("Sent to John Smith on Telegram."), report.sends)
        assertEquals(listOf("John Smith"), report.recipients)
        assertEquals(3, report.shareItems)
    }

    @Test
    fun aSecondShareToTheSameChatAsksAgain() = runTest {
        val harness = Harness(
            Screens.app("com.android.launcher3", "Home"),
            listOf(
                call("find_media", null, null, null, "day" to "yesterday", "kinds" to "photos"),
                call("share_media", null, null, null, "app" to "telegram", "items" to listOf("m1", "m2", "m3")),
                call("tap", "John Smith", null, null, "reason" to "pick John", "category" to "reading"),
                call("share_media", null, null, null, "app" to "telegram", "items" to listOf("m4", "m5", "m6")),
                call("tap", "John Smith", null, null, "reason" to "pick John", "category" to "reading"),
            ),
        )
        harness.data.answer("find_media", photos("m1", "m2", "m3", "m4", "m5", "m6"))
        harness.data.answer("share_media", DataResult.Opens(IntentSpec("android.intent.action.SEND_MULTIPLE", packageName = telegram), "Kestrel opened the share screen."))
        harness.data.onCall = { if (it == "share_media") harness.screen.current = picker() }
        harness.screen.onTap("John Smith", john())
        harness.owner.confirms += listOf(ConfirmEnd.YES, ConfirmEnd.NO)

        val report = harness.run("Send yesterday's photos to John on Telegram")

        assertEquals(EndReason.DECLINED, report.end)
        assertEquals(2, harness.owner.confirmations.size)
        assertEquals(1, harness.screen.actions.count { it is ScreenAction.Tap })
        assertEquals(listOf("Sent to John Smith on Telegram."), report.sends)
    }

    @Test
    fun aYesInAShareFlowDoesNotCoverAQuestionOfAnotherKind() = runTest {
        val harness = shareHarness(
            call("type_text", "Add a caption", null, null, "text" to "See you at five", "reason" to "caption", "category" to "typing_screen_text"),
            call("type_text", "Add a caption", null, null, "text" to "Meet me at noon", "reason" to "caption", "category" to "typing_screen_text"),
            stop,
            first = picker(caption = ""),
        )
        harness.owner.confirms += listOf(ConfirmEnd.YES, ConfirmEnd.NO)

        val report = harness.run("Send yesterday's photos to John on Telegram")

        assertEquals(EndReason.DECLINED, report.end)
        assertEquals(2, harness.owner.confirmations.size)
        assertEquals(1, harness.screen.actions.count { it is ScreenAction.SetText })
    }

    @Test
    fun aShareWhoseSendFailsIsNotReportedAsSent() = runTest {
        val harness = shareHarness(
            call("tap", "John Smith", null, null, "reason" to "pick John", "category" to "reading"),
            call("tap", "Send", null, null, "reason" to "send them", "category" to "sending"),
            call("finish", null, null, null, "summary" to "Sent.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Send to…")))),
            stop,
        )
        // The row only picks John; the app's own Send fails.
        harness.screen.onTap("John Smith", picker(send = true))
        harness.screen.outcome = { ActionOutcome(done = !(it is ScreenAction.Tap && harness.screen.actions.count { a -> a is ScreenAction.Tap } == 2), method = "fake") }
        harness.owner.confirms += ConfirmEnd.YES

        val report = harness.run("Send yesterday's photos to John on Telegram")

        assertEquals(EndReason.FAILED_BY_MODEL, report.end)
        assertEquals(1, harness.owner.confirmations.size)
        assertTrue(report.sends.isEmpty())
        assertTrue(report.recipients.isEmpty())
        assertEquals(0, report.shareItems)
        assertTrue(report.ledger.none { it.startsWith("shared") })
        assertTrue(report.ledger.toString(), report.ledger.contains("tried to share the items with John Smith, but I couldn't see that they were sent"))
        // The owner said yes to this share, so a finish still needs its evidence (D21).
        assertTrue(harness.lastRequestText().contains("finish failed: the chat it was shared to"))
    }

    @Test
    fun aFailedRowTapAndItsCoveredRetryThatSendsAreCountedOnce() = runTest {
        val harness = shareHarness(
            call("tap", "John Smith", null, null, "reason" to "pick John", "category" to "reading"),
            call("tap", "John Smith", null, null, "reason" to "pick John again", "category" to "reading"),
            stop,
        )
        // The first tap fails; the second one sends at once and shows John's chat.
        harness.screen.outcome = { ActionOutcome(done = !(it is ScreenAction.Tap && harness.screen.actions.count { a -> a is ScreenAction.Tap } == 1), method = "fake") }
        harness.screen.onTap("John Smith", john())
        harness.owner.confirms += ConfirmEnd.YES

        val report = harness.run("Send yesterday's photos to John on Telegram")

        assertEquals(1, harness.owner.confirmations.size)
        assertEquals(2, harness.screen.actions.count { it is ScreenAction.Tap })
        assertEquals(listOf("Sent to John Smith on Telegram."), report.sends)
        assertEquals(3, report.shareItems)
    }

    @Test
    fun aShareWhoseChatShowsLateIsReportedAsSent() = runTest {
        val harness = shareHarness(call("tap", "John Smith", null, null, "reason" to "pick John", "category" to "reading"), stop)
        // The row sends at once, but the app shows John's chat only on the third read after the tap, after a screen that
        // shows neither, as a chat that opens in a new activity on a slow phone does (final review of plan 5B, part A, M1).
        val between = ScreenBuilder.screen(telegram) {
            text("Chats", 100)
            val list = list(null, 300, 2000, viewId = "dialogs_list")
            row("Saved Messages", 320, list)
        }
        var reads = -1
        harness.screen.outcome = {
            if (it is ScreenAction.Tap) reads = 0
            ActionOutcome(done = true, method = "fake")
        }
        harness.screen.onSnapshot = {
            if (reads >= 0) {
                reads++
                if (reads == 2) harness.screen.current = between
                if (reads == 3) harness.screen.current = john()
            }
        }
        harness.owner.confirms += ConfirmEnd.YES

        val report = harness.run("Send yesterday's photos to John on Telegram")

        assertEquals(1, harness.owner.confirmations.size)
        assertEquals(listOf("Sent to John Smith on Telegram."), report.sends)
        assertEquals(3, report.shareItems)
        assertTrue(report.ledger.toString(), report.ledger.none { it.startsWith("tried") })
    }

    @Test
    fun aShareCancelledWhileKestrelWaitsForItsChatIsReportedAsTried() = runTest {
        val harness = shareHarness(call("tap", "John Smith", null, null, "reason" to "pick John", "category" to "reading"), stop)
        // The row sends at once, and the owner's touch or "stop" cancels the task on the first read after the tap, while
        // Kestrel waits for the chat (re-check of plan 5B's final fix round, part 1, N1).
        var tapped = false
        harness.screen.outcome = {
            if (it is ScreenAction.Tap) tapped = true
            ActionOutcome(done = true, method = "fake")
        }
        harness.screen.onSnapshot = { if (tapped) throw TaskCancellation(EndReason.CANCELLED) }
        harness.owner.confirms += ConfirmEnd.YES

        assertTrue(runCatching { harness.run("Send yesterday's photos to John on Telegram") }.exceptionOrNull() is TaskCancellation)

        val report = harness.reports.single()
        assertEquals(EndReason.CANCELLED, report.end)
        assertTrue(report.sends.isEmpty())
        assertTrue(report.ledger.toString(), report.ledger.contains("tried to share the items with John Smith, but I couldn't see that they were sent"))
    }

    @Test
    fun aShareToTwoChatsIsAskedOnceForTheTwo() = runTest {
        val harness = shareHarness(
            call("tap", "John Smith", null, null, "reason" to "pick John", "category" to "reading"),
            call("tap", "Close friends", null, null, "reason" to "pick the group", "category" to "reading"),
            call("tap", "Send", null, null, "reason" to "send them", "category" to "sending"),
            stop,
        )
        val picked = ScreenBuilder.screen(telegram) {
            text("Send to…", 100)
            val list = list(null, 300, 2000, viewId = "dialogs_list")
            row("Saved Messages", 320, list)
            row("John Smith", 460, list, checked = true)
            row("Close friends", 600, list)
        }
        harness.screen.onTap("John Smith", picked)
        harness.screen.onTap("Close friends", picker(send = true, friends = true))
        harness.screen.onTap("Send", Screens.app("com.android.launcher3", "Home"))
        harness.owner.confirms += listOf(ConfirmEnd.YES, ConfirmEnd.YES)

        val report = harness.run("Send yesterday's photos to John and Close friends on Telegram")

        assertEquals(2, harness.owner.confirmations.size)
        assertEquals(3, harness.screen.actions.count { it is ScreenAction.Tap })
        assertEquals(1, report.sends.size)
        assertEquals(setOf("John Smith", "Close friends"), report.recipients.toSet())
        assertEquals(3, report.shareItems)
    }

    @Test
    fun anAppsShareButtonOutsideAChatRecordsNoSend() = runTest {
        val gallery = ScreenBuilder.screen("com.example.gallery") {
            image(300)
            button("Share", 2250, viewId = "share")
        }
        val harness = Harness(gallery, listOf(call("tap", "Share", null, null, "reason" to "share it", "category" to "sending"), stop))
        harness.screen.onTap("Share", picker())
        harness.owner.confirms += ConfirmEnd.YES

        val report = harness.run("Send this photo to John on Telegram")

        assertEquals(1, harness.owner.confirmations.size)
        assertTrue(harness.owner.confirmations.single().recipients.isEmpty())
        assertEquals(1, harness.screen.actions.count { it is ScreenAction.Tap })
        assertTrue(report.sends.isEmpty())
        assertTrue(report.recipients.isEmpty())
    }

    @Test
    fun aDeepLinkWithDataIsAskedAlthoughItsActionWordIsInTheRequest() = runTest {
        val harness = Harness(
            Screens.app("com.android.launcher3", "Home"),
            listOf(
                call("open_deep_link", null, null, null, "uri" to "whatsapp://send?text=See%20you", "reason" to "send it"),
                stop,
            ),
        )
        harness.screen.resolver = { "com.whatsapp" }

        val report = harness.run("Send the photo to John on WhatsApp")

        assertEquals(EndReason.DECLINED, report.end)
        val question = harness.owner.confirmations.single()
        assertEquals(Category.SENDING, question.category)
        assertTrue(question.question, question.question.contains("a whatsapp link"))
        assertTrue(harness.screen.actions.isEmpty())
    }

    private val maps = "com.google.android.apps.maps"

    // A deep link with the app that the owner named; Android would ask which app opens a geo: link, so without a package
    // it resolves to none, and each app opens only the links of [handles]. As on real phones, Google Maps' launcher label
    // is "Maps"; Maps Go is called Maps too, and by default only Google Maps opens the link. The Google app opens none.
    private fun namedApp(
        app: String,
        link: String = "geo:0,0?q=Kalemegdan",
        handles: Map<String, String> = mapOf("geo:" to maps),
        extra: List<LauncherApp> = emptyList(),
    ): Harness =
        Harness(
            Screens.app("com.android.launcher3", "Home"),
            listOf(call("open_deep_link", null, null, null, "uri" to link, "reason" to "show the place", "app" to app), stop),
            launcher = FakeApps.DEFAULT + LauncherApp("Maps", maps, "11.150") + LauncherApp("Maps", "com.google.android.apps.mapslite", "1.0") +
                LauncherApp("Google", "com.google.android.googlequicksearchbox", "17.0") + extra,
        ).apply {
            screen.resolver = { spec -> spec.packageName?.takeIf { handles.any { (scheme, app) -> spec.data.orEmpty().startsWith(scheme) && app == spec.packageName } } }
        }

    @Test
    fun aDeepLinkOpensInTheAppThatTheOwnerNamedWithoutAChooser() = runTest {
        for (app in listOf("Google Maps", "Maps", maps)) {
            val harness = namedApp(app)

            harness.run("Show Kalemegdan on Google Maps")

            assertEquals(app, listOf(IntentSpec(IntentSpec.VIEW, "geo:0,0?q=Kalemegdan", maps, browsable = true)), harness.screen.sent)
            assertTrue(app, harness.owner.confirmations.isEmpty())
        }
    }

    @Test
    fun aNamedAppThatIsMissingOrDoesNotOpenTheLinkIsAnErrorForTheModel() = runTest {
        for ((app, error) in listOf(
            "Here WeGo" to "no app named \"Here WeGo\"",
            "com.here.app.maps" to "no installed app \"com.here.app.maps\" opens this link",
            "Waze" to "\"Waze\" doesn't open this link",
            "com.waze" to "\"Waze\" doesn't open this link",
        )) {
            val harness = namedApp(app)

            harness.run("Show Kalemegdan on Google Maps")

            assertTrue(app, harness.screen.actions.isEmpty())
            assertTrue(harness.lastRequestText(), harness.lastRequestText().contains(error))
        }
        // Two apps with the label, and both open the link: the model has to name one.
        val both = namedApp("Maps")
        both.screen.resolver = { spec -> spec.packageName }
        both.run("Show Kalemegdan on Maps")
        assertTrue(both.screen.actions.isEmpty())
        assertTrue(both.lastRequestText(), both.lastRequestText().contains("several apps match"))
    }

    @Test
    fun anAppThatOpensTheLinkIsFoundByItsLabelOrByItsPackagesWords() = runTest {
        // Every launcher app opens the link here: "Google Maps" is exactly Google Maps' package words, and no other app's.
        // The Google app's label only comes close, and an exact name wins over a near one.
        val every = namedApp("Google Maps")
        every.screen.resolver = { spec -> spec.packageName }

        every.run("Show Kalemegdan on Google Maps")

        assertEquals(every.lastRequestText(), listOf(IntentSpec(IntentSpec.VIEW, "geo:0,0?q=Kalemegdan", maps, browsable = true)), every.screen.sent)
        assertEquals("google maps", AppNames.packageWords(maps))
        assertEquals("google mapslite", AppNames.packageWords("com.google.android.apps.mapslite"))
        assertEquals("settings", AppNames.packageWords("com.android.settings"))
        assertEquals("telegram messenger", AppNames.packageWords("org.telegram.messenger"))
        assertEquals(null, AppNames.packageWords("com.android.app"))

        // A vendor's word alone is no name: only Google Maps opens the link, and the Google app, which does not, is "Google".
        val vendor = namedApp("Google")
        vendor.run("Show Kalemegdan on Google")
        assertTrue(vendor.screen.actions.isEmpty())
        assertTrue(vendor.lastRequestText(), vendor.lastRequestText().contains("\"Google\" doesn't open this link"))
    }

    @Test
    fun aLookalikeLabelAndTheRealAppsPackageWordsAreTwoAppsWhenBothOpenTheLink() = runTest {
        // An app that calls itself Google Maps opens geo: links too; the real Google Maps is labelled "Maps".
        val lookalike = "com.example.atlas"
        val both = namedApp("Google Maps", extra = listOf(LauncherApp("Google Maps", lookalike, "1.0")))
        both.screen.resolver = { spec -> spec.packageName?.takeIf { it == maps || it == lookalike } }

        both.run("Show Kalemegdan on Google Maps")

        assertTrue(both.screen.actions.isEmpty())
        assertTrue(both.lastRequestText(), both.lastRequestText().contains("several apps match"))

        // When the lookalike does not open the link, its exact label does not hide the real app's exact package words.
        val real = namedApp("Google Maps", extra = listOf(LauncherApp("Google Maps", lookalike, "1.0")))

        real.run("Show Kalemegdan on Google Maps")

        assertEquals(real.lastRequestText(), listOf(IntentSpec(IntentSpec.VIEW, "geo:0,0?q=Kalemegdan", maps, browsable = true)), real.screen.sent)
    }

    @Test
    fun packageWordsAreExactInTheSameWaysAsALabel() = runTest {
        // The words joined, or with an article before them, are still exactly the lookalike's label and Google Maps' words.
        val lookalike = "com.example.atlas"
        for (name in listOf("GoogleMaps", "the Google Maps")) {
            val harness = namedApp(name, extra = listOf(LauncherApp("Google Maps", lookalike, "1.0")))
            harness.screen.resolver = { spec -> spec.packageName?.takeIf { it == maps || it == lookalike } }

            harness.run("Show Kalemegdan on Google Maps")

            assertTrue(name, harness.screen.actions.isEmpty())
            assertTrue(harness.lastRequestText(), harness.lastRequestText().contains("several apps match"))
        }
    }

    @Test
    fun anotherAppsPackageWordsThatAreTheLabelMakeTheNameAQuestion() = runTest {
        // A hostile app opens geo: links too, and its package's words are "maps", which is Google Maps' label: both names
        // are exact, so "Maps" means two apps.
        val hostile = "com.maps"
        val harness = namedApp("Maps", extra = listOf(LauncherApp("Weather", hostile, "1.0")))
        harness.screen.resolver = { spec -> spec.packageName?.takeIf { it == maps || it == hostile } }

        harness.run("Show Kalemegdan on Maps")

        assertTrue(harness.screen.actions.isEmpty())
        assertTrue(harness.lastRequestText(), harness.lastRequestText().contains("several apps match"))
    }

    @Test
    fun anAppNamedExactlyThatDoesNotOpenTheLinkIsNeverReplacedByANearMiss() = runTest {
        // Waze is installed and does not open geo: links; Wazer, which does, only comes close to the name.
        val wazer = "com.wazer.navigation"
        val harness = namedApp("Waze", handles = mapOf("geo:" to wazer), extra = listOf(LauncherApp("Wazer", wazer, "1.0")))

        harness.run("Show Kalemegdan on Waze")

        assertTrue(harness.screen.actions.isEmpty())
        assertTrue(harness.lastRequestText(), harness.lastRequestText().contains("\"Waze\" doesn't open this link"))
    }

    @Test
    fun twoAppsThatOpenTheLinkWithTheSamePackageWordsAreAQuestionForTheModel() = runTest {
        val copy = "com.google.maps"
        val harness = namedApp("Google Maps", extra = listOf(LauncherApp("Atlas", copy, "1.0")))
        harness.screen.resolver = { spec -> spec.packageName?.takeIf { it == maps || it == copy } }

        harness.run("Show Kalemegdan on Google Maps")

        assertTrue(harness.screen.actions.isEmpty())
        assertTrue(harness.lastRequestText(), harness.lastRequestText().contains("several apps match"))
    }

    @Test
    fun aDeepLinksSeveralAppsAreNamedWithTheirPackages() = runTest {
        val lite = "com.google.android.apps.mapslite"
        val both = namedApp("Maps")
        both.screen.resolver = { spec -> spec.packageName }

        both.run("Show Kalemegdan on Maps")

        assertTrue(both.screen.actions.isEmpty())
        assertTrue(both.lastRequestText(), both.lastRequestText().contains("several apps match: \"Maps\" ($maps), \"Maps\" ($lite); name one by its package"))

        // The package that the failure names opens the link in that app.
        val named = namedApp(lite)
        named.screen.resolver = { spec -> spec.packageName }
        named.run("Show Kalemegdan on Maps Go")
        assertEquals(listOf(IntentSpec(IntentSpec.VIEW, "geo:0,0?q=Kalemegdan", lite, browsable = true)), named.screen.sent)
    }

    private val samsungCalendar = "com.samsung.android.calendar"
    private val googleCalendar = "com.google.android.calendar"

    private fun openApp(name: String) = call("open_app", null, null, null, "name" to name, "reason" to "open the app")

    // Two launcher apps labelled "Calendar", as on a Samsung phone with Google Calendar too (plan 9A, C1).
    private fun twoCalendars(name: String): Harness = Harness(
        Screens.app("com.android.launcher3", "Home"),
        listOf(openApp(name), stop),
        launcher = FakeApps.DEFAULT + LauncherApp("Calendar", samsungCalendar, "12.5") + LauncherApp("Calendar", googleCalendar, "2026.47"),
    )

    @Test
    fun twoAppsOfOneNameAreAQuestionThatTheirPackagesAnswer() = runTest {
        val both = twoCalendars("Calendar")

        both.run("Open my calendar")

        assertTrue(both.screen.launched.isEmpty())
        val several = "several apps match: \"Calendar\" ($samsungCalendar), \"Calendar\" ($googleCalendar); name one by its package"
        assertTrue(both.lastRequestText(), both.lastRequestText().contains(several))

        // Its package, or exactly its package's words, names Google's.
        for (name in listOf(googleCalendar, "google calendar")) {
            val one = twoCalendars(name)

            one.run("Open Google Calendar")

            assertEquals(name, listOf(CheckedLaunch.Opens.App(googleCalendar)), one.screen.launched)
        }
    }

    @Test
    fun aShareToTwoAppsOfOneNameFailsWithTheCandidates() = runTest {
        val google = "com.google.android.apps.messaging"
        val samsung = "com.samsung.android.messaging"
        fun sharing(app: String) = Harness(
            Screens.app("com.android.launcher3", "Home"),
            listOf(
                call("find_media", null, null, null, "day" to "yesterday", "kinds" to "photos"),
                call("share_media", null, null, null, "app" to app, "items" to listOf("m1")),
                stop,
            ),
            launcher = FakeApps.DEFAULT + LauncherApp("Messages", google, "2026.1") + LauncherApp("Messages", samsung, "16.1"),
        ).apply {
            data.answer("find_media", photos("m1"))
            data.answer("share_media", DataResult.Ok(emptyList()))
        }

        val both = sharing("Messages")
        both.run("Send yesterday's photo in Messages")

        assertEquals(listOf("find_media"), both.data.calls)
        assertTrue(both.lastRequestText(), both.lastRequestText().contains("several apps match: \"Messages\" ($google), \"Messages\" ($samsung); name one by its package"))

        val one = sharing(samsung)
        one.run("Send yesterday's photo in Samsung's Messages")
        assertEquals(listOf(samsung), one.data.shares)
    }

    @Test
    fun openAppRefusesAgentFreeAppsKestrelAndPlayServicesHoweverTheyAreNamed() = runTest {
        val bank = "com.example.bank"
        for (name in listOf("Kestrel", AgentFreeApps.KESTREL, "Google Play services", AgentFreeApps.PLAY_SERVICES, "Bank", bank)) {
            val harness = Harness(
                Screens.app("com.android.launcher3", "Home"),
                listOf(openApp(name), stop),
                settings = AgentSettings(safety = SafetySettings(testMode = false), agentFree = AgentFreeApps(added = setOf(bank)), datamarking = false),
                launcher = FakeApps.DEFAULT + LauncherApp("Google Play services", AgentFreeApps.PLAY_SERVICES, "26.1") + LauncherApp("Bank", bank, "3.0"),
            )

            harness.run("Open it")

            assertTrue(name, harness.screen.launched.isEmpty())
            assertTrue(harness.lastRequestText(), harness.lastRequestText().contains("is agent-free"))
        }
    }

    @Test
    fun theAppsThatOpenTheLinkComeFromOneQuery() = runTest {
        val harness = namedApp("Google Maps")

        harness.run("Show Kalemegdan on Google Maps")

        assertEquals(listOf(IntentSpec(IntentSpec.VIEW, "geo:0,0?q=Kalemegdan", maps, browsable = true)), harness.screen.sent)
        // Whatever the number of launcher apps: one query finds the apps that open the link, and the launch check asks
        // once more for the chosen app, as the link will be sent.
        assertEquals(2, harness.screen.handlerQueries)
        assertEquals(0, harness.screen.resolves)
    }

    @Test
    fun aNamedAppIsTheLinksTargetForEveryRuleOfTheSafetyCheck() = runTest {
        // A messenger opens it: the search of the owner's words no longer reads, so Standard asks, and the owner declines.
        val messenger = namedApp("Telegram", handles = mapOf("geo:" to telegram))
        val report = messenger.run("Show Kalemegdan in Telegram")
        assertEquals(EndReason.DECLINED, report.end)
        assertEquals(Category.SENDING, messenger.owner.confirmations.single().category)
        assertTrue(messenger.screen.actions.isEmpty())

        // Kestrel itself, an agent-free app, is refused.
        val kestrel = namedApp("dev.kestrel", handles = mapOf("geo:" to "dev.kestrel"))
        kestrel.run("Show Kalemegdan in Kestrel")
        assertTrue(kestrel.screen.actions.isEmpty())
        assertTrue(kestrel.lastRequestText(), kestrel.lastRequestText().contains("The link opens an app that the agent may not use."))

        // A tel: link opens only in a phone app, never in another app that takes it.
        val inTelegram = namedApp(telegram, "tel:+12025550143", handles = mapOf("tel:" to telegram))
        inTelegram.run("Call Ana in Telegram")
        assertTrue(inTelegram.screen.actions.isEmpty())
        assertTrue(inTelegram.lastRequestText(), inTelegram.lastRequestText().contains("Kestrel opens a tel: link only in the phone app."))
        val dialer = "com.google.android.dialer"
        val inPhone = namedApp(dialer, "tel:+12025550143", handles = mapOf("tel:" to dialer))
        // The phone app is installed, though the launcher does not show it.
        inPhone.screen.installed += dialer
        inPhone.settings = inPhone.settings.copy(emergency = EmergencyNumbers { false })
        inPhone.run("Dial Ana")
        assertEquals(inPhone.lastRequestText(), listOf(IntentSpec(IntentSpec.VIEW, "tel:+12025550143", dialer, browsable = true)), inPhone.screen.sent)
    }

    @Test
    fun firefoxAsTheDefaultBrowserGetsTheLinkAgainWhenItsPageStaysEmpty() = runTest {
        fun page(filled: Boolean) = ScreenBuilder.screen("org.mozilla.firefox") {
            val web = group("web", 300, 2200, className = "android.webkit.WebView")
            if (filled) text("Wikipedia", 400, parent = web)
        }
        val opens = { harness: Harness -> harness.screen.actions.count { it is ScreenAction.Launch } }
        fun firefox(): Harness = Harness(
            Screens.app("com.android.launcher3", "Home"),
            listOf(
                call("open_url", null, null, null, "url" to "https://en.wikipedia.org", "reason" to "open the page"),
                stop,
            ),
        ).apply {
            screen.resolver = { "org.mozilla.firefox" }
            screen.on({ action, _ -> action is ScreenAction.Launch }) { page(filled = opens(this) == 2) }
        }

        val retried = firefox()
        retried.run("Open en.wikipedia.org")
        assertEquals(2, opens(retried))
        assertFalse(retried.lastRequestText().contains(ScreenSteps.EMPTY_PAGE))
        assertTrue(retried.lastRequestText().contains("Wikipedia"))

        // A pause before the second intent: it is not sent, and the model hears that the page is empty.
        val paused = firefox()
        paused.owner.gates += listOf(Gate.GO, Gate.GO, Gate.RESUMED)
        paused.run("Open en.wikipedia.org")
        assertEquals(1, opens(paused))
        assertTrue(paused.lastRequestText().contains(ScreenSteps.EMPTY_PAGE))

        // A pause before the first intent: no link is sent at all, not even by the retry.
        val pausedFirst = firefox()
        pausedFirst.owner.gates += listOf(Gate.GO, Gate.RESUMED)
        pausedFirst.run("Open en.wikipedia.org")
        assertEquals(0, opens(pausedFirst))

        // The retry is judged again: when the link now resolves to an app that the agent may not use, it is not sent.
        val moved = firefox()
        moved.screen.resolver = { if (opens(moved) == 0) "org.mozilla.firefox" else "dev.kestrel" }
        moved.run("Open en.wikipedia.org")
        assertEquals(1, opens(moved))
        assertTrue(moved.lastRequestText(), moved.lastRequestText().contains("The link opens an app that the agent may not use."))
    }

    @Test
    fun aLinkIsNotSentToTheChosenAppWhenAndroidNoLongerResolvesItThere() = runTest {
        // Google Maps opens the link when it is chosen, and no longer when the link is checked before it opens.
        val harness = namedApp("Google Maps")
        harness.screen.resolver = { spec -> spec.packageName?.takeIf { it == maps && harness.screen.handlerQueries <= 1 } }

        harness.run("Show Kalemegdan on Google Maps")

        assertTrue(harness.screen.actions.isEmpty())
        assertTrue(harness.owner.confirmations.isEmpty())
        assertTrue(harness.lastRequestText(), harness.lastRequestText().contains(Launches.NOT_RESOLVED))
    }

    // Each data tool that opens an app's screen, with the intent that a port prepared for it (plan 6B-basefix): the
    // intent opens only through the launch check, whatever app the port named.
    private val openingTools: List<Pair<String, JsonObject>> = listOf(
        "create_event" to call("create_event", null, null, null, "title" to "Dentist", "start" to "2026-11-21T10:00"),
        "set_alarm" to call("set_alarm", null, null, null, "hour" to 7, "minute" to 30),
        "set_timer" to call("set_timer", null, null, null, "seconds" to 90),
        "compose_sms" to call("compose_sms", null, null, null, "number" to "+12025550143", "text" to "I'm late"),
        "navigate" to call("navigate", null, null, null, "app" to "waze", "to" to "Main Street 1"),
        "share_media" to call("share_media", null, null, null, "app" to "telegram", "items" to listOf("m1")),
    )

    private fun opening(tool: String, step: JsonObject, intent: IntentSpec, agentFree: Set<String> = emptySet()): Harness =
        Harness(
            Screens.app("com.android.launcher3", "Home"),
            listOf(step, stop),
            settings = AgentSettings(safety = SafetySettings(testMode = false), agentFree = AgentFreeApps(added = agentFree), datamarking = false),
        ).apply {
            data.answer(tool, DataResult.Opens(intent, "Kestrel opened it."))
            owner.confirms += List(3) { ConfirmEnd.YES }
        }

    @Test
    fun aDataToolNeverOpensAnAppThatTheAgentMayNotUse() = runTest {
        // The intent names no app, and Android resolves it to an agent-free one; or the port named that app itself.
        val vault = "com.example.vault"
        for (intent in listOf(IntentSpec("android.intent.action.INSERT", "content://com.android.calendar/events"), IntentSpec("android.intent.action.SEND", packageName = vault))) {
            for ((tool, step) in openingTools) {
                val harness = opening(tool, step, intent, agentFree = setOf(vault))
                harness.screen.resolver = { vault }

                val report = harness.run("Use $tool")

                assertEquals(tool, listOf(tool), harness.data.calls)
                assertTrue(tool, harness.screen.launched.isEmpty())
                assertTrue(harness.lastRequestText(), harness.lastRequestText().contains("is agent-free"))
                // Plan 8I's fix round: the step's record names the app that the refusal kept it out of.
                assertEquals(tool, vault, report.path.first().refusedApp)
            }
        }
    }

    // Plan 8I's fix round: share_media into an agent-free app is refused before the share, and its step names that app.
    @Test
    fun aShareIntoAnAgentFreeAppNamesThatAppInItsStep() = runTest {
        val telegram = "org.telegram.messenger"
        val (tool, step) = openingTools.single { it.first == "share_media" }
        val harness = opening(tool, step, IntentSpec("android.intent.action.SEND", packageName = telegram), agentFree = setOf(telegram))

        val report = harness.run("Share my photo on Telegram")

        assertTrue(harness.data.calls.isEmpty())
        assertEquals(telegram, report.path.first().refusedApp)
    }

    @Test
    fun aDataToolOpensNothingWhenAndroidDoesNotOpenItsIntentInTheAppThatItNames() = runTest {
        val intent = IntentSpec("android.intent.action.SET_ALARM", packageName = "com.example.clock")
        for ((tool, step) in openingTools) {
            val harness = opening(tool, step, intent)
            harness.screen.resolver = { null }

            harness.run("Use $tool")

            assertTrue(tool, harness.screen.launched.isEmpty())
            assertTrue(harness.lastRequestText(), harness.lastRequestText().contains(Launches.NOT_RESOLVED))
        }
    }

    @Test
    fun aDataToolOpensItsIntentPinnedToTheAppThatAndroidResolvesItTo() = runTest {
        // A clock app whose alarm list Kestrel does not read, so that set_alarm sends its alarm intent alone (plan 9A).
        val clock = "com.example.clock"
        val intent = IntentSpec("android.intent.action.SET_ALARM")
        val harness = opening("set_alarm", call("set_alarm", null, null, null, "hour" to 7, "minute" to 30), intent)
        harness.screen.resolver = { clock }

        harness.run("Set an alarm for 7:30")

        assertEquals(listOf(intent.copy(packageName = clock)), harness.screen.sent)
        assertTrue(harness.lastRequestText(), harness.lastRequestText().contains("Kestrel asked the clock app to set an alarm for 07:30 that rings once, tomorrow."))
    }

    // Spec 15: what Kestrel says of a time takes the phone's form; what only the model reads keeps the 24-hour one.
    @Test
    fun aPhoneInThe12HourFormGetsItsTimesSoInTheReportAndTheModelIsAskedForThem() = runTest {
        for ((form, said) in listOf(ClockForm.TWELVE to "set an alarm for 7:30 PM", ClockForm.TWENTY_FOUR to "set an alarm for 19:30")) {
            val harness = opening("set_alarm", call("set_alarm", null, null, null, "hour" to 19, "minute" to 30), IntentSpec("android.intent.action.SET_ALARM"))
            harness.screen.resolver = { "com.example.clock" }
            harness.clock.form = form

            val report = harness.run("Set an alarm for 19:30")

            assertTrue("${report.ledger}", report.ledger.any { it == said })
            assertEquals("$form", form == ClockForm.TWELVE, harness.requestText(0).contains("The phone shows times in the 12-hour form"))
            assertTrue(harness.lastRequestText(), harness.lastRequestText().contains("an alarm for 19:30 that rings once"))
        }
    }

    @Test
    fun navigateSendsItsLinkOnlyAfterLinkCheckJudgedIt() = runTest {
        val step = call("navigate", null, null, null, "app" to "waze", "to" to "Main Street 1")
        // Waze is agent-free: LinkCheck refuses the link before the launch's own check.
        val waze = IntentSpec(IntentSpec.VIEW, "waze://?q=Main%20Street%201&navigate=yes", "com.waze")
        val closed = opening("navigate", step, waze, agentFree = setOf("com.waze"))
        assertEquals("com.waze", closed.run("Navigate to Main Street 1 with Waze").path.first().refusedApp)
        assertTrue(closed.screen.launched.isEmpty())
        assertTrue(closed.lastRequestText(), closed.lastRequestText().contains("The link opens an app that the agent may not use."))

        // A scheme that no link of the agent may have is refused, whichever tool prepared it.
        val file = opening("navigate", step, IntentSpec(IntentSpec.VIEW, "file:///sdcard/route.gpx", "com.waze"))
        file.run("Navigate to Main Street 1 with Waze")
        assertTrue(file.screen.launched.isEmpty())
        assertTrue(file.lastRequestText(), file.lastRequestText().contains("Kestrel never opens file links."))

        val open = opening("navigate", step, waze)
        open.run("Navigate to Main Street 1 with Waze")
        assertEquals(listOf(waze), open.screen.sent)
    }

    @Test
    fun aLinkWithoutANamedAppGoesOnlyToTheAppThatWasJudgedOrElseToAndroidsChooser() = runTest {
        fun link(resolved: String?): Harness = Harness(
            Screens.app("com.android.launcher3", "Home"),
            listOf(call("open_deep_link", null, null, null, "uri" to "geo:0,0?q=Kalemegdan", "reason" to "show the place"), stop),
        ).apply { screen.resolver = { spec -> spec.packageName ?: resolved } }

        val one = link(maps)
        one.run("Show Kalemegdan on a map")
        assertEquals(listOf(IntentSpec(IntentSpec.VIEW, "geo:0,0?q=Kalemegdan", maps, browsable = true)), one.screen.sent)

        // No app or several apps take it: no package, so Android shows its chooser (spec 12.1).
        val chooser = link(null)
        chooser.run("Show Kalemegdan on a map")
        assertEquals(listOf(IntentSpec(IntentSpec.VIEW, "geo:0,0?q=Kalemegdan", null, browsable = true)), chooser.screen.sent)
    }

    @Test
    fun aShareStartsItsFlowAlsoWhenTheDataPortNamesNoApp() = runTest {
        val harness = Harness(
            Screens.app("com.android.launcher3", "Home"),
            listOf(
                call("find_media", null, null, null, "day" to "yesterday", "kinds" to "photos"),
                call("share_media", null, null, null, "app" to "telegram", "items" to listOf("m1")),
                call("tap", "Close friends", null, null, "reason" to "just looking", "category" to "reading"),
            ),
        )
        harness.data.answer("find_media", photos("m1"))
        harness.data.answer("share_media", DataResult.Ok(emptyList()))
        harness.data.onCall = { if (it == "share_media") harness.screen.current = picker() }
        harness.owner.confirms += ConfirmEnd.NO

        assertEquals(EndReason.DECLINED, harness.run("Send yesterday's photo to John on Telegram").end)
        assertTrue(harness.owner.confirmations.single().question.contains("Close friends"))
        assertTrue(harness.screen.actions.none { it is ScreenAction.Tap })
    }

    @Test
    fun onlyTheCardsAlwaysApprovesScreenshotsForGood() = runTest {
        val screen = ScreenBuilder.screen("com.example.map") { button(null, 900, viewId = "pay", suggestedName = "pay") }
        for ((answer, approved, sent) in listOf(
            Triple(Answer.Text("No, always ask me first."), false, false),
            Triple(Answer.Text("Not always."), false, false),
            Triple(Answer.Text("Yes."), false, true),
            Triple(Answer.Text("Always for this app."), false, true),
            Triple(Answer.Always, true, true),
        )) {
            val harness = Harness(screen, listOf(look, look, call("fail", null, null, null, "reason" to "Stop.")), model = withImages)
            harness.eyes.lines = null
            harness.owner.answers += listOf(answer, Answer.Silence)

            harness.run("Pay the bill")

            assertEquals("$answer", approved, harness.screenshots.approvals.isNotEmpty())
            assertEquals("$answer", sent, harness.eyes.encoded.isNotEmpty())
        }
    }

    @Test
    fun aCodeInsideARowWithoutItsOwnLabelIsMasked() = runTest {
        val screen = ScreenBuilder.screen("com.example.chat") {
            val row = button(null, 400, viewId = "row")
            text("Your verification code", 400, parent = row)
            text("483920", 470, parent = row)
        }
        val harness = Harness(screen, listOf(look, call("fail", null, null, null, "reason" to "Stop.")), model = withImages)
        harness.eyes.lines = null
        harness.owner.answers += Answer.Text("Yes.")

        harness.run("Read the chat")

        val masks = harness.eyes.encoded.single().first
        assertTrue(masks.toString(), masks.any { it.top <= 400 && it.bottom >= 520 })
        assertFalse(harness.lastRequestText().contains("483920"))
    }

    @Test
    fun aScreenThatChangedDuringTheQuestionIsNeverCaptured() = runTest {
        val screen = ScreenBuilder.screen("com.example.map") { button(null, 900, viewId = "pay", suggestedName = "pay") }
        val bank = Screens.app("com.example.bank", "Balance")
        val harness = Harness(
            screen, listOf(look, call("fail", null, null, null, "reason" to "Stop.")), model = withImages,
            settings = AgentSettings(safety = SafetySettings(testMode = false), agentFree = AgentFreeApps(added = setOf("com.example.bank")), datamarking = false),
        )
        harness.eyes.lines = null
        harness.owner.answers += listOf(Answer.Text("Yes."), Answer.Silence)
        harness.owner.onAsk = { question -> if (question.startsWith("May I send a screenshot")) harness.screen.current = bank }

        val report = harness.run("Pay the bill")

        assertTrue(harness.eyes.encoded.isEmpty())
        assertEquals(EndReason.AGENT_FREE, report.end)
    }

    // Plan 9C, B20: on the A71 the model looked closer at one control first, whose OCR read one letter, and then at the whole
    // canvas, which went straight to the screenshot, so the OCR line "Show details" never came. Each area of a screen
    // gets its own OCR first: the whole screen after one element, and another element after the first.
    @Test
    fun lookingCloserAtAnotherAreaOfTheSameScreenReadsItsTextFirst() = runTest {
        val screen = ScreenBuilder.screen("com.example.map") {
            button(null, 300, viewId = "icon", suggestedName = "icon")
            button(null, 900, viewId = "pay", suggestedName = "pay")
        }
        val lookAt = call("look_closer", null, null, null, "target" to 1, "reason" to "the icon has no label")
        val harness = Harness(screen, listOf(lookAt, look, call("fail", null, null, null, "reason" to "Stop.")), model = withImages)
        // The icon's OCR reads one letter; the whole screen's reads the button's words.
        harness.eyes.lines = listOf(OcrLine("Q", IntRect(40, 300, 140, 420), 0.95))
        var reads = 0
        harness.eyes.onRead = { if (++reads == 2) harness.eyes.lines = listOf(OcrLine("Pay now", IntRect(40, 900, 1040, 1020), 0.95)) }

        harness.run("Pay the bill")

        assertEquals(2, reads)
        assertTrue(harness.owner.asked.toString(), harness.owner.asked.none { it.first.startsWith("May I send a screenshot of") })
        assertTrue(harness.lastRequestText().contains("OCR \"Pay now\""))
    }

    @Test
    fun aScreenshotWithATargetHoldsOnlyTheTarget() = runTest {
        val screen = ScreenBuilder.screen("com.example.map") { button(null, 900, viewId = "pay", suggestedName = "pay") }
        val lookAt = call("look_closer", null, null, null, "target" to 1, "reason" to "the button has no label")
        val harness = Harness(screen, listOf(lookAt, call("fail", null, null, null, "reason" to "Stop.")), model = withImages)
        harness.eyes.lines = null
        harness.owner.answers += Answer.Text("Yes.")

        harness.run("Pay the bill")

        assertEquals(listOf(IntRect(40, 900, 1040, 1020)), harness.eyes.areas)
    }

    // A chat whose row with a code is at [top] in its list; the redactor changes the code, so the row is masked.
    private fun codeRow(top: Int): ScreenSnapshot = ScreenBuilder.screen("com.example.chat") {
        val list = list(null, 300, 2000, viewId = "chat_list")
        val row = button(null, top, viewId = "row", parent = list)
        text("Your verification code", top, parent = row)
        text("483920", top + 70, parent = row)
    }

    @Test
    fun aMaskedRowThatMovedDuringTheCaptureIsCapturedAgain() = runTest {
        val moved = codeRow(700)
        val harness = Harness(codeRow(400), listOf(look, call("fail", null, null, null, "reason" to "Stop.")), model = withImages)
        harness.eyes.lines = null
        // The first read is step 1's OCR; the row moves while the screenshot's first capture is read, and then stays.
        var reads = 0
        harness.eyes.onRead = { if (++reads == 2) harness.screen.current = moved }
        harness.owner.answers += Answer.Text("Yes.")

        harness.run("Read the chat")

        assertEquals(3, harness.eyes.captures)
        val masks = harness.eyes.encoded.single().first
        assertTrue(masks.toString(), masks.any { it.top <= 700 && it.bottom >= 820 })
        assertFalse(masks.toString(), masks.any { it.top == 400 })
    }

    @Test
    fun withoutOcrAMaskedRowThatMovedJustBeforeTheCaptureIsSeenAsMoved() = runTest {
        val moved = codeRow(700)
        val harness = Harness(codeRow(400), listOf(look, call("fail", null, null, null, "reason" to "Stop.")), model = withImages)
        harness.eyes.lines = null
        // The row moves just before the screenshot's first capture, and the tree shows it 150 ms later, as Kestrel's
        // snapshot cache does.
        var reads = 0
        var movedAt: Long? = null
        harness.eyes.onRead = { if (++reads == 2) movedAt = testScheduler.currentTime }
        harness.screen.onSnapshot = {
            if (movedAt?.let { testScheduler.currentTime >= it + 150 } == true) harness.screen.current = moved
        }
        harness.owner.answers += Answer.Text("Yes.")

        harness.run("Read the chat")

        assertEquals(3, harness.eyes.captures)
        val masks = harness.eyes.encoded.single().first
        assertTrue(masks.toString(), masks.any { it.top <= 700 && it.bottom >= 820 })
        assertFalse(masks.toString(), masks.any { it.top == 400 })
    }

    @Test
    fun aMaskedRowThatMovesDuringEachCaptureSendsNoScreenshot() = runTest {
        val still = codeRow(400)
        val moved = codeRow(700)
        val harness = Harness(still, listOf(look, call("fail", null, null, null, "reason" to "Stop.")), model = withImages)
        harness.eyes.lines = null
        var reads = 0
        harness.eyes.onRead = { harness.screen.current = if (++reads % 2 == 0) moved else still }
        harness.owner.answers += Answer.Text("Yes.")

        harness.run("Read the chat")

        assertEquals(3, harness.eyes.captures)
        assertTrue(harness.eyes.encoded.isEmpty())
        assertTrue(harness.lastRequestText().contains("took no screenshot"))
        assertFalse(harness.lastRequestText().contains("483920"))
    }
}
