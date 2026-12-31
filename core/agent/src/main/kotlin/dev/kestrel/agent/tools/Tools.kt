package dev.kestrel.agent.tools

import dev.kestrel.agent.goal.ChecklistRules
import dev.kestrel.agent.goal.HistoryPort
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.agent.loop.LoopStart
import dev.kestrel.agent.loop.RowEffect
import dev.kestrel.agent.loop.WaitTime
import dev.kestrel.agent.memory.RoutePath
import dev.kestrel.agent.port.DataPort
import dev.kestrel.agent.port.FileSort
import dev.kestrel.agent.port.FileType
import dev.kestrel.providers.chat.ToolSpec
import dev.kestrel.safety.Category
import dev.kestrel.safety.TextPlace
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The agent's tools (design D10 to D12 of sub-project 5; spec 11.4), in one fixed order, byte for byte the same in every
 * request, so that the prompt cache holds (r51). The schemas stay within spec 10.3's subset, which `ToolSpec` checks;
 * the subset has no minimum, maximum or length, so the limits are written into the descriptions and `ToolArguments`
 * checks them. Only the five tools that act on an element declare a `category`; code fixes the others' (design D13).
 */
object Tools {
    const val TAP = "tap"
    const val LONG_PRESS = "long_press"
    const val TYPE_TEXT = "type_text"
    const val SCROLL = "scroll"
    const val SWIPE = "swipe"
    const val BACK = "back"
    const val HOME = "home"
    const val OPEN_APP = "open_app"
    const val OPEN_URL = "open_url"
    const val OPEN_DEEP_LINK = "open_deep_link"
    const val OPEN_SETTINGS = "open_settings"
    const val WAIT = "wait"
    const val LOOK_CLOSER = "look_closer"
    const val FIND_CONTACT = "find_contact"
    const val FIND_MEDIA = "find_media"
    const val SHARE_MEDIA = "share_media"
    const val LIST_EVENTS = "list_events"
    const val CREATE_EVENT = "create_event"
    const val SET_ALARM = "set_alarm"
    const val SET_TIMER = "set_timer"
    const val LIST_NOTIFICATIONS = "list_notifications"
    const val LIST_SMS = "list_sms"
    const val COMPOSE_SMS = "compose_sms"
    const val LIST_CALLS = "list_calls"
    const val GET_LOCATION = "get_location"
    const val MEDIA_CONTROL = "media_control"
    const val NAVIGATE = "navigate"
    const val ASK_USER = "ask_user"
    const val SAY = "say"
    const val FINISH = "finish"
    const val FAIL = "fail"
    const val MEMORY = "memory"
    const val SET_SLIDER = "set_slider"
    const val ADD_CONTACT = "add_contact"
    const val DELETE_CONTACT = "delete_contact"
    const val UPDATE_CHECKLIST = "update_checklist"
    const val SEARCH_CONVERSATIONS = "search_conversations"
    const val SKILL = "skill"
    const val LIST_ALARMS = "list_alarms"
    const val REPEAT = "repeat"
    const val WEB_SEARCH = "web_search"
    const val WEB_FETCH = "web_fetch"
    const val LIST_FILES = "list_files"
    const val READ_FILE = "read_file"
    const val OPEN_FILE = "open_file"
    const val MOVE_FILE = "move_file"
    const val DELETE_FILE = "delete_file"
    const val INSTALL_APK = "install_apk"
    const val WAIT_FOR_TIME = "wait_for_time"
    const val WAIT_FOR_NOTIFICATION = "wait_for_notification"
    const val WAIT_FOR_SCREEN = "wait_for_screen"

    /** The tools whose call declares a category: those that act on an element. */
    val WITH_CATEGORY: Set<String> = setOf(TAP, LONG_PRESS, TYPE_TEXT, SCROLL, SWIPE, SET_SLIDER, REPEAT)

    /**
     * The tools that act on the screen in an app's window, on an element or the screen before them: a routine's step of one
     * of them replays only on its recorded screen (section 11.9), and the run counts its app as one that it acted in (plan
     * 8H, "Changes to the design" 8). Opening an app, a link or a settings page, going home and waiting act in none.
     */
    val ON_SCREEN: Set<String> = WITH_CATEGORY + BACK

    /**
     * The tools that act on the screen: a step of one of them that ran without failing may mark a checklist item done
     * (design 7.2 of sub-project 7). `wait` and `look_closer` only look, and the dialogue tools only talk.
     */
    val ACTING: Set<String> = WITH_CATEGORY + setOf(BACK, HOME, OPEN_APP, OPEN_URL, OPEN_DEEP_LINK, OPEN_SETTINGS)

    /** The data tools that show an app: what they open takes the screen, as an action does. */
    private val SHOWS_AN_APP: Set<String> = setOf(SHARE_MEDIA, CREATE_EVENT, SET_ALARM, SET_TIMER, LIST_ALARMS, COMPOSE_SMS, NAVIGATE, OPEN_FILE, INSTALL_APK)

    /**
     * The tools whose own call changes something that stays, without a tap on the screen (spec 14.5): the run counts as one
     * that acted from the call's start, its report names the change, and a `finish` may cite the step (spec 11.8).
     */
    val LASTING: Set<String> = setOf(MEMORY, SET_ALARM, SET_TIMER, MEDIA_CONTROL, ADD_CONTACT, DELETE_CONTACT, MOVE_FILE, DELETE_FILE)

    /** The tools that act on the screen, show an app or read the screen, as `finish` does to check its evidence: they need the task's own screen (section 11.7). */
    val NEEDS_SCREEN: Set<String> = ACTING + SHOWS_AN_APP + setOf(WAIT, WAIT_FOR_SCREEN, LOOK_CLOSER, FINISH)

    /** The tools that only let time pass, without acting. */
    val WAITS: Set<String> = setOf(WAIT, WAIT_FOR_TIME, WAIT_FOR_NOTIFICATION, WAIT_FOR_SCREEN)

    /** The argument of a checklist's update that rides along with another call of the same reply. */
    const val RIDE = "checklist"

    internal const val FOCUS = "focus_id"
    internal val CHECKLIST_FIELDS = setOf(RIDE, "completes", FOCUS)

    internal const val REASON_LIMIT = 120
    internal const val QUESTION_LIMIT = 200
    internal const val SAY_LIMIT = 600
    internal const val SUMMARY_LIMIT = 300
    internal const val ANSWER_LIMIT = 600
    internal const val FAIL_LIMIT = 200
    internal const val NOTE_LIMIT = 200
    internal const val NOTES_PER_APP = 3
    internal const val WAIT_MAX = 10
    internal const val SCREEN_MINUTES = 5
    internal const val LIST_MAX = 20
    internal const val TIMER_MAX = 86_400
    internal const val NAME_LIMIT = 80
    internal const val NUMBER_LIMIT = 40
    internal const val QUERY_LIMIT = 200
    internal const val ADDRESS_LIMIT = 2_048
    internal const val ENTRY_LIMIT = 1_000
    internal const val MEMORIES_PER_TASK = 2

    internal val DIRECTIONS = listOf("up", "down", "left", "right")
    internal val DAYS = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")

    private fun string(description: String, values: List<String>? = null): JsonObject = JsonObject(
        buildMap {
            put("type", JsonPrimitive("string"))
            put("description", JsonPrimitive(description))
            if (values != null) put("enum", JsonArray(values.map(::JsonPrimitive)))
        },
    )

    private fun integer(description: String): JsonObject = JsonObject(mapOf("type" to JsonPrimitive("integer"), "description" to JsonPrimitive(description)))

    private fun boolean(description: String): JsonObject = JsonObject(mapOf("type" to JsonPrimitive("boolean"), "description" to JsonPrimitive(description)))

    private fun array(description: String?, items: JsonObject): JsonObject = JsonObject(
        buildMap {
            put("type", JsonPrimitive("array"))
            if (description != null) put("description", JsonPrimitive(description))
            put("items", items)
        },
    )

    private fun objectOf(properties: List<Pair<String, JsonObject>>, required: List<String>, description: String? = null): JsonObject = JsonObject(
        buildMap {
            put("type", JsonPrimitive("object"))
            if (description != null) put("description", JsonPrimitive(description))
            put("properties", JsonObject(properties.toMap()))
            if (required.isNotEmpty()) put("required", JsonArray(required.map(::JsonPrimitive)))
        },
    )

    private val target = "target" to integer("${RuleStatements.TARGET} ${RuleStatements.OCR_LINE}")
    private val optionalTarget = "target" to integer("${RuleStatements.TARGET} ${RuleStatements.OCR_LINE} Leave it out for the whole screen.")
    private val reason = "reason" to string(
        "For the owner: a verb in -ing, the item and the app, e.g. 'Pasting text into Keep'. At most $REASON_LIMIT characters.",
    )

    // The system prompt says what each category covers, once for every tool that declares one.
    private val category = "category" to string("${RuleStatements.CATEGORY} Kestrel's code checks it.", Category.DECLARED.map { it.wire })
    private val direction = "direction" to string("Which way to move the content's view: up, down, left or right.", DIRECTIONS)

    private val file = "file" to string("Its number from list_files.")

    internal val itemStates = ItemState.entries.filterNot { it == ItemState.DOING }.associateBy { it.wire }
    private val states = itemStates.keys.toList()
    private val focus = FOCUS to string("One existing open id, e.g. c2. Omit until Kestrel assigns ids.")
    private val ridingItem = objectOf(
        listOf(
            "id" to JsonObject(mapOf("type" to JsonPrimitive("string"))),
            "text" to JsonObject(mapOf("type" to JsonPrimitive("string"))),
            "state" to JsonObject(mapOf("type" to JsonPrimitive("string"), "enum" to JsonArray(states.map(::JsonPrimitive)))),
            "answer" to JsonObject(mapOf("type" to JsonPrimitive("boolean"))),
            "step" to JsonObject(mapOf("type" to JsonPrimitive("integer"))),
            "why" to JsonObject(mapOf("type" to JsonPrimitive("string"))),
        ),
        listOf("state"),
    )

    /**
     * The checklist's fields that ride along with [name]'s call (plan 9B, A72). The system prompt defines them once, and
     * [UPDATE_CHECKLIST] describes their items, so each tool carries only their types (A83: their descriptions in every
     * tool took a local Ollama model's room for a task); finish's `completes` keeps the rule that only it has. The tools of
     * [WITHOUT_RIDE] leave out [RIDE] for the same reason: its items' schema is most of what such a tool would cost, and a plan
     * can ride on another call or go to [UPDATE_CHECKLIST].
     */
    private fun ride(name: String): List<Pair<String, JsonObject>> = listOfNotNull(
        (RIDE to array(null, ridingItem)).takeIf { name !in WITHOUT_RIDE },
        FOCUS to JsonObject(mapOf("type" to JsonPrimitive("string"))),
        "completes" to array(if (name == FINISH) RuleStatements.ANSWER else null, JsonObject(mapOf("type" to JsonPrimitive("string")))),
    )

    private fun tool(name: String, description: String, properties: List<Pair<String, JsonObject>>, required: List<String>): ToolSpec =
        ToolSpec(name, description, objectOf(if (name in RIDES) properties + ride(name) else properties, required))

    /**
     * The data tools and the intent tools, which a round without data tools neither describes nor accepts (plan 9B,
     * decision 20): it works through the screen, and opens apps by their launcher entry with [OPEN_APP].
     */
    val DATA_AND_INTENT: Set<String> = setOf(
        FIND_CONTACT, FIND_MEDIA, SHARE_MEDIA, LIST_EVENTS, CREATE_EVENT, SET_ALARM, SET_TIMER, LIST_NOTIFICATIONS, LIST_SMS, COMPOSE_SMS,
        LIST_CALLS, GET_LOCATION, MEDIA_CONTROL, NAVIGATE, ADD_CONTACT, DELETE_CONTACT, SEARCH_CONVERSATIONS, OPEN_URL, OPEN_DEEP_LINK, OPEN_SETTINGS,
        LIST_ALARMS, WAIT_FOR_NOTIFICATION,
    )

    /** The tools that reach the web without the screen, which only a round with web access has, and never a routine (D55). */
    val WEB: Set<String> = setOf(WEB_SEARCH, WEB_FETCH)

    /** The tools of the phone's shared storage, which only a round with All-files access has (D56). */
    val FILES: Set<String> = setOf(LIST_FILES, READ_FILE, OPEN_FILE, MOVE_FILE, DELETE_FILE, INSTALL_APK)

    // The file tools, and the tools whose call is seldom the start of a plan.
    private val WITHOUT_RIDE: Set<String> = FILES + setOf(GET_LOCATION, MEDIA_CONTROL, LIST_CALLS)

    /** The tools that no routine may hold: what they name, such as `w1` or `f1`, means nothing in a later task. */
    val NOT_IN_ROUTINES: Set<String> = WEB + FILES

    // A wait does no work of a plan, so its call carries none.
    val RIDES: Set<String> = ACTING + (DATA_AND_INTENT - WAITS) + WEB + FILES + FINISH

    // Every tool in its order, each description rendered from [capabilities], without the tools that they do not offer.
    private fun specs(capabilities: Capabilities): List<ToolSpec> = listOf(
        tool(TAP, "Tap an element of the newest observation.", listOf(target, reason, category), listOf("target", "reason", "category")),
        tool(LONG_PRESS, "Long-press an element of the newest observation.", listOf(target, reason, category), listOf("target", "reason", "category")),
        tool(
            TYPE_TEXT,
            "${RuleStatements.EDITABLE} The field needs no tap first, which would be a step of its own. A placeholder such as [OTP_1] is typed as its real value only after the owner's yes. ${RuleStatements.KNOWN_PLACEHOLDERS} " +
                RuleStatements.placeholderPlaces(capabilities),
            listOf(
                target,
                "text" to string("The text to type: the field's whole new text, or with at start or end, only the text to add."),
                "at" to string(
                    "Where the text goes: whole, the default, replaces the field's whole text; start adds it before the text that the field holds, " +
                        "and end after it, keeping that text. Put any space or line break between them into text.",
                    TextPlace.entries.map { it.wire },
                ),
                reason,
                category,
            ),
            listOf("target", "text", "reason", "category"),
        ),
        tool(
            SCROLL,
            "Scroll an element, or the largest scrollable element of the screen, to show more content in the given direction: down shows what is below.",
            listOf(
                direction, optionalTarget,
                "far" to boolean(
                    "Fling it many pages at once, as to go back to a list's top or reach its end without reading the pages between; each fling " +
                        "is one step. Leave it out to scroll one page.",
                ),
                reason, category,
            ),
            listOf("direction", "reason", "category"),
        ),
        tool(
            SWIPE,
            "Swipe across an element or the screen in the given direction. Left and right only on an element that scrolls sideways or on a screen without a list that scrolls up and down.",
            listOf(direction, optionalTarget, reason, category),
            listOf("direction", "reason", "category"),
        ),
        tool(BACK, "Press Android's Back.", listOf(reason), listOf("reason")),
        tool(HOME, "Go to the home screen.", listOf(reason), listOf("reason")),
        tool(OPEN_APP, "Open an installed app by its name.", listOf("name" to string("The app's name as the launcher shows it, or its package name when two apps share a name."), reason), listOf("name", "reason")),
        tool(
            OPEN_URL,
            "Open an https link in a browser. Use this to open web pages; never type into a browser's address bar.",
            listOf("url" to string("An https link."), "browser" to string("Which browser: default, firefox or chrome.", Browser.entries.map { it.wire }), reason),
            listOf("url", "reason"),
        ),
        tool(
            OPEN_DEEP_LINK,
            "Open a link into an app. Only these schemes: viber, whatsapp, tg, waze, google.navigation, geo, tel, sms and mailto. A tel link only opens the dial screen. " +
                "When the owner names the app, give it as app, so that the link opens in that app without a chooser.",
            listOf(
                "uri" to string("The link."),
                reason,
                "app" to string("The app that should open the link, when the owner names it: an installed app's name, such as Google Maps, or its package name. Leave it out to let Android choose."),
            ),
            listOf("uri", "reason"),
        ),
        tool(
            OPEN_SETTINGS,
            "Open a page of Android's settings.",
            listOf("page" to string("The settings page.", SettingsPage.entries.map { it.wire }), reason),
            listOf("page", "reason"),
        ),
        tool(
            WAIT,
            "Let the screen load: ends once it changes or the time runs out. For a condition use $WAIT_FOR_SCREEN; for a time use $WAIT_FOR_TIME.",
            listOf("seconds" to integer("How long to wait at most: 1 to $WAIT_MAX seconds."), reason),
            listOf("seconds", "reason"),
        ),
        tool(
            LOOK_CLOSER,
            "When the observation misses something that the screen shows: the first call reads text with OCR, the second may send a screenshot, the third asks the owner to pick a number. On a target whose text was cut, each call first reads that whole text in pages.",
            listOf(optionalTarget, reason),
            listOf("reason"),
        ),
        tool(FIND_CONTACT, "Find contacts by name: their numbers, e-mail addresses and messaging apps.", listOf("name" to string("The name to look for.")), listOf("name")),
        tool(
            FIND_MEDIA,
            "Find photos and videos taken on a day or between two days. Returns item numbers such as m1, never the pictures.",
            listOf(
                "day" to string("today, yesterday or YYYY-MM-DD."),
                "until" to string("The last day: today, yesterday or YYYY-MM-DD; leave it out for one day."),
                "kinds" to string("photos, videos or both.", listOf("photos", "videos", "both")),
            ),
            listOf("day"),
        ),
        tool(
            SHARE_MEDIA,
            "Open an app's share screen with media items that find_media returned. The send itself happens on the screen.",
            listOf(
                "app" to string("telegram, whatsapp, viber, gmail, or an installed app's name, or its package name when two apps share a name."),
                "items" to array("The item numbers, such as m1.", string("An item number.")),
            ),
            listOf("app", "items"),
        ),
        tool(
            LIST_EVENTS,
            "List calendar events between two days, ${DataPort.EVENTS_PAGE} a page.",
            listOf(
                "from" to string("The first day: YYYY-MM-DD."),
                "to" to string("The last day: YYYY-MM-DD."),
                "calendar" to string("A calendar's name or account, as the first line of a result names them; leave it out for every calendar."),
                "page" to integer("From 1; the last line of a result names the next page."),
            ),
            listOf("from", "to"),
        ),
        tool(
            CREATE_EVENT,
            "Open the calendar app's screen for a new event with these details; saving it happens on the screen.",
            listOf(
                "title" to string("The event's title."),
                "start" to string("YYYY-MM-DDTHH:MM, local time."),
                "end" to string("YYYY-MM-DDTHH:MM, local time."),
                "location" to string("Where."),
            ),
            listOf("title", "start"),
        ),
        tool(
            SET_ALARM,
            "Set an alarm; its result says when it rings. Kestrel checks Google Clock and Samsung Clock before setting it.",
            listOf(
                "hour" to integer("0 to 23."),
                "minute" to integer("0 to 59."),
                "label" to string("The alarm's label."),
                "days" to array("The days on which it repeats; leave it out for an alarm that rings once.", string("A day.", DAYS)),
                "date" to string(
                    "The day on which an alarm that rings once rings, as the owner says it: today, tomorrow or YYYY-MM-DD. Leave it out for " +
                        "the next time that the clock reaches: today while its time is still ahead, else tomorrow. ${RuleStatements.DAYS_OR_DATE}",
                ),
            ),
            listOf("hour", "minute"),
        ),
        tool(
            SET_TIMER,
            "Start a timer.",
            listOf("seconds" to integer("1 to $TIMER_MAX seconds."), "label" to string("The timer's label.")),
            listOf("seconds"),
        ),
        tool(LIST_NOTIFICATIONS, "List the notifications that show now, newest first, at most $LIST_MAX.", emptyList(), emptyList()),
        tool(
            LIST_SMS,
            "List text messages, newest first.",
            listOf("from" to string("A number or a contact's name; leave it out for all."), "limit" to integer("How many: 1 to $LIST_MAX.")),
            emptyList(),
        ),
        tool(
            COMPOSE_SMS,
            "Open the messages app with a text message to a number. The send itself happens on the screen.",
            listOf("number" to string("The phone number."), "text" to string("The message.")),
            listOf("number", "text"),
        ),
        tool(LIST_CALLS, "List recent calls, newest first.", listOf("limit" to integer("How many: 1 to $LIST_MAX.")), emptyList()),
        tool(GET_LOCATION, "Get the phone's location from satellites.", emptyList(), emptyList()),
        tool(
            MEDIA_CONTROL,
            "Control the media that plays.",
            listOf("action" to string("play, pause, next or previous.", listOf("play", "pause", "next", "previous"))),
            listOf("action"),
        ),
        tool(
            NAVIGATE,
            "Start turn-by-turn navigation in Waze or Google Maps, when the owner asks for directions or to go somewhere. To show a place on a map, " +
                "open a geo: link with open_deep_link instead.",
            listOf(
                "app" to string("waze or google_maps.", listOf("waze", "google_maps")),
                "to" to string("home, work, coordinates as lat,lon, or an address."),
                "mode" to string("For Google Maps: drive, bicycle, walk or two_wheeler.", listOf("drive", "bicycle", "walk", "two_wheeler")),
            ),
            listOf("app", "to"),
        ),
        tool(
            ASK_USER,
            "Ask the owner a question that only he can answer, and wait for his spoken answer.",
            listOf("question" to string("The question; at most $QUESTION_LIMIT characters.")),
            listOf("question"),
        ),
        tool(SAY, "Tell the owner something.", listOf("text" to string("What to say; at most $SAY_LIMIT characters.")), listOf("text")),
        tool(
            FINISH,
            "End the task as done. ${RuleStatements.EVIDENCE_CHECKED} ${RuleStatements.OPEN_ITEMS}",
            listOf(
                "summary" to string(
                    "What was done and the key result, as the owner will hear it without seeing the screen: one or two sentences, at most " +
                        "$SUMMARY_LIMIT characters. No element or step numbers, IDs, links, lists or Markdown, unless he asked for them. Leave out a " +
                        "send that he confirmed, because Kestrel names it itself.",
                ),
                "answer" to string(
                    "For a task that asks a question: only the exact answer, in the form that he asked for, without a sentence around it; at " +
                        "most $ANSWER_LIMIT characters. Leave it out for any other task.",
                ),
                "evidence" to array(
                    if (capabilities.dataTools) {
                        "What shows that the task is done: elements of the newest observation, or the steps of data tools. ${RuleStatements.TARGET_OR_STEP} " +
                            "${RuleStatements.STILL_SHOWN} ${RuleStatements.SENT_SHOWN}"
                    } else {
                        "What shows that the task is done: elements of the newest observation, or the steps that the owner did. " +
                            "${RuleStatements.TARGET_OR_STEP_OWNER} ${RuleStatements.STILL_SHOWN} ${RuleStatements.SENT_SHOWN}"
                    },
                    objectOf(
                        listOfNotNull(
                            "target" to integer(RuleStatements.TARGET),
                            "step" to integer(
                                "${if (capabilities.dataTools) RuleStatements.EVIDENCE_STEP else RuleStatements.EVIDENCE_STEP_OWNER} " +
                                    "A step that acted on the screen is no evidence: cite its element instead.",
                            ),
                            ("command" to integer(RuleStatements.EVIDENCE_COMMAND)).takeIf { capabilities.dataTools },
                            "checked" to boolean(RuleStatements.CHECKED),
                            "percent" to integer(RuleStatements.PERCENT),
                        ),
                        emptyList(),
                    ),
                ),
                "signature" to string("The kind of task, such as messaging.send_text.viber."),
                "notes" to array(
                    "${RuleStatements.NOTES} A note is a path of fixed verbs and quoted labels " +
                        "joined by arrows, such as: open \"Chats\" → tap \"New chat\". The verbs are open, tap, long press, type into and " +
                        "scroll, each with the label of the element that it acts on, and back; at most ${RoutePath.MAX_STEPS} steps. Kestrel " +
                        "keeps only a path whose labels your own steps acted on.",
                    objectOf(listOf("app" to string("The app's name."), "note" to string("The path; at most $NOTE_LIMIT characters.")), listOf("app", "note")),
                ),
                // Spec 22.8.1 (plan 8H): Kestrel keeps an entry only when each of its words is the owner's in this task.
                "memory" to array(RuleStatements.MEMORIES, string("One entry.")),
            ),
            listOf("summary", "evidence"),
        ),
        tool(FAIL, "End the task because it cannot be done.", listOf("reason" to string("Why; at most $FAIL_LIMIT characters. Name an access that is off in Kestrel's settings when it would have helped.")), listOf("reason")),
        // Spec 22.5.5 (plan 8E): one tool for the owner's memory, in place of remember and forget.
        tool(
            MEMORY,
            "Recall aliases, facts or notes. This tool asks the owner before any change.",
            listOf(
                "action" to string("recall, add, change or remove.", MemoryAction.entries.map { it.wire }),
                "query" to string("For recall: the words to look for; at most $QUERY_LIMIT characters."),
                "entry" to string(
                    "For add: the new entry, one line of at most $ENTRY_LIMIT characters: an alias (name → what it names), a fact (key = value) or a " +
                        "note. Save named instructions as name = steps, using the exact name. For change or remove: the entry or its key.",
                ),
                "replacement" to string("For change: the new entry, one line."),
                "file" to string("For add: the name of the memory file, such as travel; owner when left out."),
            ),
            listOf("action"),
        ),
        // New tools go at the end, so that the earlier tools keep their order and text (spec 11.4).
        tool(
            SET_SLIDER,
            "${RuleStatements.SLIDER} Kestrel reads the value back.",
            listOf(
                target,
                "percent" to integer("Where to put the slider, in percent of its range: 0 is its lowest and 100 its highest."),
                reason,
                category,
            ),
            listOf("target", "percent", "reason", "category"),
        ),
        tool(
            ADD_CONTACT,
            "Add a contact with a name and a phone number to the phone's own contacts, which no online account syncs. Use it instead of a contacts app.",
            listOf(
                "name" to string("The contact's name; at most $NAME_LIMIT characters."),
                "number" to string("The phone number, with digits, spaces, dashes, brackets and a leading +; at most $NUMBER_LIMIT characters."),
            ),
            listOf("name", "number"),
        ),
        tool(
            DELETE_CONTACT,
            "Delete a contact that the task's newest find_contact result lists, by its number there: 2 for contact 2. Use it instead of a contacts app.",
            listOf("contact" to integer("The contact's number in the newest find_contact result.")),
            listOf("contact"),
        ),
        // Design 7.2 of sub-project 7: ChecklistRules checks the list, Kestrel gives the ids.
        tool(
            UPDATE_CHECKLIST,
            "Plan the goal. Send only changes. ${RuleStatements.DONE_BY_STEP} ${RuleStatements.ONE_DOING}",
            listOf(
                focus,
                "items" to array(
                    "${RuleStatements.ITEMS} New steps go at the end, in the order given.",
                    objectOf(
                        listOf(
                            "id" to string(RuleStatements.ITEM_ID),
                            "text" to string("Required for a new item; at most ${ChecklistRules.TEXT_LIMIT} characters. ${RuleStatements.DONE_TEXT}"),
                            "state" to string("Use todo for new work.", states),
                            "answer" to boolean("Set only on creation for an item that just reports the answer."),
                            "step" to integer("For done: the number of the step that did it, which its result line names: Result (step 4) is step 4. ${RuleStatements.DONE_STEPS}"),
                            "why" to string(RuleStatements.WHY),
                        ),
                        listOf("state"),
                    ),
                ),
            ),
            listOf("items"),
        ),
        // Design 9.4 of sub-project 7: the search runs on the phone, and only its matches reach the model.
        tool(
            SEARCH_CONVERSATIONS,
            "Search the owner's earlier conversations with Kestrel on this phone. Returns at most ${HistoryPort.MAX_MATCHES} earlier commands that match, " +
                "the best match first; of two that match alike, the newer comes first. Use it when the owner refers to something from before that this conversation does not hold.",
            listOf(
                "query" to string("Words to look for: a name, an app, a topic; at most $QUERY_LIMIT characters."),
                "from" to string("The first day to search: YYYY-MM-DD."),
                "to" to string(RuleStatements.DAY_ORDER),
            ),
            listOf("query"),
        ),
        // Spec 22.6.2 (plans 8C and 8F): the owner's instructions that load on demand, his skills and the files that they link to.
        tool(
            SKILL,
            "Load a skill or the owner's instructions that the index lists, by its name, or a file that a skill links to, by the skill's name and the file; or search them with a query. " +
                RuleStatements.QUERY_OR_NAME,
            listOf(
                "query" to string("Words to look for in the names and descriptions; at most $QUERY_LIMIT characters."),
                "name" to string("The name of a skill or an instructions file, as the index or a search names it."),
                "file" to string("A file that the skill links to, by its path in the skill's folder, as the skill's list of linked files names it."),
            ),
            emptyList(),
        ),
        // Plan 9A's release candidate (live run of 17 December 2026): the clock's alarms as data, so that no task needs the
        // clock's alarm list, with its "Add alarm", in front to read them.
        tool(
            LIST_ALARMS,
            "List alarms in Google Clock or Samsung Clock: each one's time, whether it is on, when it rings and its label. Kestrel reads them on the clock's " +
                "alarm list and then shows again the screen that was in front.",
            emptyList(),
            emptyList(),
        ),
        // Plan 9B, Task 15 (Coati 3.4): one action over many rows of a list, which Kestrel runs and checks row by row.
        tool(
            REPEAT,
            "Read multiple pages of a list from where it shows now, without tapping (effect read, category reading), or do the same action on many rows, from the list's top unless from is here: tap the control in each row " +
                "that holds match (every row when left out), scrolls the list when no such row is visible, and stops at count, at a row that " +
                "holds stop_text, at the list's end, or when it cannot tell which row changed. Every action passes the same safety checks as a " +
                "tap, and each action counts as a step, the first one being this call's own. The result names the rows done, why it stopped and " +
                "whether it reached the list's end, and for read and open-and-return what it read.",
            listOf(
                "list" to integer("The number of the list in the newest observation."),
                "effect" to string(
                    "read (scroll down and return visible pages for counting, comparing or finding duplicates; no taps), remove (the row leaves the list), state (a state such as checked or starred changes), " +
                        "edit (a text of the row changes) or open-and-return (it opens each row, returns what the opened screen shows, and Kestrel goes back).",
                    RowEffect.entries.map { it.wire },
                ),
                "control" to string("The label of the control within each row, such as Delete; leave it out to tap the row itself."),
                "match" to string("A text that a row must hold to be done; leave it out for every row."),
                "count" to integer("At most this many scrolls for read, or rows for other effects; omit for the whole list."),
                "stop_text" to string("Stop when a row holding this text shows."),
                "formatting" to boolean(
                    "For read only: true when the answer depends on how rows look, such as red or struck-through text, which Kestrel then reads " +
                        "on the phone at some cost of time; leave it out to read the text only.",
                ),
                "from" to string(
                    "Where an action on rows begins: top, the default, scrolls the list to its top first, so that the whole list is done; here begins " +
                        "at the rows that show: right after a repeat on the same list with the same effect, control and match, it goes on after the " +
                        "rows that that repeat did, as after it stopped at count or a bound; otherwise at the first matching row that shows. " +
                        "A read always begins at the rows that show.",
                    LoopStart.entries.map { it.wire },
                ),
                reason,
                category,
            ),
            listOf("list", "effect", "reason", "category"),
        ),
        // Spec 11.4: a time of the owner's, which Kestrel's code keeps, apart from `wait`, which a change of the screen ends. It
        // stands before the tools that only some rounds have, and has no reason, because Kestrel words a wait itself.
        tool(
            WAIT_FOR_TIME,
            "Keep every duration and time of day that the owner asked for, even seconds, whatever the screen does. Call it before you do what comes after it. " +
                "If it has passed today, call this too and do not act. If it is over ${WaitTime.MAX_MINUTES} minutes away, do not wait, nor in parts: " +
                "ask him if an alarm or a reminder will do." +
                if (capabilities.dataTools) " For a message or a download: $WAIT_FOR_NOTIFICATION." else "",
            listOf("seconds" to integer("How long."), "clock" to string("Or until this time: HH:MM, 24-hour.")),
            emptyList(),
        ),
        // Spec 11.4: Kestrel's notification listener ends the wait, so that no model looks again and again.
        tool(
            WAIT_FOR_NOTIFICATION,
            "For 'when', wait once and get the next notification's text. Only for 'whenever' or a recurring rule, call $FAIL instead: I can wait for the next notification, but not every one. " +
                "For an app or a finished download set app only. For a person set from, plus app if known. " +
                "For this page: $WAIT_FOR_SCREEN.",
            listOf(
                "from" to string("Person who writes. Never an app or service."),
                "app" to string("Name of the app that sends the notification."),
                "words" to string("Only literal words the owner requires in the message. Do not guess."),
                "minutes" to integer("At most ${WaitTime.MAX_MINUTES}, the default."),
            ),
            emptyList(),
        ),
        tool(
            WAIT_FOR_SCREEN,
            "Watch this page once, keeping it open. Never for a recurring rule. Check the result before acting.",
            listOf(
                "condition" to string("Disappearance needs text seen now. State needs one control.", ScreenCondition.byName.keys.toList()),
                "text" to string("Whole label, not a number or a pattern. At most $NAME_LIMIT characters."),
                "minutes" to integer("Limit: 1 to ${WaitTime.MAX_MINUTES}, default $SCREEN_MINUTES."),
            ),
            listOf("condition", "text"),
        ),
        // D55: the web without the screen. A result's number stands for its address, which the model never copies.
        tool(
            WEB_SEARCH,
            "Search the web without opening a browser. Returns up to 8 results, each with a number such as w1, its title, its site and a summary that a model wrote. For an exact fact, read the page with web_fetch.",
            listOf("query" to string("What to search for; at most $QUERY_LIMIT characters.")),
            listOf("query"),
        ),
        tool(
            WEB_FETCH,
            "Read a web page's text without opening a browser. Returns its title, its site, its text in pages and its links, each with a number.",
            listOf(
                "address" to string("A number that a web tool's result gave in this task, such as w1, or an https address of at most $ADDRESS_LIMIT characters."),
                "page" to integer("From 1; a result says how many pages the text has."),
            ),
            listOf("address"),
        ),
        // D56: the phone's shared storage. A number stands for a file, so Kestrel acts only on a file that it listed in the task.
        // Their texts are short, because a local Ollama model has little room left (FixedPartTest).
        tool(
            LIST_FILES,
            "List or search the phone's shared storage. Each entry gets a number such as f1, which the other file tools take.",
            listOf(
                "folder" to string("A path such as Download, where downloads are, or a folder's number; leave it out for the whole storage."),
                "name" to string("Words of the name, looked for in the folders below too."),
                "type" to string("Only this kind.", FileType.entries.map { it.wire }),
                "sort" to string("newest is the default.", FileSort.entries.map { it.wire }),
                "page" to integer("From 1."),
            ),
            emptyList(),
        ),
        tool(READ_FILE, "Read a plain text file in pages.", listOf(file, "page" to integer("From 1.")), listOf("file")),
        tool(
            OPEN_FILE,
            "Open a file in an app on the screen; an APK needs install_apk.",
            listOf(file, "app" to string("An app that the owner named.")),
            listOf("file"),
        ),
        tool(
            MOVE_FILE,
            "Move a file or a folder, rename it, or both; it never replaces anything.",
            listOf(
                file,
                "folder" to string("Where it goes: a path or a folder's number."),
                "name" to string("Its new name, with the extension."),
            ),
            listOf("file"),
        ),
        tool(DELETE_FILE, "Delete a file or an empty folder for good, after the owner's yes.", listOf(file), listOf("file")),
        tool(INSTALL_APK, "Open Android's installer for an APK; the owner taps Install there himself.", listOf(file), listOf("file")),
    ).filter {
        when (it.name) {
            in DATA_AND_INTENT -> capabilities.dataTools
            WEB_SEARCH -> capabilities.webSearch
            WEB_FETCH -> capabilities.web
            in FILES -> capabilities.files
            else -> true
        }
    }

    private val OFFERED: Map<Capabilities, List<ToolSpec>> = Capabilities.POSSIBLE.associateWith(::specs)

    /** The tools that a round with [capabilities] offers the model, in their order (plan 9B, decision 20 and R2-7). */
    fun offered(capabilities: Capabilities): List<ToolSpec> = OFFERED.getValue(capabilities)

    /** Every tool with every capability, in its order. */
    val ALL: List<ToolSpec> = offered(Capabilities.ALL)

    private val byName = ALL.associateBy { it.name }

    fun spec(name: String): ToolSpec? = byName[name]

    private val argumentNames: Map<String, Set<String>> = ALL.associate { it.name to namesOf(it.parameters) }

    /**
     * The argument names of the tool [name]'s schema as a fault names them (spec 16.5): each property, and each property of
     * an array's items below the array's name, such as `evidence.target`; empty for a tool that Kestrel does not have.
     */
    fun argumentNames(name: String): Set<String> = argumentNames[name].orEmpty()

    private fun namesOf(schema: JsonObject): Set<String> = (schema["properties"] as? JsonObject).orEmpty().flatMap { (name, property) ->
        val items = (property as? JsonObject)?.get("items") as? JsonObject
        listOf(name) + (items?.get("properties") as? JsonObject).orEmpty().keys.map { "$name.$it" }
    }.toSet()
}

/** The `memory` tool's actions (spec 22.5.5), by their fixed words. */
enum class MemoryAction(val wire: String) {
    RECALL("recall"),
    ADD("add"),
    CHANGE("change"),
    REMOVE("remove"),
}
