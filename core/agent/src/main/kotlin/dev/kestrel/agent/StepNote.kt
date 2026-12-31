package dev.kestrel.agent

import dev.kestrel.agent.loop.Outcome
import dev.kestrel.safety.FieldKind
import dev.kestrel.safety.SafetyRule
import dev.kestrel.safety.TypedSource
import java.time.Duration

/**
 * One step of a run as the evaluation's record names it (design D28 of sub-project 5; spec 16.5): the [tool] of the
 * model's call, null when its reply named no tool that Kestrel knows; for `type_text` and `add_contact`, where the typed
 * text came from ([typed]), and for `type_text` the kind of field that it types into ([fieldKind]); the safety check's last
 * answer for the step's own action when it did not let it run at once ([verdict]); how its action failed, when it failed,
 * was refused or failed its check ([failure]), so that no checklist item can be done by it, and for a refusal the safety
 * rule that refused it ([refusedBy]; plan 8C) with the package of the app that an agent-free or Play services' refusal kept
 * the step out of ([refusedApp]; plan 8I's fix round); for an invalid call, the rule that it broke ([fault]); and the package of
 * the app in front of the screen that the model saw for the step ([front]; plan 8I's fix round, F6-d), which [fronts]
 * names. Kinds, names, packages and step numbers only, never a text of the owner, the screen or the model.
 */
data class StepNote(
    val tool: String?,
    val typed: TypedSource? = null,
    val fieldKind: FieldKind? = null,
    val verdict: StepVerdict? = null,
    val failure: StepFailure? = null,
    val refusedBy: SafetyRule? = null,
    val fault: CallFault? = null,
    val front: String? = null,
    val refusedApp: String? = null,
    /**
     * A fixed word for why the step failed, when Kestrel names one, such as a clock list's `no-list`, or for where a part of
     * a step that its result names stopped, such as `set_alarm`'s move to its date (plan 9C).
     */
    val cause: String? = null,
    /** The tools of the steps that a `finish` cited as its evidence, which [wire] leaves out and [cited] names. */
    val cited: List<String> = emptyList(),
    /** The actual time spent waiting, measured from the timer's start on the phone's millisecond clock. */
    val waited: Duration? = null,
) {
    private val waitLength: String
        get() = waited?.let { if (it.nano == 0) "=${it.seconds}s" else "=${it.toMillis()}ms" }.orEmpty()

    /**
     * The step as one word: `<tool>[=<seconds>s|=<millis>ms][:<typed>][><field>][+<verdict>][~<failure>[#<cause>][/<safety rule>[@<refused app>]]][!<rule>[/<argument>][@<step>]]`,
     * with `none` for a reply without a known tool.
     */
    val wire: String
        get() = (tool ?: NO_TOOL) + waitLength + typed?.let { ":${it.wire}" }.orEmpty() + fieldKind?.let { ">${it.wire}" }.orEmpty() +
            verdict?.let { "+${it.wire}" }.orEmpty() + failure?.let { "~${it.wire}" }.orEmpty() + cause?.let { "#$it" }.orEmpty() + refusedBy?.let { "/${it.wire}" }.orEmpty() +
            refusedApp?.let { "@$it" }.orEmpty() + fault?.let { "!${it.wire}" }.orEmpty()

    companion object {
        const val NO_TOOL = "none"

        /** The tools of the steps that the `finish` that ended a run cited, joined by commas (web research plan); `none` for a run without them. */
        fun cited(path: List<StepNote>): String = path.lastOrNull()?.takeIf { it.fault == null }?.cited.orEmpty().distinct().joinToString(",").ifEmpty { NO_TOOL }

        /** A run's [path] as one word, its steps in their order joined by commas; `none` for a run without a step. */
        fun wire(path: List<StepNote>): String = path.joinToString(",") { it.wire }.ifEmpty { NO_TOOL }

        /**
         * The apps in front along a run's [path] as one word (plan 8I's fix round, F6-d): `<step>:<package>` for the first step
         * with a known app in front and for each later step whose app in front differs from the last one named, joined by
         * commas, with the steps numbered from 1, so that a step that brought an app to the front is the one before the step
         * that names it; `none` for a run without a step or without a known app in front.
         */
        fun fronts(path: List<StepNote>): String {
            var last: String? = null
            return path.mapIndexedNotNull { index, step -> step.front?.takeIf { it != last }?.also { last = it }?.let { "${index + 1}:$it" } }
                .joinToString(",")
                .ifEmpty { NO_TOOL }
        }
    }
}

/** How a step's action failed (design D6 of sub-project 5): it failed, Kestrel refused it, or it failed its check. */
enum class StepFailure(val wire: String) {
    FAILED("failed"),
    REFUSED("refused"),
    CHECK_FAILED("check-failed"),
    ;

    internal companion object {
        /** The failure of a step whose action had [outcome]; null for an outcome that is no failure. */
        fun of(outcome: Outcome?): StepFailure? = when (outcome) {
            is Outcome.Failed -> FAILED
            is Outcome.Refused -> REFUSED
            is Outcome.CheckFailed -> CHECK_FAILED
            else -> null
        }
    }
}

/** The safety check's answer for a step's action when it did not let it run at once (design D13 of sub-project 5). */
enum class StepVerdict(val wire: String) { CONFIRM("confirm"), HAND_OVER("hand-over"), BLOCK("block") }

/**
 * Why a call was invalid (design D4 of sub-project 5; spec 11.7): the [rule] that it broke, the [argument] that it names,
 * and the [step] that it named when the rule refused that step, as a checklist item done by a step that did not act. The
 * argument is always one that the tool's schema has, or [OTHER_ARGUMENT] for one of the model's own, whose name is its text.
 */
data class CallFault(val rule: CallRule, val argument: String? = null, val step: Int? = null) {
    val wire: String get() = rule.wire + argument?.let { "/$it" }.orEmpty() + step?.let { "@$it" }.orEmpty()

    /** This fault, whose argument is one of [names], the argument names of its tool's schema, or else [OTHER_ARGUMENT]. */
    fun within(names: Set<String>): CallFault = if (argument == null || argument in names) this else copy(argument = OTHER_ARGUMENT)

    companion object {
        /** The fixed word for an argument that the tool's schema does not have. */
        const val OTHER_ARGUMENT = "other"
    }
}

/**
 * The rules whose break makes a reply of the model an invalid tool call, which the escalation counts (design D4 and D7 of
 * sub-project 5): the reply's own form (`ToolCalls`), the arguments' schema and limits (`ToolArguments`), the checklist's
 * rules (design 7.2 of sub-project 7) and the completion check (design D21).
 */
enum class CallRule(val wire: String) {
    // The reply's form.
    MALFORMED("malformed"),
    CUT("cut"),
    FILTERED("filtered"),
    NO_CALL("no-call"),
    BAD_JSON("bad-json"),
    ARGUMENTS_NOT_OBJECT("arguments-not-object"),
    UNKNOWN_TOOL("unknown-tool"),

    /** A tool of Kestrel's that the owner's settings turn off or that lacks its service, unlike one that the model made up (D55). */
    TOOL_OFF("tool-off"),
    NO_ACTION("no-action"),

    // The arguments.
    MISSING_ARGUMENT("missing-argument"),
    NOT_STRING("not-string"),
    EMPTY("empty"),
    TOO_LONG("too-long"),
    NOT_INTEGER("not-integer"),
    OUT_OF_RANGE("out-of-range"),
    NOT_BOOLEAN("not-boolean"),
    NOT_IN_LIST("not-in-list"),
    NOT_ARRAY("not-array"),
    NOT_OBJECT("not-object"),
    BAD_FORMAT("bad-format"),
    NO_SUCH_TARGET("no-such-target"),
    OCR_TARGET("ocr-target"),
    NOT_EDITABLE("not-editable"),
    NOT_SLIDER("not-slider"),
    TARGET_OR_STEP("target-or-step"),
    QUERY_OR_NAME("query-or-name"),
    DAY_ORDER("day-order"),
    DAYS_OR_DATE("days-or-date"),
    TOO_MANY_NOTES("too-many-notes"),
    TOO_MANY_MEMORIES("too-many-memories"),
    PLACEHOLDER_UNKNOWN("placeholder-unknown"),
    PLACEHOLDER_MISPLACED("placeholder-misplaced"),

    // The checklist's rules.
    CHECKLIST_SIZE("checklist-size"),
    CHECKLIST_NAMED_TWICE("checklist-named-twice"),
    CHECKLIST_UNKNOWN_ID("checklist-unknown-id"),
    CHECKLIST_OPEN_LIMIT("checklist-open-limit"),
    CHECKLIST_DOING("checklist-doing"),
    CHECKLIST_NO_IDS("checklist-no-ids"),
    CHECKLIST_DONE_TEXT("checklist-done-text"),
    CHECKLIST_DONE_STEP("checklist-done-step"),
    CHECKLIST_DONE_EARLY("checklist-done-early"),
    CHECKLIST_DONE_NO_STEP("checklist-done-no-step"),
    CHECKLIST_NO_WHY("checklist-no-why"),
    CHECKLIST_ANSWER("checklist-answer"),

    // The completion check of `finish`.
    FINISH_OPEN_ITEMS("finish-open-items"),
    FINISH_NO_EVIDENCE("finish-no-evidence"),
    FINISH_STEP("finish-step"),
    FINISH_RECORD("finish-record"),
    FINISH_UNOBSERVED("finish-unobserved"),
    FINISH_GONE("finish-gone"),
    FINISH_STATE_UNSAID("finish-state-unsaid"),
    FINISH_STATE("finish-state"),
    FINISH_PERCENT_UNSAID("finish-percent-unsaid"),
    FINISH_PERCENT("finish-percent"),
    FINISH_NOT_SENT("finish-not-sent"),
    FINISH_NOT_SHARED("finish-not-shared"),
}
