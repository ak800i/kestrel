package dev.kestrel.agent.tools

import dev.kestrel.agent.CallRule
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.goal.ChecklistRules
import java.util.Locale

/** Where the model is told a rule of Kestrel's checks of a tool call (spec 11.4, plan 9A, C4). */
sealed interface Statement {
    /**
     * The [sentence] of [tool]'s description, or of its [argument]'s, an argument of an array's items below the array's name
     * such as `evidence.target`; a null [tool] is every tool whose schema has [argument].
     */
    data class Stated(val tool: String?, val argument: String?, val sentence: String) : Statement

    /** A rule of a reply's form or of a schema's types, which the schema itself tells the model. */
    data object FormOrType : Statement

    /** A rule of the schema's types for every argument but [stated]'s, whose sentence tells it there too. */
    data class FormOrTypeBut(val stated: Stated) : Statement
}

/**
 * The one classification of every [CallRule] (spec 11.4, plan 9A, C4): a rule of a reply's form or of a schema's types,
 * which the schema tells, or a rule that one sentence of its tool's description states. [Tools] builds the descriptions
 * from the sentences here, so that a sentence and the description that holds it are one text. The map has no default: a
 * new rule is classified on purpose. This object reads only constants of [Tools], whose descriptions read it.
 */
object RuleStatements {
    // Every action on an element.
    internal const val CATEGORY = "Required for every action on an element."
    internal const val TARGET = "The number of an element in the newest observation."
    internal const val OCR_LINE = "An OCR line can only be tapped, at its centre, or looked at closer."

    // type_text and the placeholders.
    internal const val EDITABLE = "Type into an editable field: replace its whole text, or add text at its start or its end."
    internal const val KNOWN_PLACEHOLDERS = "Use only the placeholders that Kestrel showed in this task, exactly as written."

    /**
     * The one argument of each tool where a placeholder may stand: typed after the owner's yes, spoken as its kind, or, in
     * `list_events`' `calendar`, matched as the calendars' line showed it and never revealed (plan 9A). [ToolArguments]
     * refuses a placeholder anywhere else.
     */
    internal val PLACEHOLDER_ARGUMENTS: Map<String, String> = mapOf(
        Tools.TYPE_TEXT to "text", Tools.SAY to "text", Tools.FINISH to "summary", Tools.FAIL to "reason", Tools.UPDATE_CHECKLIST to "items",
        Tools.LIST_EVENTS to "calendar",
    )

    internal val PLACEHOLDER_PLACES: String = places(PLACEHOLDER_ARGUMENTS)

    /**
     * [PLACEHOLDER_PLACES] as a round with [capabilities] states it: only the arguments of the tools that it offers, so that a
     * round without data tools names no data tool (plan 9B, decision 20 and Task 9M).
     */
    internal fun placeholderPlaces(capabilities: Capabilities): String =
        if (capabilities.dataTools) PLACEHOLDER_PLACES else places(PLACEHOLDER_ARGUMENTS.filterKeys { it !in Tools.DATA_AND_INTENT })

    private fun places(arguments: Map<String, String>): String =
        arguments.map { (tool, argument) -> "the $argument of $tool" }.let { "A placeholder may stand only in ${it.dropLast(1).joinToString(", ")} and ${it.last()}." }

    // set_slider, search_conversations and skill.
    internal const val SLIDER = "Put a slider of the newest observation at a percent of its range."
    internal const val DAY_ORDER = "The last day to search: YYYY-MM-DD, not before the first."
    internal const val QUERY_OR_NAME = "Give a query, or a name, and with a skill's name a file that it links to."

    // set_alarm (plan 9A, the alarm's date).
    internal const val DAYS_OR_DATE = "Give days or a date, not both."

    // finish.
    internal const val EVIDENCE_CHECKED = "Kestrel checks the evidence; a claim without it fails."
    internal const val OPEN_ITEMS = "Finishing fails while an item of the checklist is todo or doing."
    internal const val TARGET_OR_STEP = "Each item gives a target or a step, not both, and a command only with its step."
    internal const val STILL_SHOWN = "Kestrel reads the screen again, and a cited element must still be on it."
    internal const val SENT_SHOWN = "When the task sent a message, cite the element that shows it; when it shared items, the chat that shows them."
    internal const val EVIDENCE_STEP = "The step of a data tool's result, of a list that repeat read or of a step that the owner did, which its result line names: Result (step 5) is step 5."

    // The same two rules of a round without data tools (plan 9B, decision 20), whose evidence steps are list reads and the owner's.
    internal const val TARGET_OR_STEP_OWNER = "Each item gives a target or a step, not both."
    internal const val EVIDENCE_STEP_OWNER = "The step of a list that repeat read or of a step that the owner did, which its result line names: Result (step 5) is step 5."
    internal val EVIDENCE_COMMAND = "Only for an earlier command's data note in \"${TaskRequest.CONVERSATION_HEADER}\": that command, as " +
        "\"Data from list_sms at step 1\" below \"Command 1\" is command 1, step 1. Only when this task answered from it, without acting on the screen or sending."

    /** How a step of an earlier command is cited, which the refusal of a step that is none of this task's says (plan 9A). */
    internal val CITE_EARLIER = "an earlier command's data note in \"${TaskRequest.CONVERSATION_HEADER}\" is cited with its command and step"
    internal const val CHECKED = "For a checkable element: whether it should be checked."
    internal const val PERCENT = "For a slider: the percent that it should now show."
    internal const val NOTES = "Notes for the next time in an app, at most ${Tools.NOTES_PER_APP} per app."
    internal val MEMORIES = "At most ${Tools.MEMORIES_PER_TASK} entries for the owner's memory, each one line of at most " +
        "${"%,d".format(Locale.ROOT, Tools.ENTRY_LIMIT)} characters: an alias, a fact or a note, made only of the owner's own words in this task, " +
        "such as the name he chose when you asked which contact he meant."

    // update_checklist.
    internal const val LEFT_OUT = "Send every step that is still todo or doing each time; a step that is done, skipped or failed may be left out and stays as it is."
    internal const val DONE_BY_STEP = "Mark a step done only with the number of the step that did it, which cannot come before the call that added the step."
    internal const val ONE_DOING = "At most one step is doing at a time."
    internal const val NOT_TWICE = "Never call ${Tools.UPDATE_CHECKLIST} twice in a row: act on the screen or use another tool in between."
    internal const val ITEMS = "The steps: 1 to ${ChecklistRules.MAX_ITEMS} in a call, each at most once."
    internal const val ITEM_ID = "The item's id from the last checklist result, such as c3; leave it out for a new item."
    internal const val DONE_TEXT = "A done step's text cannot change."
    internal const val DONE_STEPS = "It is a step that acted on the screen without failing, a data step with a result or a step that the owner did."
    internal const val RIDE = "Optional: the checklist's update that this step makes, as the items of ${Tools.UPDATE_CHECKLIST} and by its rules, so " +
        "that it costs no reply of its own. Kestrel checks it after this call ran, so a done step may name this call's own step when it acted " +
        "without failing; with finish, it may name finish's own step and is saved only when the finish is accepted. The result says whether it was saved."
    internal const val WHY = "Required for skipped or failed: why; at most ${ChecklistRules.TEXT_LIMIT} characters."

    private fun stated(tool: String?, argument: String?, sentence: String) = Statement.Stated(tool, argument, sentence)

    val ALL: Map<CallRule, Statement> = mapOf(
        CallRule.MALFORMED to Statement.FormOrType,
        CallRule.CUT to Statement.FormOrType,
        CallRule.FILTERED to Statement.FormOrType,
        CallRule.NO_CALL to Statement.FormOrType,
        CallRule.BAD_JSON to Statement.FormOrType,
        CallRule.ARGUMENTS_NOT_OBJECT to Statement.FormOrType,
        CallRule.UNKNOWN_TOOL to Statement.FormOrType,
        CallRule.NO_ACTION to Statement.FormOrType,
        // The schema's required arguments, and a sentence for the one that the model left out of actions on elements (C4).
        CallRule.MISSING_ARGUMENT to Statement.FormOrTypeBut(stated(null, "category", CATEGORY)),
        CallRule.NOT_STRING to Statement.FormOrType,
        CallRule.EMPTY to Statement.FormOrType,
        CallRule.TOO_LONG to Statement.FormOrType,
        CallRule.NOT_INTEGER to Statement.FormOrType,
        CallRule.OUT_OF_RANGE to Statement.FormOrType,
        CallRule.NOT_BOOLEAN to Statement.FormOrType,
        CallRule.NOT_IN_LIST to Statement.FormOrType,
        CallRule.NOT_ARRAY to Statement.FormOrType,
        CallRule.NOT_OBJECT to Statement.FormOrType,
        CallRule.BAD_FORMAT to Statement.FormOrType,
        CallRule.NO_SUCH_TARGET to stated(null, "target", TARGET),
        CallRule.OCR_TARGET to stated(null, "target", OCR_LINE),
        CallRule.NOT_EDITABLE to stated(Tools.TYPE_TEXT, null, EDITABLE),
        CallRule.NOT_SLIDER to stated(Tools.SET_SLIDER, null, SLIDER),
        CallRule.TARGET_OR_STEP to stated(Tools.FINISH, "evidence", TARGET_OR_STEP),
        CallRule.QUERY_OR_NAME to stated(Tools.SKILL, null, QUERY_OR_NAME),
        CallRule.DAY_ORDER to stated(Tools.SEARCH_CONVERSATIONS, "to", DAY_ORDER),
        CallRule.DAYS_OR_DATE to stated(Tools.SET_ALARM, "date", DAYS_OR_DATE),
        CallRule.TOO_MANY_NOTES to stated(Tools.FINISH, "notes", NOTES),
        CallRule.TOO_MANY_MEMORIES to stated(Tools.FINISH, "memory", MEMORIES),
        CallRule.PLACEHOLDER_UNKNOWN to stated(Tools.TYPE_TEXT, null, KNOWN_PLACEHOLDERS),
        CallRule.PLACEHOLDER_MISPLACED to stated(Tools.TYPE_TEXT, null, PLACEHOLDER_PLACES),
        CallRule.CHECKLIST_SIZE to stated(Tools.UPDATE_CHECKLIST, "items", ITEMS),
        CallRule.CHECKLIST_NAMED_TWICE to stated(Tools.UPDATE_CHECKLIST, "items", ITEMS),
        CallRule.CHECKLIST_UNKNOWN_ID to stated(Tools.UPDATE_CHECKLIST, "items.id", ITEM_ID),
        CallRule.CHECKLIST_LEFT_OUT to stated(Tools.UPDATE_CHECKLIST, null, LEFT_OUT),
        CallRule.CHECKLIST_DOING to stated(Tools.UPDATE_CHECKLIST, null, ONE_DOING),
        // The range of Kestrel's own ids, an Int (ChecklistItem.MAX_NUMBER), which no run can reach: a limit of a type.
        CallRule.CHECKLIST_NO_IDS to Statement.FormOrType,
        CallRule.CHECKLIST_DONE_TEXT to stated(Tools.UPDATE_CHECKLIST, "items.text", DONE_TEXT),
        CallRule.CHECKLIST_DONE_STEP to stated(Tools.UPDATE_CHECKLIST, "items.step", DONE_STEPS),
        CallRule.CHECKLIST_DONE_EARLY to stated(Tools.UPDATE_CHECKLIST, null, DONE_BY_STEP),
        CallRule.CHECKLIST_DONE_NO_STEP to stated(Tools.UPDATE_CHECKLIST, null, DONE_BY_STEP),
        CallRule.CHECKLIST_NO_WHY to stated(Tools.UPDATE_CHECKLIST, "items.why", WHY),
        CallRule.CHECKLIST_RIGHT_AFTER to stated(Tools.UPDATE_CHECKLIST, null, NOT_TWICE),
        CallRule.FINISH_OPEN_ITEMS to stated(Tools.FINISH, null, OPEN_ITEMS),
        CallRule.FINISH_NO_EVIDENCE to stated(Tools.FINISH, null, EVIDENCE_CHECKED),
        CallRule.FINISH_STEP to stated(Tools.FINISH, "evidence.step", EVIDENCE_STEP),
        CallRule.FINISH_RECORD to stated(Tools.FINISH, "evidence.command", EVIDENCE_COMMAND),
        CallRule.FINISH_UNOBSERVED to stated(Tools.FINISH, "evidence.target", TARGET),
        CallRule.FINISH_GONE to stated(Tools.FINISH, "evidence", STILL_SHOWN),
        CallRule.FINISH_STATE_UNSAID to stated(Tools.FINISH, "evidence.checked", CHECKED),
        CallRule.FINISH_STATE to stated(Tools.FINISH, "evidence.checked", CHECKED),
        CallRule.FINISH_PERCENT_UNSAID to stated(Tools.FINISH, "evidence.percent", PERCENT),
        CallRule.FINISH_PERCENT to stated(Tools.FINISH, "evidence.percent", PERCENT),
        CallRule.FINISH_NOT_SENT to stated(Tools.FINISH, "evidence", SENT_SHOWN),
        CallRule.FINISH_NOT_SHARED to stated(Tools.FINISH, "evidence", SENT_SHOWN),
    )
}
