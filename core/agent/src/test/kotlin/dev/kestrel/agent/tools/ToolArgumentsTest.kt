package dev.kestrel.agent.tools

import dev.kestrel.agent.CallFault
import dev.kestrel.agent.CallRule
import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.StepNote
import dev.kestrel.agent.goal.ChecklistDraft
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.agent.loop.LoopStart
import dev.kestrel.agent.observe.ObservationBuilder
import dev.kestrel.agent.observe.ObservationInput
import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.observe.TestTree
import dev.kestrel.agent.port.FileSort
import dev.kestrel.agent.port.FileType
import dev.kestrel.agent.port.OcrLine
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Category
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.TextPlace
import dev.kestrel.safety.Vault
import dev.kestrel.screen.model.IntRect
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** Design D4 and D10 of sub-project 5: a call's arguments against its schema, its limits and the newest observation. */
class ToolArgumentsTest {
    private val vault = Vault()

    /** [1] a button, [2] a field and [3] an OCR line. */
    private val table: ObservationTable = run {
        val tree = TestTree()
        tree.add(200, "Send", clickable = true, className = "android.widget.Button")
        tree.add(1800, hint = "Message", editable = true, className = "android.widget.EditText")
        val ocr = listOf(OcrLine("Pay", IntRect(0, 1000, 200, 1100), 0.9))
        ObservationBuilder(Redactor(vault), AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, tree.snapshot(), "Chat", ocr = ocr)).table
    }

    /** [1] a button and [2] a slider. */
    private val sliders: ObservationTable = run {
        val tree = TestTree("com.android.settings")
        tree.add(200, "Done", clickable = true, className = "android.widget.Button")
        tree.add(600, description = "Display brightness", className = "android.widget.SeekBar", slider = true, sliderPercent = 40)
        ObservationBuilder(Redactor(vault), AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, tree.snapshot(), "Settings")).table
    }

    private fun parse(name: String, json: String, table: ObservationTable = this.table): ParsedCall =
        ToolArguments.parse(name, Json.parseToJsonElement(json).jsonObject, table, vault, Capabilities.ALL)

    private fun valid(name: String, json: String): AgentCall = (parse(name, json) as ParsedCall.Valid).call

    // Models leave an optional field out as null, "" or 0, and write an hour with one digit.
    @Test
    fun aWaitForATimeHasALengthOrAnEndInTheFormsThatModelsWrite() {
        assertEquals(AgentCall.WaitForTime(20, null), valid("wait_for_time", """{"seconds": 20, "clock": ""}"""))
        assertEquals(AgentCall.WaitForTime(null, LocalTime.of(14, 33)), valid("wait_for_time", """{"seconds": 0, "clock": "14:33"}"""))
        assertEquals(AgentCall.WaitForTime(null, LocalTime.of(9, 5)), valid("wait_for_time", """{"clock": "9:05"}"""))
        assertEquals(CallFault(CallRule.MISSING_ARGUMENT, "seconds"), fault("wait_for_time", "{}"))
        assertEquals(CallFault(CallRule.BAD_FORMAT, "clock"), fault("wait_for_time", """{"seconds": 20, "clock": "14:33"}"""))
        assertEquals(CallFault(CallRule.BAD_FORMAT, "clock"), fault("wait_for_time", """{"clock": "24:10"}"""))
    }

    private fun checklistError(json: String) = (valid("update_checklist", json) as AgentCall.UpdateChecklist).errors.single()

    private fun invalid(name: String, json: String): String = (parse(name, json) as ParsedCall.Invalid).reason

    private fun fault(name: String, json: String): CallFault = (parse(name, json) as ParsedCall.Invalid).fault

    // The evaluation's record names the rule that an invalid call broke and the argument that it names, never a text (spec 16.5).
    @Test
    fun everyInvalidCallNamesTheRuleThatItBrokeAndItsArgument() {
        assertEquals(CallFault(CallRule.UNKNOWN_TOOL), fault("drag", "{}"))
        assertEquals(CallFault(CallRule.MISSING_ARGUMENT, "reason"), fault("tap", """{"target": 1, "category": "reading"}"""))
        assertEquals(CallFault(CallRule.NOT_INTEGER, "target"), fault("tap", """{"target": "1", "reason": "r", "category": "reading"}"""))
        assertEquals(CallFault(CallRule.NOT_INTEGER, "target"), fault("tap", """{"target": "[1", "reason": "r", "category": "reading"}"""))
        assertEquals(CallFault(CallRule.NO_SUCH_TARGET, "target"), fault("tap", """{"target": "[99]", "reason": "r", "category": "reading"}"""))
        assertEquals(CallFault(CallRule.NOT_IN_LIST, "category"), fault("tap", """{"target": 1, "reason": "r", "category": "harmless"}"""))
        assertEquals(CallFault(CallRule.NOT_STRING, "text"), fault("type_text", """{"target": 2, "text": 5, "reason": "r", "category": "typing_request"}"""))
        assertEquals(CallFault(CallRule.NOT_IN_LIST, "at"), fault("type_text", """{"target": 2, "text": "x", "at": "middle", "reason": "r", "category": "typing_request"}"""))
        assertEquals(CallFault(CallRule.EMPTY, "question"), fault("ask_user", """{"question": " "}"""))
        assertEquals(CallFault(CallRule.TOO_LONG, "reason"), fault("back", """{"reason": "${"x".repeat(121)}"}"""))
        assertEquals(CallFault(CallRule.BAD_FORMAT, "clock"), fault("wait_for_time", """{"clock": "half past two"}"""))
        assertEquals(CallFault(CallRule.OUT_OF_RANGE, "seconds"), fault("wait", """{"seconds": 11, "reason": "r"}"""))
        assertEquals(CallFault(CallRule.NOT_BOOLEAN, "evidence.checked"), fault("finish", """{"summary": "Done.", "evidence": [{"target": 1, "checked": "yes"}]}"""))
        assertEquals(CallFault(CallRule.NOT_ARRAY, "evidence"), fault("finish", """{"summary": "Done.", "evidence": "all"}"""))
        assertEquals(CallFault(CallRule.NOT_OBJECT, "notes"), fault("finish", """{"summary": "Done.", "evidence": [{"target": 1}], "notes": ["Viber"]}"""))
        assertEquals(CallFault(CallRule.BAD_FORMAT, "day"), fault("find_media", """{"day": "last week"}"""))
        assertEquals(CallFault(CallRule.BAD_FORMAT, "number"), fault("add_contact", """{"name": "Ana", "number": "call me"}"""))
        assertEquals(CallFault(CallRule.BAD_FORMAT, "items.id"), checklistError("""{"items": [{"id": "x1", "text": "Open", "state": "todo"}]}""").fault)
        assertEquals(CallFault(CallRule.NOT_IN_LIST, "days"), fault("set_alarm", """{"hour": 7, "minute": 0, "days": ["someday"]}"""))
        assertEquals(CallFault(CallRule.NO_SUCH_TARGET, "target"), fault("tap", """{"target": 9, "reason": "r", "category": "reading"}"""))
        assertEquals(CallFault(CallRule.NO_SUCH_TARGET, "evidence.target"), fault("finish", """{"summary": "Done.", "evidence": [{"target": 9}]}"""))
        assertEquals(CallFault(CallRule.NOT_EDITABLE, "target"), fault("type_text", """{"target": 1, "text": "Hi", "reason": "r", "category": "typing_request"}"""))
        assertEquals(CallFault(CallRule.OCR_TARGET, "target"), fault("long_press", """{"target": 3, "reason": "r", "category": "reading"}"""))
        assertEquals(CallFault(CallRule.TARGET_OR_STEP, "evidence"), fault("finish", """{"summary": "Done.", "evidence": [{"checked": true}]}"""))
        assertEquals(CallFault(CallRule.DAY_ORDER, "to"), fault("search_conversations", """{"query": "dentist", "from": "2026-11-20", "to": "2026-11-19"}"""))
        val notes = (1..4).joinToString(", ") { """{"app": "Viber", "note": "Note $it"}""" }
        assertEquals(CallFault(CallRule.TOO_MANY_NOTES, "notes"), fault("finish", """{"summary": "Done.", "evidence": [{"target": 1}], "notes": [$notes]}"""))
        assertEquals(CallFault(CallRule.PLACEHOLDER_UNKNOWN, "text"), fault("type_text", """{"target": 2, "text": "[CARD_1]", "reason": "pay", "category": "typing_screen_text"}"""))
        Redactor(vault).redact("Your code is 483920")
        assertEquals(CallFault(CallRule.PLACEHOLDER_MISPLACED, "reason"), fault("tap", """{"target": 1, "reason": "copy [OTP_1]", "category": "reading"}"""))
    }

    // An argument that the tool's schema does not have is the model's own text, so a fault names it only as `other`.
    @Test
    fun aFaultNamesAnArgumentThatTheSchemaDoesNotHaveAsOther() {
        Redactor(vault).redact("Your code is 483920")
        val other = CallFault(CallRule.PLACEHOLDER_UNKNOWN, CallFault.OTHER_ARGUMENT)
        assertEquals(other, fault("tap", """{"target": 1, "reason": "r", "category": "reading", "Ana, call me at 5": "[CARD_7]"}"""))
        assertEquals(other.copy(rule = CallRule.PLACEHOLDER_MISPLACED), fault("tap", """{"target": 1, "reason": "r", "category": "reading", "x|y": "[OTP_1]"}"""))
        assertEquals("tap!placeholder-unknown/other", StepNote(Tools.TAP, fault = other).wire)
        assertEquals(CallFault(CallRule.PLACEHOLDER_MISPLACED, "evidence"), fault("finish", """{"summary": "Done.", "evidence": [{"target": 1, "note": "[OTP_1]"}]}"""))
    }

    // list_events names a calendar as its line showed it, an account that the redaction replaced by its placeholder too,
    // and a page from 1 (plan 9A).
    @Test
    fun listEventsReadsACalendarThatMayBeAPlaceholderAndAPageFromOne() {
        assertEquals(AgentCall.ListEvents("2026-11-20", "2026-11-21"), valid("list_events", """{"from": "2026-11-20", "to": "2026-11-21"}"""))
        assertEquals(AgentCall.ListEvents("2026-11-20", "2026-11-20", "Work", 3), valid("list_events", """{"from": "2026-11-20", "to": "2026-11-20", "calendar": "Work", "page": 3}"""))
        assertEquals("The argument page must be from 1 to 2147483647.", invalid("list_events", """{"from": "2026-11-20", "to": "2026-11-20", "page": 0}"""))
        assertEquals(CallFault(CallRule.OUT_OF_RANGE, "page"), fault("list_events", """{"from": "2026-11-20", "to": "2026-11-20", "page": 0}"""))

        Redactor(vault).redact("ghp_AbCdEfGhIjKlMnOpQrStUvWxYz0123456789")
        assertEquals(AgentCall.ListEvents("2026-11-20", "2026-11-20", "[TOKEN_1]"), valid("list_events", """{"from": "2026-11-20", "to": "2026-11-20", "calendar": "[TOKEN_1]"}"""))
        // Only in the calendar: a placeholder in a day is still misplaced, and one that the vault does not hold is unknown.
        assertEquals(CallFault(CallRule.PLACEHOLDER_MISPLACED, "from"), fault("list_events", """{"from": "[TOKEN_1]", "to": "2026-11-20"}"""))
        assertEquals(CallFault(CallRule.PLACEHOLDER_UNKNOWN, "calendar"), fault("list_events", """{"from": "2026-11-20", "to": "2026-11-20", "calendar": "[TOKEN_2]"}"""))
    }

    @Test
    fun aValidCallBecomesItsAgentCall() {
        assertEquals(AgentCall.Tap(1, "send it", Category.SENDING), valid("tap", """{"target": 1, "reason": "send it", "category": "sending"}"""))
        assertEquals(AgentCall.Tap(3, "pay", Category.PAYMENTS), valid("tap", """{"target": 3.0, "reason": "pay", "category": "payments", "extra": null}"""))
        // Recorded: a model copied the brackets in which the observation shows the number.
        assertEquals(AgentCall.Tap(3, "pay", Category.PAYMENTS), valid("tap", """{"target": "[3]", "reason": "pay", "category": "payments"}"""))
        assertEquals(
            AgentCall.TypeText(2, "", "clear it", Category.TYPING_REQUEST),
            valid("type_text", """{"target": 2, "text": "", "reason": "clear it", "category": "typing_request"}"""),
        )
        // Plan 9B, fix round 2: where the text goes is said explicitly; left out, it is the whole field.
        assertEquals(
            AgentCall.TypeText(2, "\nMilk", "add a line", Category.TYPING_REQUEST, TextPlace.END),
            valid("type_text", """{"target": 2, "text": "\nMilk", "at": "end", "reason": "add a line", "category": "typing_request"}"""),
        )
        assertEquals(
            AgentCall.TypeText(2, "Title\n\n", "add a header", Category.TYPING_REQUEST, TextPlace.START),
            valid("type_text", """{"target": 2, "text": "Title\n\n", "at": "start", "reason": "add a header", "category": "typing_request"}"""),
        )
        assertEquals(
            AgentCall.TypeText(2, "Hi", "type", Category.TYPING_REQUEST, TextPlace.WHOLE),
            valid("type_text", """{"target": 2, "text": "Hi", "at": "whole", "reason": "type", "category": "typing_request"}"""),
        )
        // Plan 9B, A76: an action on rows begins at the list's top unless from says here.
        assertEquals(LoopStart.HERE, (valid("repeat", """{"list": 1, "effect": "remove", "from": "here", "reason": "r", "category": "deleting"}""") as AgentCall.Repeat).from)
        assertEquals(LoopStart.TOP, (valid("repeat", """{"list": 1, "effect": "remove", "reason": "r", "category": "deleting"}""") as AgentCall.Repeat).from)
        assertEquals(CallFault(CallRule.NOT_IN_LIST, "from"), fault("repeat", """{"list": 1, "effect": "remove", "from": "bottom", "reason": "r", "category": "deleting"}"""))
        // Plan 9B, A77: a scroll flings many pages only when far says so.
        assertEquals(true, (valid("scroll", """{"direction": "up", "target": 1, "far": true, "reason": "r", "category": "reading"}""") as AgentCall.Scroll).far)
        assertEquals(false, (valid("scroll", """{"direction": "up", "target": 1, "reason": "r", "category": "reading"}""") as AgentCall.Scroll).far)
        assertEquals(AgentCall.OpenUrl("https://example.com", Browser.DEFAULT, "read"), valid("open_url", """{"url": "https://example.com", "reason": "read"}"""))
        assertEquals(
            AgentCall.OpenDeepLink("geo:0,0?q=Kalemegdan", "show it", "Google Maps"),
            valid("open_deep_link", """{"uri": "geo:0,0?q=Kalemegdan", "reason": "show it", "app": "Google Maps"}"""),
        )
        assertEquals(AgentCall.OpenDeepLink("geo:0,0?q=Kalemegdan", "show it"), valid("open_deep_link", """{"uri": "geo:0,0?q=Kalemegdan", "reason": "show it"}"""))
        assertEquals(AgentCall.ListSms(null, 20), valid("list_sms", "{}"))
        // A blank optional text counts as left out (review 3 M5).
        assertEquals(AgentCall.ListSms(null, 5), valid("list_sms", """{"from": "", "limit": 5}"""))
        assertEquals(AgentCall.CreateEvent("Dentist", "2026-11-21T10:00", null, null), valid("create_event", """{"title": "Dentist", "start": "2026-11-21T10:00", "end": "", "location": " "}"""))
        assertEquals(
            AgentCall.SetAlarm(7, 30, null, listOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY)),
            valid("set_alarm", """{"hour": 7, "minute": 30, "days": ["monday", "friday"]}"""),
        )
        assertEquals(
            AgentCall.Finish("Sent.", listOf(Evidence(1, null, null), Evidence(null, 4, true)), null, listOf(NoteDraft("Viber", "Send is at the bottom right.")), emptyList()),
            valid("finish", """{"summary": "Sent.", "evidence": [{"target": 1}, {"step": 4, "checked": true}], "notes": [{"app": "Viber", "note": "Send is at the bottom right."}]}"""),
        )
    }

    @Test
    fun anUnknownToolAndMissingOrMistypedArgumentsAreInvalid() {
        assertEquals("Kestrel has no such tool.", invalid("drag", "{}"))
        assertEquals("The argument reason is missing.", invalid("tap", """{"target": 1, "category": "reading"}"""))
        assertEquals("The argument target must be an integer.", invalid("tap", """{"target": "1", "reason": "r", "category": "reading"}"""))
        assertEquals("The argument target must be an integer.", invalid("tap", """{"target": 1.5, "reason": "r", "category": "reading"}"""))
        assertEquals(
            "The argument category must be one of: reading, typing_request, ordinary_settings, typing_screen_text, accepting_terms, sending, calls, deleting, payments, credentials, protected.",
            invalid("tap", """{"target": 1, "reason": "r", "category": "harmless"}"""),
        )
        assertEquals("The argument text must be a string.", invalid("type_text", """{"target": 2, "text": 5, "reason": "r", "category": "typing_request"}"""))
        assertEquals("The argument question is empty.", invalid("ask_user", """{"question": " "}"""))
    }

    @Test
    fun theLimitsOfTheDescriptionsHold() {
        assertEquals("The argument reason is longer than 120 characters.", invalid("back", """{"reason": "${"x".repeat(121)}"}"""))
        assertEquals("The argument seconds must be from 1 to 10.", invalid("wait", """{"seconds": 11, "reason": "r"}"""))
        assertEquals("The argument text is longer than 600 characters.", invalid("say", """{"text": "${"x".repeat(601)}"}"""))
        assertEquals("The argument hour must be from 0 to 23.", invalid("set_alarm", """{"hour": 24, "minute": 0}"""))
        assertEquals("The argument day must be today, yesterday or YYYY-MM-DD.", invalid("find_media", """{"day": "last week"}"""))
        assertEquals("The argument start must be YYYY-MM-DDTHH:MM.", invalid("create_event", """{"title": "Dentist", "start": "2026-11-20 10:00"}"""))
        assertEquals("The argument items must hold item numbers such as m1.", invalid("share_media", """{"app": "telegram", "items": ["photo.jpg"]}"""))
        val notes = (1..4).joinToString(", ") { """{"app": "Viber", "note": "Note $it"}""" }
        assertEquals("At most 3 notes per app.", invalid("finish", """{"summary": "Done.", "evidence": [{"target": 1}], "notes": [$notes]}"""))
    }

    // Spec 22.8.1 (plan 8H, Task 7): `finish` may propose at most 2 memory entries, each one line of at most 1,000 characters.
    @Test
    fun finishKeepsAtMostTwoMemoryEntriesOfAtMostAThousandCharacters() {
        val evidence = """"summary": "Done.", "evidence": [{"target": 1}]"""
        val two = valid("finish", """{$evidence, "memory": ["Ana → contact Ana Petrović", "gym = Tuesday"]}""") as AgentCall.Finish
        assertEquals(listOf("Ana → contact Ana Petrović", "gym = Tuesday"), two.memory)
        assertEquals(emptyList<String>(), (valid("finish", "{$evidence}") as AgentCall.Finish).memory)

        val three = """{$evidence, "memory": ["a = 1", "b = 2", "c = 3"]}"""
        assertEquals(ParsedCall.Invalid("At most 2 memory entries.", CallFault(CallRule.TOO_MANY_MEMORIES, "memory")), parse("finish", three))
        assertEquals("too-many-memories", CallRule.TOO_MANY_MEMORIES.wire)
        val long = """{$evidence, "memory": ["${"x".repeat(1_001)}"]}"""
        assertEquals(CallFault(CallRule.TOO_LONG, "memory"), fault("finish", long))
        assertEquals(1_000, (valid("finish", """{$evidence, "memory": ["${"x".repeat(1_000)}"]}""") as AgentCall.Finish).memory.single().length)
    }

    @Test
    fun aTargetMustBeInTheNewestObservationAndFitTheTool() {
        assertEquals("The newest observation has no [9].", invalid("tap", """{"target": 9, "reason": "r", "category": "reading"}"""))
        assertEquals("[1] is not an editable field.", invalid("type_text", """{"target": 1, "text": "Hi", "reason": "r", "category": "typing_request"}"""))
        assertEquals("[3] is an OCR line, which Kestrel can only tap.", invalid("type_text", """{"target": 3, "text": "Hi", "reason": "r", "category": "typing_request"}"""))
        assertEquals("[3] is an OCR line, which Kestrel can only tap.", invalid("long_press", """{"target": 3, "reason": "r", "category": "reading"}"""))
        assertEquals("The newest observation has no [9].", invalid("finish", """{"summary": "Done.", "evidence": [{"target": 9}]}"""))
        assertEquals("Each item of evidence needs a target or a step.", invalid("finish", """{"summary": "Done.", "evidence": [{"checked": true}]}"""))
    }

    @Test
    fun aPlaceholderOfTheVaultIsTypedOrSpokenAndRefusedEverywhereElse() {
        assertEquals("Your code is [OTP_1]", Redactor(vault).redact("Your code is 483920"))

        assertEquals(
            AgentCall.TypeText(2, "Code [OTP_1]", "type the code", Category.TYPING_SCREEN_TEXT),
            valid("type_text", """{"target": 2, "text": "Code [OTP_1]", "reason": "type the code", "category": "typing_screen_text"}"""),
        )
        assertEquals(AgentCall.Say("The code is [OTP_1]."), valid("say", """{"text": "The code is [OTP_1]."}"""))
        assertEquals(
            AgentCall.Finish("I read [OTP_1].", listOf(Evidence(1, null, null)), null, emptyList(), emptyList()),
            valid("finish", """{"summary": "I read [OTP_1].", "evidence": [{"target": 1}]}"""),
        )
        assertEquals("[OTP_1]", (valid("finish", """{"summary": "I read it.", "answer": "[OTP_1]", "evidence": [{"target": 1}]}""") as AgentCall.Finish).exact)
        assertEquals("Done.", (valid("finish", """{"summary": "Done.", "answer": " ", "evidence": [{"target": 1}]}""") as AgentCall.Finish).exact)
        assertEquals(AgentCall.Fail("[OTP_1] expired."), valid("fail", """{"reason": "[OTP_1] expired."}"""))
        assertEquals("Kestrel can't use [OTP_1] there.", invalid("finish", """{"summary": "Done.", "evidence": [{"target": 1}], "notes": [{"app": "Bank", "note": "[OTP_1]"}]}"""))
        assertEquals("Kestrel can't use [OTP_1] there.", invalid("open_url", """{"url": "https://example.com/?c=[OTP_1]", "reason": "r"}"""))
        assertEquals("Kestrel can't use [OTP_1] there.", invalid("tap", """{"target": 1, "reason": "copy [OTP_1]", "category": "reading"}"""))
    }

    @Test
    fun aPlaceholderThatTheVaultDoesNotHoldIsRefusedEverywhere() {
        assertEquals("Kestrel has no [OTP_7] in this task.", invalid("say", """{"text": "The code is [OTP_7]."}"""))
        assertEquals("Kestrel has no [CARD_1] in this task.", invalid("type_text", """{"target": 2, "text": "[CARD_1]", "reason": "pay", "category": "typing_screen_text"}"""))
        assertEquals(AgentCall.Say("The code is (OTP_7)."), valid("say", """{"text": "The code is (OTP_7)."}"""))
    }

    @Test
    fun aContactHasANameAndAPhoneNumberAndADeleteNamesAFoundContactsNumber() {
        assertEquals(AgentCall.AddContact("Maple Heron", "+1 (202) 555-0160"), valid("add_contact", """{"name": "Maple Heron", "number": "+1 (202) 555-0160"}"""))
        assertEquals("The argument name is longer than 80 characters.", invalid("add_contact", """{"name": "${"a".repeat(81)}", "number": "123"}"""))
        assertEquals("The argument number must be a phone number of 3 to 20 digits.", invalid("add_contact", """{"name": "Ana", "number": "call me"}"""))
        assertEquals("The argument number must be a phone number of 3 to 20 digits.", invalid("add_contact", """{"name": "Ana", "number": "12"}"""))
        assertEquals(AgentCall.DeleteContact(2), valid("delete_contact", """{"contact": 2}"""))
        assertEquals("The argument contact must be from 1 to 20.", invalid("delete_contact", """{"contact": 0}"""))
    }

    @Test
    fun aSlidersTargetMustBeASliderAndItsPercentFrom0To100() {
        fun parse(name: String, json: String) = ToolArguments.parse(name, Json.parseToJsonElement(json).jsonObject, sliders, vault, Capabilities.ALL)

        assertEquals(
            ParsedCall.Valid(AgentCall.SetSlider(2, 30, "dim it", Category.ORDINARY_SETTINGS)),
            parse("set_slider", """{"target": 2, "percent": 30, "reason": "dim it", "category": "ordinary_settings"}"""),
        )
        assertEquals(ParsedCall.Invalid("[1] is not a slider.", CallFault(CallRule.NOT_SLIDER, "target")), parse("set_slider", """{"target": 1, "percent": 30, "reason": "r", "category": "reading"}"""))
        assertEquals(
            ParsedCall.Invalid("The argument percent must be from 0 to 100.", CallFault(CallRule.OUT_OF_RANGE, "percent")),
            parse("set_slider", """{"target": 2, "percent": 101, "reason": "r", "category": "reading"}"""),
        )
        assertEquals(
            ParsedCall.Valid(AgentCall.Finish("Dim.", listOf(Evidence(2, null, null, 30)), null, emptyList(), emptyList())),
            parse("finish", """{"summary": "Dim.", "evidence": [{"target": 2, "percent": 30}]}"""),
        )
    }

    @Test
    fun datesReadTodayYesterdayAndTheIsoForms() {
        val today = LocalDate.of(2026, 11, 20)

        assertEquals(today, Dates.day("today", today))
        assertEquals(LocalDate.of(2026, 11, 19), Dates.day(" Yesterday ", today))
        assertEquals(LocalDate.of(2026, 2, 28), Dates.day("2026-02-28", today))
        assertNull(Dates.day("2026-02-30", today))
        assertNull(Dates.day("20.11.2026", today))
        assertEquals(LocalDateTime.of(2026, 11, 20, 10, 20), Dates.dateTime("2026-11-20T10:20"))
        assertNull(Dates.dateTime("2026-11-20T25:00"))
        assertNull(Dates.dateTime("2026-11-20T10:20:00"))
    }

    // Design 7.2 of sub-project 7: the items' fields and limits; ChecklistRules checks the list itself.
    @Test
    fun aChecklistsItemsAreReadAndTheirIdsChecked() {
        assertEquals(
            AgentCall.UpdateChecklist(listOf(ChecklistDraft("c1", "Open Viber", ItemState.DONE, 3, entry = 1), ChecklistDraft(null, "Reply", ItemState.SKIPPED, why = "No reply needed", entry = 2))),
            valid("update_checklist", """{"items": [{"id": "c1", "text": "Open Viber", "state": "done", "step": 3}, {"text": "Reply", "state": "skipped", "why": "No reply needed"}]}"""),
        )
        assertEquals("An item's id must be an id from the last checklist result, such as c3.", checklistError("""{"items": [{"id": "x1", "text": "A", "state": "todo"}]}""").reason)
        assertEquals("An item's id must be an id from the last checklist result, such as c3.", checklistError("""{"items": [{"id": "c07", "text": "A", "state": "todo"}]}""").reason)
        // A long goal's ids have no upper limit.
        assertEquals(
            AgentCall.UpdateChecklist(listOf(ChecklistDraft("c1234567", "Reply to Mila", ItemState.DOING, entry = 1))),
            valid("update_checklist", """{"items": [{"id": "c1234567", "text": "Reply to Mila", "state": "doing"}]}"""),
        )
        assertEquals("The argument state is missing; give one of: todo, done, skipped, failed.", checklistError("""{"items": [{"text": "A"}]}""").reason)
        assertEquals("The argument text is longer than 120 characters.", checklistError("""{"items": [{"text": "${"a".repeat(121)}", "state": "todo"}]}""").reason)
    }

    // Spec 11.4 (plan 9A, C4): an action on an element without its category stays an invalid call, which names the categories.
    @Test
    fun aTapWithoutItsCategoryIsRefusedWithTheListOfCategories() {
        assertEquals(
            ParsedCall.Invalid(
                "The argument category is missing; give one of: ${Category.DECLARED.joinToString(", ") { it.wire }}.",
                CallFault(CallRule.MISSING_ARGUMENT, "category"),
            ),
            parse("tap", """{"target": 1, "reason": "r"}"""),
        )
    }

    // Spec 11.4 (plan 9A, C4): every required argument whose schema has a fixed list is refused, when it is missing, with that list.
    @Test
    fun everyRequiredArgumentWithAFixedListIsRefusedWithItsListWhenItIsMissing() {
        val withoutIt = mapOf(
            "tap" to "category" to parse("tap", """{"target": 1, "reason": "r"}"""),
            "long_press" to "category" to parse("long_press", """{"target": 1, "reason": "r"}"""),
            "type_text" to "category" to parse("type_text", """{"target": 2, "text": "Hi", "reason": "r"}"""),
            "scroll" to "direction" to parse("scroll", """{"reason": "r", "category": "reading"}"""),
            "scroll" to "category" to parse("scroll", """{"direction": "down", "reason": "r"}"""),
            "swipe" to "direction" to parse("swipe", """{"reason": "r", "category": "reading"}"""),
            "swipe" to "category" to parse("swipe", """{"direction": "left", "reason": "r"}"""),
            "set_slider" to "category" to parse("set_slider", """{"target": 2, "percent": 30, "reason": "r"}""", sliders),
            "open_settings" to "page" to parse("open_settings", """{"reason": "r"}"""),
            "media_control" to "action" to parse("media_control", "{}"),
            "memory" to "action" to parse("memory", "{}"),
            "navigate" to "app" to parse("navigate", """{"to": "home"}"""),
            "update_checklist" to "items.state" to checklistError("""{"items": [{"text": "A"}]}"""),
            "repeat" to "effect" to parse("repeat", """{"list": 1, "reason": "r", "category": "deleting"}"""),
            "repeat" to "category" to parse("repeat", """{"list": 1, "effect": "remove", "reason": "r"}"""),
            "wait_for_screen" to "condition" to parse("wait_for_screen", """{"text":"Next"}"""),
        ) + RIDING.map { (tool, arguments) ->
            val parsed = parse(tool, """{$arguments, "checklist": [{"text": "A"}]}""", if (tool == "set_slider") sliders else table)
            tool to "checklist.state" to (parsed as ParsedCall.Valid).ride!!.errors.single()
        }
        val required = Tools.ALL.flatMap { tool -> requiredLists(tool.parameters).map { (path, values) -> (tool.name to path) to values } }.toMap()
        assertEquals(required.keys, withoutIt.keys)
        for ((case, parsed) in withoutIt) {
            val name = case.second.substringAfterLast('.')
            val list = required.getValue(case).joinToString(", ")
            assertEquals(case.toString(), ParsedCall.Invalid("The argument $name is missing; give one of: $list.", CallFault(CallRule.MISSING_ARGUMENT, case.second)), parsed)
        }
    }

    /** The required arguments of [schema] that have a fixed list, with the list: each property, and each of an array's items below the array's name. */
    private fun requiredLists(schema: JsonObject, path: String? = null): List<Pair<String, List<String>>> {
        val properties = schema["properties"] as? JsonObject ?: return emptyList()
        val required = (schema["required"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }.toSet()
        return properties.flatMap { (name, property) ->
            val named = path?.let { "$it.$name" } ?: name
            val values = (property.jsonObject["enum"] as? JsonArray)?.map { it.jsonPrimitive.content }
            val own = if (name in required && values != null) listOf(named to values) else emptyList()
            own + ((property.jsonObject["items"] as? JsonObject)?.let { requiredLists(it, named) } ?: emptyList())
        }
    }

    // Design 9.4 of sub-project 7: the words, and two days as YYYY-MM-DD in their order.
    @Test
    fun aSearchTakesItsWordsAndTwoDaysInOrder() {
        assertEquals(
            AgentCall.SearchConversations("Mila", LocalDate.of(2026, 11, 13), LocalDate.of(2026, 11, 20)),
            valid("search_conversations", """{"query": "Mila", "from": "2026-11-13", "to": "2026-11-20"}"""),
        )
        assertEquals(AgentCall.SearchConversations("Mila", null, null), valid("search_conversations", """{"query": "Mila", "from": ""}"""))
        assertEquals("The argument from must be YYYY-MM-DD.", invalid("search_conversations", """{"query": "Mila", "from": "yesterday"}"""))
        assertEquals("The argument to must not be before from.", invalid("search_conversations", """{"query": "Mila", "from": "2026-11-20", "to": "2026-11-13"}"""))
    }

    // Spec 22.6.2 (plan 8C): skill takes a query or a name, and a file only with a name.
    @Test
    fun skillTakesAQueryOrANameAndAFileOnlyWithAName() {
        assertEquals(AgentCall.Skill.Search("trips"), valid("skill", """{"query": "trips"}"""))
        assertEquals(AgentCall.Skill.Load("travel", "notes.md"), valid("skill", """{"name": "travel", "file": "notes.md"}"""))
        assertEquals(AgentCall.Skill.Load("travel", null), valid("skill", """{"name": "travel"}"""))
        assertEquals(CallFault(CallRule.QUERY_OR_NAME, "query"), fault("skill", """{"query": "trips", "name": "travel"}"""))
        assertEquals(CallFault(CallRule.QUERY_OR_NAME, "query"), fault("skill", """{}"""))
        assertEquals(CallFault(CallRule.QUERY_OR_NAME, "file"), fault("skill", """{"query": "trips", "file": "notes.md"}"""))
    }

    // Plan 9A: set_alarm's date is the day of an alarm that rings once, never with days.
    @Test
    fun anAlarmTakesADateOrDaysNotBoth() {
        assertEquals(AgentCall.SetAlarm(10, 45, null, emptyList(), "tomorrow"), valid("set_alarm", """{"hour": 10, "minute": 45, "date": "tomorrow"}"""))
        assertEquals(AgentCall.SetAlarm(10, 45, null, emptyList(), "2026-12-17"), valid("set_alarm", """{"hour": 10, "minute": 45, "date": "2026-12-17"}"""))
        assertEquals(CallFault(CallRule.DAYS_OR_DATE, "date"), fault("set_alarm", """{"hour": 10, "minute": 45, "date": "tomorrow", "days": ["thursday"]}"""))
        assertEquals(CallFault(CallRule.BAD_FORMAT, "date"), fault("set_alarm", """{"hour": 10, "minute": 45, "date": "next week"}"""))
    }

    // D55: a search takes words, and a fetch a web result's number or an https address, with a page from 1.
    @Test
    fun theWebToolsTakeWordsAndAResultsNumberOrAnHttpsAddress() {
        assertEquals(AgentCall.WebSearch("kestrel hovering"), valid("web_search", """{"query": "kestrel hovering"}"""))
        assertEquals(CallFault(CallRule.TOO_LONG, "query"), fault("web_search", """{"query": "${"x".repeat(201)}"}"""))
        val numbered = valid("web_fetch", """{"address": "w12", "page": 3}""") as AgentCall.WebFetch
        assertEquals(AgentCall.WebFetch("w12", 3) to "w12", numbered to numbered.number)
        val typed = valid("web_fetch", """{"address": " https://kestrel.example/a "}""") as AgentCall.WebFetch
        assertEquals(AgentCall.WebFetch("https://kestrel.example/a", 1) to null, typed to typed.number)
        val longest = "https://kestrel.example/".padEnd(2_048, 'a')
        assertEquals(AgentCall.WebFetch(longest), valid("web_fetch", """{"address": "$longest"}"""))
        assertEquals("The argument address is longer than 2048 characters.", invalid("web_fetch", """{"address": "${longest}a"}"""))
        assertEquals(CallFault(CallRule.TOO_LONG, "address"), fault("web_fetch", """{"address": "${longest}a"}"""))
        assertEquals(CallFault(CallRule.OUT_OF_RANGE, "page"), fault("web_fetch", """{"address": "w1", "page": 0}"""))
        for (address in listOf("http://kestrel.example/", "kestrel.example", "w", "w1 w2", "m1", "file:///sdcard/a.txt")) {
            assertEquals(address, CallFault(CallRule.BAD_FORMAT, "address"), fault("web_fetch", """{"address": "$address"}"""))
        }
    }

    // D55 and design D17: a placeholder has no place in what goes to the web, whether the vault holds it or not.
    @Test
    fun aPlaceholderInAWebToolFailsTheCall() {
        val code = Redactor(vault).redact("Your code is 482913")
        assertTrue(code, code.contains("[OTP_1]"))

        assertEquals(CallFault(CallRule.PLACEHOLDER_MISPLACED, "query"), fault("web_search", """{"query": "what is [OTP_1]"}"""))
        assertEquals(CallFault(CallRule.PLACEHOLDER_MISPLACED, "address"), fault("web_fetch", """{"address": "https://kestrel.example/[OTP_1]"}"""))
        assertEquals(CallFault(CallRule.PLACEHOLDER_UNKNOWN, "query"), fault("web_search", """{"query": "what is [CARD_7]"}"""))
    }

    // D55: with web access off, a call of its tools gets what the model can do instead, by a rule of its own; without data
    // tools, the round has no such tool.
    @Test
    fun aWebToolThatTheOwnerTurnedOffIsRefusedWithWhatToDoInstead() {
        fun refused(name: String, capabilities: Capabilities) =
            ToolArguments.parse(name, Json.parseToJsonElement("""{"query": "x", "address": "w1"}""").jsonObject, table, vault, capabilities)

        val off = ParsedCall.Invalid(
            "Web access is off; the owner can turn it on in Kestrel's settings under Network access. Use open_url to open the page on the screen.",
            CallFault(CallRule.TOOL_OFF),
        )
        for (tool in Tools.WEB) {
            assertEquals(off, refused(tool, Capabilities.of(dataTools = true, NetworkAccess.RESTRICTED)))
            assertEquals(CallFault(CallRule.UNKNOWN_TOOL), (refused(tool, Capabilities.of(dataTools = false, NetworkAccess.FULL)) as ParsedCall.Invalid).fault)
        }
        // Full access without a search service: the search goes to the screen, and web_fetch works.
        assertEquals(
            ParsedCall.Invalid("Kestrel has no web search. Open a search on the screen with open_url, or read a page whose address you know with web_fetch.", CallFault(CallRule.TOOL_OFF)),
            refused("web_search", Capabilities.of(dataTools = true, NetworkAccess.FULL)),
        )
        assertTrue(refused("web_fetch", Capabilities.of(dataTools = true, NetworkAccess.FULL)) is ParsedCall.Valid)
        assertEquals(CallFault(CallRule.UNKNOWN_TOOL), (refused("web_browse", Capabilities(dataTools = true)) as ParsedCall.Invalid).fault)
    }

    @Test
    fun aScreenWaitNeedsALiteralLabelAndOneCondition() {
        assertEquals(CallFault(CallRule.MISSING_ARGUMENT, "text"), fault("wait_for_screen", """{"condition":"enabled"}"""))
        assertEquals(CallFault(CallRule.NOT_IN_LIST, "condition"), fault("wait_for_screen", """{"condition":"tap","text":"Save"}"""))
        assertEquals(CallFault(CallRule.OUT_OF_RANGE, "minutes"), fault("wait_for_screen", """{"condition":"disabled","text":"Save","minutes":-1}"""))
    }

    @Test
    fun aWaitForANotificationSaysForWhichAndAtMostHowLong() {
        assertEquals(AgentCall.WaitForNotification("Ana", null, null, null), valid("wait_for_notification", """{"from": "Ana", "app": "", "minutes": 0}"""))
        assertEquals(AgentCall.WaitForNotification(null, "Chrome", "invoice", 10), valid("wait_for_notification", """{"app": "Chrome", "words": "invoice", "minutes": 10}"""))
        assertEquals(CallFault(CallRule.MISSING_ARGUMENT, "from"), fault("wait_for_notification", """{"minutes": 10}"""))
    }

    // D56: a file is named by its number, never by a path; only a folder may be a path.
    @Test
    fun theFileToolsTakeAListedFilesNumber() {
        assertEquals(AgentCall.ListFiles(null, null, null, FileSort.NEWEST), valid("list_files", "{}"))
        assertEquals(
            AgentCall.ListFiles("Download", "shopping", FileType.APKS, FileSort.LARGEST, 2),
            valid("list_files", """{"folder": "Download", "name": "shopping", "type": "apks", "sort": "largest", "page": 2}"""),
        )
        assertEquals(AgentCall.ReadFile("f12", 3), valid("read_file", """{"file": " f12 ", "page": 3}"""))
        assertEquals(AgentCall.OpenFile("f1", "Files"), valid("open_file", """{"file": "f1", "app": "Files"}"""))
        assertEquals(AgentCall.MoveFile("f1", "/", null), valid("move_file", """{"file": "f1", "folder": "/", "name": ""}"""))
        assertEquals(AgentCall.DeleteFile("f1"), valid("delete_file", """{"file": "f1"}"""))
        assertEquals(AgentCall.InstallApk("f1"), valid("install_apk", """{"file": "f1"}"""))
        for (tool in Tools.FILES - Tools.LIST_FILES) {
            for (file in listOf("Download/report.pdf", "1", "m1", "f1 f2")) {
                assertEquals("$tool $file", CallFault(CallRule.BAD_FORMAT, "file"), fault(tool, """{"file": "$file", "name": "a"}"""))
            }
        }
        assertEquals(CallFault(CallRule.MISSING_ARGUMENT, "folder"), fault("move_file", """{"file": "f1"}"""))
        assertEquals(CallFault(CallRule.NOT_IN_LIST, "type"), fault("list_files", """{"type": "secrets"}"""))
    }

    // D56: without the access, each file tool names the setting that turns it on; without data tools, the round has none.
    @Test
    fun aFileToolWithoutAllFilesAccessNamesTheSetting() {
        fun refused(name: String, capabilities: Capabilities) =
            ToolArguments.parse(name, Json.parseToJsonElement("""{"file": "f1", "name": "a"}""").jsonObject, table, vault, capabilities)

        val off = ParsedCall.Invalid("All-files access is off; the owner can turn it on in Kestrel's settings under All files access.", CallFault(CallRule.TOOL_OFF))
        for (tool in Tools.FILES) {
            assertEquals(off, refused(tool, Capabilities.of(dataTools = true, NetworkAccess.FULL)))
            assertEquals(CallFault(CallRule.UNKNOWN_TOOL), (refused(tool, Capabilities.of(dataTools = false, NetworkAccess.FULL, allFiles = true)) as ParsedCall.Invalid).fault)
            assertTrue(refused(tool, Capabilities.of(dataTools = true, NetworkAccess.RESTRICTED, allFiles = true)) is ParsedCall.Valid)
        }
    }

    // Plan 9A: finish cites an earlier command's data note by its command and step, and a command only with its step.
    @Test
    fun evidenceGivesACommandOnlyWithItsStep() {
        assertEquals(
            AgentCall.Finish("It is maple.", listOf(Evidence(null, 1, null, command = 1)), null, emptyList(), emptyList()),
            valid("finish", """{"summary": "It is maple.", "evidence": [{"command": 1, "step": 1}]}"""),
        )
        assertEquals(CallFault(CallRule.TARGET_OR_STEP, "evidence"), fault("finish", """{"summary": "Done.", "evidence": [{"command": 1, "target": 1}]}"""))
    }

    private companion object {
        // A valid call of each tool whose schema offers a checklist's update (plan 9B's fix round 1), without the update.
        val RIDING = mapOf(
            "tap" to """"target": 1, "reason": "r", "category": "reading"""",
            "long_press" to """"target": 1, "reason": "r", "category": "reading"""",
            "type_text" to """"target": 2, "text": "Hi", "reason": "r", "category": "typing_request"""",
            "scroll" to """"direction": "down", "reason": "r", "category": "reading"""",
            "swipe" to """"direction": "left", "reason": "r", "category": "reading"""",
            "back" to """"reason": "r"""",
            "home" to """"reason": "r"""",
            "open_app" to """"name": "Viber", "reason": "r"""",
            "open_url" to """"url": "https://example.com", "reason": "r"""",
            "open_deep_link" to """"uri": "geo:0,0?q=Belgrade", "reason": "r"""",
            "open_settings" to """"page": "wifi", "reason": "r"""",
            "set_slider" to """"target": 2, "percent": 30, "reason": "r", "category": "ordinary_settings"""",
            "finish" to """"summary": "Done.", "evidence": [{"target": 1}]""",
            "repeat" to """"list": 1, "effect": "remove", "reason": "r", "category": "deleting"""",
            "find_contact" to """"name": "Ana"""",
            "find_media" to """"day": "2026-12-22"""",
            "share_media" to """"items": ["m1"], "app": "Chat"""",
            "list_events" to """"from": "2026-12-22", "to": "2026-12-23"""",
            "create_event" to """"title": "Lunch", "start": "2026-12-22T13:00", "end": "2026-12-22T14:00"""",
            "set_alarm" to """"hour": 7, "minute": 10""",
            "set_timer" to """"seconds": 30""",
            "list_notifications" to """"limit": 1""",
            "list_sms" to """"limit": 1""",
            "compose_sms" to """"number": "1234", "text": "Hi"""",
            "navigate" to """"app": "waze", "to": "home"""",
            "add_contact" to """"name": "Ana", "number": "1234"""",
            "delete_contact" to """"contact": 1""",
            "search_conversations" to """"query": "Ana"""",
            "list_alarms" to """"unused": 1""",
            "web_search" to """"query": "kestrels"""",
            "web_fetch" to """"address": "w1"""",
        )
    }
}
