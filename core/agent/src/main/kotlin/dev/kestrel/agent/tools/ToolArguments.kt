package dev.kestrel.agent.tools

import dev.kestrel.agent.CallFault
import dev.kestrel.agent.CallRule
import dev.kestrel.agent.goal.ChecklistDraft
import dev.kestrel.agent.goal.ChecklistItem
import dev.kestrel.agent.goal.ChecklistRules
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.loop.LoopSpec
import dev.kestrel.agent.loop.LoopStart
import dev.kestrel.agent.loop.RowEffect
import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.port.FilePort
import dev.kestrel.agent.port.FileSort
import dev.kestrel.agent.port.FileType
import dev.kestrel.agent.port.MediaAction
import dev.kestrel.agent.port.MediaKinds
import dev.kestrel.agent.port.NavigationApp
import dev.kestrel.agent.port.TravelMode
import dev.kestrel.safety.Category
import dev.kestrel.safety.TextPlace
import dev.kestrel.safety.Vault
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeParseException

/**
 * Checks a tool call's arguments against its schema and the limits of its description (design D4 and D10 of
 * sub-project 5): an unknown tool, a missing or mistyped argument, a value outside its list, a broken limit, a target that
 * the newest observation does not have, a placeholder that the task's vault does not hold, and a placeholder of the vault
 * anywhere but the arguments of each tool where it may stand ([RuleStatements.PLACEHOLDER_ARGUMENTS]; design D17)
 * give [ParsedCall.Invalid] with one of Kestrel's fixed
 * sentences, which names the argument but never repeats the model's text, and with the rule that the call broke and the
 * argument that it names ([CallFault]; a nested argument as `evidence.target`, and an argument that the schema does not
 * have as `other`), which the evaluation's record keeps. A null
 * argument and a blank optional text count as left out, and an unknown argument is ignored.
 */
object ToolArguments {
    private class Bad(val reason: String, val fault: CallFault) : Exception(null, null, false, false) {
        constructor(reason: String, rule: CallRule, argument: String? = null) : this(reason, CallFault(rule, argument))
    }

    /** The arguments of a call, or of one item of its array [path] (such as `evidence`), whose names a fault names below it. */
    private class Reader(val arguments: JsonObject, val table: ObservationTable, private val path: String? = null) {
        private fun value(name: String): JsonElement? = arguments[name]?.takeUnless { it is JsonNull }

        /** [name] as a fault names it: below the item's array when it is one. */
        fun named(name: String): String = path?.let { "$it.$name" } ?: name

        fun bad(reason: String, rule: CallRule, name: String): Nothing = throw Bad(reason, rule, named(name))

        /** A missing argument; one with a fixed list of [values] is refused with that list (spec 11.4, plan 9A). */
        fun missing(name: String, values: Collection<String> = emptyList()): Nothing {
            val list = if (values.isEmpty()) "" else "; give one of: ${values.joinToString(", ")}"
            bad("The argument $name is missing$list.", CallRule.MISSING_ARGUMENT, name)
        }

        fun string(name: String, limit: Int? = null): String = optionalString(name, limit, blank = false) ?: missing(name)

        /** A blank optional text counts as left out, because models often send `""` for an optional field (review 3 M5). */
        fun optionalString(name: String, limit: Int? = null, blank: Boolean = true): String? {
            val element = value(name) ?: return null
            if (element !is JsonPrimitive || !element.isString) bad("The argument $name must be a string.", CallRule.NOT_STRING, name)
            val text = element.content
            if (text.isBlank()) {
                if (blank) return null
                bad("The argument $name is empty.", CallRule.EMPTY, name)
            }
            if (limit != null && text.length > limit) bad("The argument $name is longer than $limit characters.", CallRule.TOO_LONG, name)
            return text
        }

        fun int(name: String, range: IntRange? = null): Int = optionalInt(name, range) ?: missing(name)

        fun optionalInt(name: String, range: IntRange? = null): Int? {
            val element = value(name) ?: return null
            val number = (element as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
            if (number == null || number % 1.0 != 0.0 || number !in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) {
                bad("The argument $name must be an integer.", CallRule.NOT_INTEGER, name)
            }
            val value = number.toInt()
            if (range != null && value !in range) bad("The argument $name must be from ${range.first} to ${range.last}.", CallRule.OUT_OF_RANGE, name)
            return value
        }

        fun optionalBoolean(name: String): Boolean? {
            val element = value(name) ?: return null
            return (element as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: bad("The argument $name must be true or false.", CallRule.NOT_BOOLEAN, name)
        }

        fun <T> choice(name: String, values: Map<String, T>): T = optionalChoice(name, values) ?: missing(name, values.keys)

        fun <T> optionalChoice(name: String, values: Map<String, T>): T? {
            val text = optionalString(name) ?: return null
            return values[text] ?: bad("The argument $name must be one of: ${values.keys.joinToString(", ")}.", CallRule.NOT_IN_LIST, name)
        }

        fun array(name: String): List<JsonElement>? {
            val element = value(name) ?: return null
            return element as? JsonArray ?: bad("The argument $name must be an array.", CallRule.NOT_ARRAY, name)
        }

        fun target(name: String = "target", typed: Boolean = false, pressed: Boolean = false, slider: Boolean = false): Int =
            optionalTarget(name, typed, pressed, slider) ?: missing(name)

        // An element's number as the observation shows it, in brackets, which names that element alone (spec 11.4).
        private fun shownNumber(name: String): Int? =
            (value(name) as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(SHOWN_NUMBER::matchEntire)?.groupValues?.get(1)?.toIntOrNull()

        /**
         * A number of the newest observation; [typed] and [pressed] need an element (an OCR line can only be tapped), and
         * [slider] a slider (design D19 of sub-project 6).
         */
        fun optionalTarget(name: String = "target", typed: Boolean = false, pressed: Boolean = false, slider: Boolean = false): Int? {
            val number = shownNumber(name) ?: optionalInt(name) ?: return null
            val entry = table.entry(number) ?: bad("The newest observation has no [$number].", CallRule.NO_SUCH_TARGET, name)
            if (entry.ocr && (typed || pressed)) bad("[$number] is an OCR line, which Kestrel can only tap.", CallRule.OCR_TARGET, name)
            if (typed && !entry.editable) bad("[$number] is not an editable field.", CallRule.NOT_EDITABLE, name)
            if (slider && !entry.slider) bad("[$number] is not a slider.", CallRule.NOT_SLIDER, name)
            return number
        }
    }

    private val CATEGORIES = Category.DECLARED.associateBy { it.wire }
    private val DIRECTIONS = mapOf("up" to Direction.UP, "down" to Direction.DOWN, "left" to Direction.LEFT, "right" to Direction.RIGHT)
    private val BROWSERS = Browser.entries.associateBy { it.wire }
    private val PLACES = TextPlace.entries.associateBy { it.wire }
    private val EFFECTS = RowEffect.entries.associateBy { it.wire }
    private val STARTS = LoopStart.entries.associateBy { it.wire }
    private val PAGES = SettingsPage.entries.associateBy { it.wire }
    private val KINDS = mapOf("photos" to MediaKinds.PHOTOS, "videos" to MediaKinds.VIDEOS, "both" to MediaKinds.BOTH)
    private val MEDIA = mapOf("play" to MediaAction.PLAY, "pause" to MediaAction.PAUSE, "next" to MediaAction.NEXT, "previous" to MediaAction.PREVIOUS)
    private val NAVIGATION = mapOf("waze" to NavigationApp.WAZE, "google_maps" to NavigationApp.GOOGLE_MAPS)
    private val MODES = mapOf("drive" to TravelMode.DRIVE, "bicycle" to TravelMode.BICYCLE, "walk" to TravelMode.WALK, "two_wheeler" to TravelMode.TWO_WHEELER)
    private val DAYS = Tools.DAYS.zip(DayOfWeek.values()).toMap()
    private val FILE_TYPES = FileType.entries.associateBy { it.wire }
    private val FILE_SORTS = FileSort.entries.associateBy { it.wire }
    private val ITEM = Regex("m[0-9]+")
    private val FILE = Regex("f[0-9]+")
    private val SHOWN_NUMBER = Regex("\\s*\\[(\\d+)]\\s*")
    private val ANY_DAY = LocalDate.of(2000, 1, 1)

    fun parse(name: String, arguments: JsonObject, table: ObservationTable, vault: Vault, capabilities: Capabilities): ParsedCall {
        // A tool that the round does not offer is no tool of the round (plan 9B, decision 20).
        if (Tools.offered(capabilities).none { it.name == name }) return turnedOff(name, capabilities) ?: ParsedCall.Invalid(NO_SUCH_TOOL, CallFault(CallRule.UNKNOWN_TOOL))
        return try {
            if (name == Tools.UPDATE_CHECKLIST) return ParsedCall.Valid(checklist(Reader(arguments, table), vault, "items"))
            val metadata = if (name in Tools.RIDES) arguments.filterKeys { it in Tools.CHECKLIST_FIELDS } else emptyMap()
            val own = if (metadata.isEmpty()) arguments else JsonObject(arguments - metadata.keys)
            placeholder(name, own, vault)
            val reader = Reader(own, table)
            val call = read(name, reader)
            val ride = if (metadata.isEmpty()) null else checklist(Reader(JsonObject(metadata), table), vault, Tools.RIDE)
            ParsedCall.Valid(call, ride)
        } catch (bad: Bad) {
            // A key that the schema does not have is the model's own text, which no fault names (spec 16.5).
            ParsedCall.Invalid(bad.reason, bad.fault.within(Tools.argumentNames(name)))
        }
    }

    /**
     * The refusal of a call of the web tool or the file tool [name] that the owner's setting turned off, or that has no search
     * service, with what the model can do instead; null for any other tool. A round without data tools has none of them and no
     * open_url either, so there the call is one of a tool that the round does not have, as its prompt says nothing of them (D55, D56).
     */
    fun turnedOff(name: String, capabilities: Capabilities): ParsedCall.Invalid? {
        if (!capabilities.dataTools) return null
        val reason = when {
            name in Tools.FILES && !capabilities.files -> FilePort.OFF
            name in Tools.WEB && !capabilities.web -> WEB_OFF
            name == Tools.WEB_SEARCH && !capabilities.webSearch -> NO_SEARCH
            else -> return null
        }
        return ParsedCall.Invalid(reason, CallFault(CallRule.TOOL_OFF))
    }

    private const val NO_SUCH_TOOL = "Kestrel has no such tool."
    private const val WEB_OFF = "Web access is off; the owner can turn it on in Kestrel's settings under Network access. Use open_url to open the page on the screen."
    private const val NO_SEARCH = "Kestrel has no web search. Open a search on the screen with open_url, or read a page whose address you know with web_fetch."

    /**
     * Refuses a placeholder in [arguments] that cannot stand there: one that [vault] does not hold, which the model made up,
     * or one that it holds outside the argument of [RuleStatements.PLACEHOLDER_ARGUMENTS] where Kestrel can use it.
     */
    private fun placeholder(name: String, arguments: JsonObject, vault: Vault) {
        fun strings(element: JsonElement): List<String> = when (element) {
            is JsonPrimitive -> if (element.isString) listOf(element.content) else emptyList()
            is JsonArray -> element.flatMap(::strings)
            is JsonObject -> element.values.flatMap(::strings)
        }
        for ((key, value) in arguments) {
            for (text in strings(value)) {
                Vault.PLACEHOLDER.findAll(text).map { it.value }.firstOrNull { vault.valueOf(it) == null }?.let {
                    throw Bad("Kestrel has no $it in this task.", CallRule.PLACEHOLDER_UNKNOWN, key)
                }
                if (key !in RuleStatements.PLACEHOLDER_ARGUMENTS[name].orEmpty()) vault.placeholdersIn(text).firstOrNull()?.let { throw Bad("Kestrel can't use $it there.", CallRule.PLACEHOLDER_MISPLACED, key) }
            }
        }
    }

    private fun read(name: String, r: Reader): AgentCall = when (name) {
        Tools.TAP -> AgentCall.Tap(r.target(), reason(r), category(r))
        Tools.LONG_PRESS -> AgentCall.LongPress(r.target(pressed = true), reason(r), category(r))
        Tools.TYPE_TEXT -> AgentCall.TypeText(r.target(typed = true), textOf(r), reason(r), category(r), r.optionalChoice("at", PLACES) ?: TextPlace.WHOLE)
        Tools.SCROLL -> AgentCall.Scroll(r.choice("direction", DIRECTIONS), r.optionalTarget(pressed = true), reason(r), category(r), r.optionalBoolean("far") == true)
        Tools.SWIPE -> AgentCall.Swipe(r.choice("direction", DIRECTIONS), r.optionalTarget(pressed = true), reason(r), category(r))
        Tools.BACK -> AgentCall.Back(reason(r))
        Tools.HOME -> AgentCall.Home(reason(r))
        Tools.OPEN_APP -> AgentCall.OpenApp(r.string("name"), reason(r))
        Tools.OPEN_URL -> AgentCall.OpenUrl(r.string("url"), r.optionalChoice("browser", BROWSERS) ?: Browser.DEFAULT, reason(r))
        Tools.OPEN_DEEP_LINK -> AgentCall.OpenDeepLink(r.string("uri"), reason(r), r.optionalString("app"))
        Tools.OPEN_SETTINGS -> AgentCall.OpenSettings(r.choice("page", PAGES), reason(r))
        Tools.WAIT -> AgentCall.Wait(r.int("seconds", 1..Tools.WAIT_MAX), reason(r))
        Tools.WAIT_FOR_TIME -> waitForTime(r)
        Tools.WAIT_FOR_NOTIFICATION -> waitForNotification(r)
        Tools.WAIT_FOR_SCREEN -> AgentCall.WaitForScreen(
            r.choice("condition", ScreenCondition.byName),
            r.string("text", Tools.NAME_LIMIT),
            r.optionalInt("minutes", 1..Int.MAX_VALUE) ?: Tools.SCREEN_MINUTES,
        )
        Tools.LOOK_CLOSER -> AgentCall.LookCloser(r.optionalTarget(), reason(r))
        Tools.FIND_CONTACT -> AgentCall.FindContact(r.string("name"))
        Tools.FIND_MEDIA -> AgentCall.FindMedia(day(r, "day")!!, day(r, "until"), r.optionalChoice("kinds", KINDS) ?: MediaKinds.BOTH)
        Tools.SHARE_MEDIA -> AgentCall.ShareMedia(r.string("app"), items(r))
        Tools.LIST_EVENTS -> AgentCall.ListEvents(day(r, "from")!!, day(r, "to")!!, r.optionalString("calendar", ScreenText.VALUE_LIMIT), page(r))
        Tools.CREATE_EVENT -> AgentCall.CreateEvent(r.string("title"), dateTime(r, "start")!!, dateTime(r, "end"), r.optionalString("location"))
        Tools.SET_ALARM -> alarm(r)
        Tools.SET_TIMER -> AgentCall.SetTimer(r.int("seconds", 1..Tools.TIMER_MAX), r.optionalString("label"))
        Tools.LIST_NOTIFICATIONS -> AgentCall.ListNotifications
        Tools.LIST_SMS -> AgentCall.ListSms(r.optionalString("from"), r.optionalInt("limit", 1..Tools.LIST_MAX) ?: Tools.LIST_MAX)
        Tools.COMPOSE_SMS -> AgentCall.ComposeSms(r.string("number"), r.string("text"))
        Tools.LIST_CALLS -> AgentCall.ListCalls(r.optionalInt("limit", 1..Tools.LIST_MAX) ?: Tools.LIST_MAX)
        Tools.GET_LOCATION -> AgentCall.GetLocation
        Tools.LIST_ALARMS -> AgentCall.ListAlarms
        Tools.WEB_SEARCH -> AgentCall.WebSearch(r.string("query", Tools.QUERY_LIMIT))
        Tools.WEB_FETCH -> webFetch(r)
        Tools.LIST_FILES -> AgentCall.ListFiles(
            r.optionalString("folder"), r.optionalString("name", Tools.QUERY_LIMIT), r.optionalChoice("type", FILE_TYPES),
            r.optionalChoice("sort", FILE_SORTS) ?: FileSort.NEWEST, page(r),
        )
        Tools.READ_FILE -> AgentCall.ReadFile(file(r), page(r))
        Tools.OPEN_FILE -> AgentCall.OpenFile(file(r), r.optionalString("app"))
        Tools.MOVE_FILE -> moveFile(r)
        Tools.DELETE_FILE -> AgentCall.DeleteFile(file(r))
        Tools.INSTALL_APK -> AgentCall.InstallApk(file(r))
        Tools.REPEAT -> AgentCall.Repeat(
            r.target("list"), r.choice("effect", EFFECTS), r.optionalString("control"), r.optionalString("match"),
            r.optionalInt("count", 1..LoopSpec.MAX_ACTIONS), r.optionalString("stop_text"), reason(r), category(r),
            r.optionalChoice("from", STARTS) ?: LoopStart.TOP, r.optionalBoolean("formatting") == true,
        )
        Tools.MEDIA_CONTROL -> AgentCall.MediaControl(r.choice("action", MEDIA))
        Tools.NAVIGATE -> AgentCall.Navigate(r.choice("app", NAVIGATION), r.string("to"), r.optionalChoice("mode", MODES))
        Tools.ASK_USER -> AgentCall.AskUser(r.string("question", Tools.QUESTION_LIMIT))
        Tools.SAY -> AgentCall.Say(r.string("text", Tools.SAY_LIMIT))
        Tools.FINISH -> AgentCall.Finish(
            r.string("summary", Tools.SUMMARY_LIMIT), evidence(r), r.optionalString("signature"), notes(r), memories(r),
            answer = r.optionalString("answer", Tools.ANSWER_LIMIT),
        )
        Tools.FAIL -> AgentCall.Fail(r.string("reason", Tools.FAIL_LIMIT))
        Tools.MEMORY -> memory(r)
        Tools.SET_SLIDER -> AgentCall.SetSlider(r.target(slider = true), r.int("percent", 0..100), reason(r), category(r))
        Tools.ADD_CONTACT -> AgentCall.AddContact(r.string("name", Tools.NAME_LIMIT), number(r))
        Tools.DELETE_CONTACT -> AgentCall.DeleteContact(r.int("contact", 1..Tools.LIST_MAX))
        Tools.SEARCH_CONVERSATIONS -> search(r)
        Tools.SKILL -> skill(r)
        else -> throw Bad(NO_SUCH_TOOL, CallRule.UNKNOWN_TOOL)
    }

    /** web_fetch's address (D55): a web result's number or an https address; the safety check judges what it holds. */
    private fun webFetch(r: Reader): AgentCall.WebFetch {
        val call = AgentCall.WebFetch(r.string("address", Tools.ADDRESS_LIMIT).trim(), page(r))
        if (call.number == null && !call.address.startsWith("https://", ignoreCase = true)) {
            r.bad("The argument address must be a result's number, such as w1, or an https address.", CallRule.BAD_FORMAT, "address")
        }
        return call
    }

    private fun page(r: Reader): Int = r.optionalInt("page", 1..Int.MAX_VALUE) ?: 1

    private fun file(r: Reader): String {
        val number = r.string("file").trim()
        if (!FILE.matches(number)) r.bad("The argument file must be a number that list_files gave, such as f1.", CallRule.BAD_FORMAT, "file")
        return number
    }

    private fun moveFile(r: Reader): AgentCall.MoveFile {
        val call = AgentCall.MoveFile(file(r), r.optionalString("folder"), r.optionalString("name"))
        if (call.folder == null && call.name == null) r.bad("Give move_file a folder, a name or both.", CallRule.MISSING_ARGUMENT, "folder")
        return call
    }

    private fun reason(r: Reader): String = r.string("reason", Tools.REASON_LIMIT)

    // Spec 22.5.5: each action with its own arguments, within their limits; an unknown action is an invalid choice.
    private fun memory(r: Reader): AgentCall.Memory = when (r.choice("action", MEMORY_ACTIONS)) {
        MemoryAction.RECALL -> AgentCall.Memory.Recall(r.string("query", Tools.QUERY_LIMIT))
        MemoryAction.ADD -> AgentCall.Memory.Add(r.string("entry", Tools.ENTRY_LIMIT), r.optionalString("file", blank = false) ?: MemoryChange.OWNER_FILE)
        MemoryAction.CHANGE -> AgentCall.Memory.Change(r.string("entry", Tools.ENTRY_LIMIT), r.string("replacement", Tools.ENTRY_LIMIT))
        MemoryAction.REMOVE -> AgentCall.Memory.Remove(r.string("entry", Tools.ENTRY_LIMIT))
    }

    private val MEMORY_ACTIONS = MemoryAction.entries.associateBy { it.wire }

    /** add_contact's number: digits with a leading `+`, spaces, dashes and brackets, 3 to 20 digits (design D19 of sub-project 6). */
    private fun number(r: Reader): String {
        val text = r.string("number", Tools.NUMBER_LIMIT).trim()
        if (!PHONE.matches(text) || text.count { it in '0'..'9' } !in 3..20) r.bad("The argument number must be a phone number of 3 to 20 digits.", CallRule.BAD_FORMAT, "number")
        return text
    }

    private val PHONE = Regex("\\+?[0-9 ()\\-]+")

    private fun category(r: Reader): Category = r.choice("category", CATEGORIES)

    /** `type_text`'s text may be empty, which clears the field. */
    private fun textOf(r: Reader): String {
        val element = r.arguments["text"]?.takeUnless { it is JsonNull } ?: r.missing("text")
        if (element !is JsonPrimitive || !element.isString) r.bad("The argument text must be a string.", CallRule.NOT_STRING, "text")
        return element.content
    }

    private fun day(r: Reader, name: String): String? {
        val text = r.optionalString(name) ?: return if (name == "until") null else r.missing(name)
        if (Dates.day(text, ANY_DAY) == null) r.bad("The argument $name must be today, yesterday or YYYY-MM-DD.", CallRule.BAD_FORMAT, name)
        return text
    }

    private fun dateTime(r: Reader, name: String): String? {
        val text = r.optionalString(name) ?: return if (name == "end") null else r.missing(name)
        if (Dates.dateTime(text) == null) r.bad("The argument $name must be YYYY-MM-DDTHH:MM.", CallRule.BAD_FORMAT, name)
        return text
    }

    private fun items(r: Reader): List<String> {
        val items = r.array("items") ?: r.missing("items")
        if (items.isEmpty()) r.bad("The argument items is empty.", CallRule.EMPTY, "items")
        return items.map { item ->
            val text = (item as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (text == null || !ITEM.matches(text)) r.bad("The argument items must hold item numbers such as m1.", CallRule.BAD_FORMAT, "items")
            text
        }
    }

    private fun days(r: Reader): List<DayOfWeek> = r.array("days").orEmpty().map { day ->
        val text = (day as? JsonPrimitive)?.takeIf { it.isString }?.content
        DAYS[text] ?: r.bad("The argument days must hold: ${Tools.DAYS.joinToString(", ")}.", CallRule.NOT_IN_LIST, "days")
    }

    // A length of 0 beside a clock time is how some models leave an optional number out. How long is too long is the wait's own
    // answer, which says what to do instead.
    private fun waitForTime(r: Reader): AgentCall.WaitForTime {
        val seconds = r.optionalInt("seconds", 0..Int.MAX_VALUE)?.takeIf { it > 0 }
        val clock = r.optionalString("clock")?.trim()
        if (seconds != null && clock != null) r.bad("Give wait_for_time seconds or clock, not both.", CallRule.BAD_FORMAT, "clock")
        if (seconds == null && clock == null) r.missing("seconds")
        val time = clock?.let { text ->
            val (hour, minute) = CLOCK.matchEntire(text)?.destructured ?: r.bad("The argument clock must be HH:MM in the 24-hour form.", CallRule.BAD_FORMAT, "clock")
            LocalTime.of(hour.toInt(), minute.toInt())
        }
        return AgentCall.WaitForTime(seconds, time)
    }

    // Without a name, an app or words, the next notification of any app would end the wait. 0 minutes are left out, as above.
    private fun waitForNotification(r: Reader): AgentCall.WaitForNotification {
        val from = r.optionalString("from", Tools.NAME_LIMIT)
        val app = r.optionalString("app")
        val words = r.optionalString("words", Tools.NAME_LIMIT)
        if (from == null && app == null && words == null) r.bad("Say which notification: give from, app or words.", CallRule.MISSING_ARGUMENT, "from")
        return AgentCall.WaitForNotification(from, app, words, r.optionalInt("minutes", 0..Int.MAX_VALUE)?.takeIf { it > 0 })
    }

    private val CLOCK = Regex("([01]?[0-9]|2[0-3]):([0-5][0-9])")

    // set_alarm (plan 9A, the alarm's date): an alarm repeats on its days or rings once on its date, never both.
    private fun alarm(r: Reader): AgentCall.SetAlarm {
        val hour = r.int("hour", 0..23)
        val minute = r.int("minute", 0..59)
        val label = r.optionalString("label")
        val days = days(r)
        val date = r.optionalString("date")
        if (date != null && Dates.alarmDay(date, ANY_DAY) == null) r.bad("The argument date must be today, tomorrow or YYYY-MM-DD.", CallRule.BAD_FORMAT, "date")
        if (date != null && days.isNotEmpty()) r.bad(RuleStatements.DAYS_OR_DATE, CallRule.DAYS_OR_DATE, "date")
        return AgentCall.SetAlarm(hour, minute, label, days, date)
    }

    private fun evidence(r: Reader): List<Evidence> {
        val items = r.array("evidence") ?: r.missing("evidence")
        return items.map { item ->
            val fields = Reader(item as? JsonObject ?: r.bad("Each item of evidence must be an object.", CallRule.NOT_OBJECT, "evidence"), r.table, "evidence")
            val target = fields.optionalTarget()
            val step = fields.optionalInt("step", 1..Int.MAX_VALUE)
            val command = fields.optionalInt("command", 1..Int.MAX_VALUE)
            if ((target == null) == (step == null)) r.bad("Each item of evidence needs a target or a step.", CallRule.TARGET_OR_STEP, "evidence")
            if (command != null && step == null) r.bad("An item of evidence gives a command only with its step.", CallRule.TARGET_OR_STEP, "evidence")
            Evidence(target, step, fields.optionalBoolean("checked"), fields.optionalInt("percent", 0..100), command)
        }
    }

    /**
     * update_checklist's items (design 7.2 of sub-project 7), in its argument [name] or in another call's [Tools.RIDE]:
     * each with a text, a state and the limits of its description, and an id only in the form that Kestrel gives;
     * `ChecklistRules` checks the list itself.
     */
    private fun checklist(r: Reader, vault: Vault, name: String): AgentCall.UpdateChecklist {
        val errors = mutableListOf<ParsedCall.Invalid>()
        fun <T> readField(block: () -> T): T? = try {
            block()
        } catch (bad: Bad) {
            errors += ParsedCall.Invalid(bad.reason, bad.fault)
            null
        }
        fun id(value: String, field: String): String {
            if (!ChecklistItem.isId(value)) r.bad("An item's id must be an id from the last checklist result, such as c3.", CallRule.BAD_FORMAT, field)
            return value
        }
        val focus = readField {
            r.optionalString(Tools.FOCUS)?.also {
                if (!ChecklistItem.isId(it)) r.bad("${Tools.FOCUS} needs an open id such as c2; omit it until ids are assigned.", CallRule.BAD_FORMAT, Tools.FOCUS)
            }
        }
        val items = readField { r.array(name) }.orEmpty()
        val completes = if (name == Tools.RIDE) readField { r.array("completes") }.orEmpty() else emptyList()
        if (items.size + completes.size > ChecklistRules.MAX_ITEMS) {
            return AgentCall.UpdateChecklist(emptyList(), errors = listOf(ParsedCall.Invalid("Too many checklist edits.", CallFault(CallRule.CHECKLIST_SIZE))))
        }
        val rejected = mutableSetOf<String>()
        val drafts = items.mapIndexedNotNull { index, item ->
            val draft = readField {
                val fields = Reader(item as? JsonObject ?: r.bad("Each item of $name must be an object.", CallRule.NOT_OBJECT, name), r.table, name)
                placeholder(Tools.UPDATE_CHECKLIST, JsonObject(mapOf("items" to item)), vault)
                val key = fields.optionalString("id")?.let { id(it, "$name.id") }
                ChecklistDraft(
                    id = key,
                    text = if (key == null) fields.string("text", ChecklistRules.TEXT_LIMIT) else fields.optionalString("text", ChecklistRules.TEXT_LIMIT),
                    state = if (fields.optionalString("state") == ItemState.DOING.wire) ItemState.DOING else fields.choice("state", Tools.itemStates),
                    step = fields.optionalInt("step", 1..Int.MAX_VALUE),
                    why = fields.optionalString("why", ChecklistRules.TEXT_LIMIT),
                    answer = fields.optionalBoolean("answer"),
                    entry = index + 1,
                )
            }
            // A refused entry's id still names the item that it edits, so that its other edits in this call are left out.
            if (draft == null) ((item as? JsonObject)?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(ChecklistItem::isId)?.let(rejected::add)
            draft
        }
        val results = completes.mapNotNull { value ->
            readField {
                val key = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: r.bad("Each completion needs an id.", CallRule.BAD_FORMAT, "completes")
                ChecklistDraft(id(key, "completes"), null, ItemState.DONE, onSuccess = true)
            }
        }
        return AgentCall.UpdateChecklist(drafts + results, focus, errors, rejected)
    }

    /** search_conversations' words and days (design 9.4 of sub-project 7): the last day is never before the first. */
    private fun search(r: Reader): AgentCall.SearchConversations {
        val from = isoDay(r, "from")
        val to = isoDay(r, "to")
        if (from != null && to != null && to < from) r.bad("The argument to must not be before from.", CallRule.DAY_ORDER, "to")
        return AgentCall.SearchConversations(r.string("query", Tools.QUERY_LIMIT), from, to)
    }

    /** skill's form (spec 22.6.2): a query, or a name with an optional file. */
    private fun skill(r: Reader): AgentCall.Skill {
        val query = r.optionalString("query", Tools.QUERY_LIMIT)
        val name = r.optionalString("name", Tools.NAME_LIMIT)
        val file = r.optionalString("file", Tools.NAME_LIMIT)
        return when {
            name != null && query == null -> AgentCall.Skill.Load(name, file)
            query != null && name == null -> {
                if (file != null) r.bad("Give skill a file only with a name.", CallRule.QUERY_OR_NAME, "file")
                AgentCall.Skill.Search(query)
            }
            else -> r.bad("Give skill a query or a name, not both.", CallRule.QUERY_OR_NAME, "query")
        }
    }

    private fun isoDay(r: Reader, name: String): LocalDate? {
        val text = r.optionalString(name) ?: return null
        return try {
            LocalDate.parse(text)
        } catch (e: DateTimeParseException) {
            r.bad("The argument $name must be YYYY-MM-DD.", CallRule.BAD_FORMAT, name)
        }
    }

    private fun notes(r: Reader): List<NoteDraft> {
        val notes = r.array("notes").orEmpty().map { item ->
            val fields = Reader(item as? JsonObject ?: r.bad("Each note must be an object.", CallRule.NOT_OBJECT, "notes"), r.table, "notes")
            NoteDraft(fields.string("app"), fields.string("note", Tools.NOTE_LIMIT))
        }
        if (notes.groupingBy { it.app.trim().lowercase() }.eachCount().values.any { it > Tools.NOTES_PER_APP }) {
            r.bad("At most ${Tools.NOTES_PER_APP} notes per app.", CallRule.TOO_MANY_NOTES, "notes")
        }
        return notes
    }

    /** finish's memory entries (spec 22.8.1; plan 8H): at most 2, each a text of at most the memory's 1,000 characters. */
    private fun memories(r: Reader): List<String> {
        val entries = r.array("memory").orEmpty()
        if (entries.size > Tools.MEMORIES_PER_TASK) r.bad("At most ${Tools.MEMORIES_PER_TASK} memory entries.", CallRule.TOO_MANY_MEMORIES, "memory")
        return entries.map { entry ->
            val text = (entry as? JsonPrimitive)?.takeIf { it.isString }?.content ?: r.bad("Each memory entry must be a string.", CallRule.NOT_STRING, "memory")
            if (text.isBlank()) r.bad("A memory entry is empty.", CallRule.EMPTY, "memory")
            if (text.length > Tools.ENTRY_LIMIT) r.bad("A memory entry is longer than ${Tools.ENTRY_LIMIT} characters.", CallRule.TOO_LONG, "memory")
            text
        }
    }
}
