package dev.kestrel.agent.memory

import dev.kestrel.agent.guidance.ReplayOutcome
import dev.kestrel.agent.loop.Outcome

/**
 * Why a routine's replay stopped at a step (spec 11.9 and 22.8.2; plan 8H, "Changes to the design" 9), by a fixed word
 * ([wire]). [ownStep] tells whether it is the routine's own failure, which counts towards turning it off: the screen
 * before or after the step not the recorded one, its element not on the screen, its arguments that do not fit the screen
 * or that the call's own form refused, a step that failed or failed its check, no app in front for a title slot, and a
 * screen's title that is not the one asked for. A tool that the owner's settings turn off, a request that the steps
 * do not carry out word for word ([RoutineRequest]), an element that is not unique on its screen, a switch whose state
 * the routine or the screen does not tell, a pause, words of the owner's that ended a wait, a safety rule's
 * refusal and a permission that Android refused are not the routine's. An end of the run (`Ended`) or a cancellation while a replay runs has no fault: it counts nothing.
 */
enum class ReplayFault(val wire: String, val ownStep: Boolean) {
    SCREEN_BEFORE("screen-before", true),
    NO_ELEMENT("no-element", true),
    ARGUMENTS("arguments", true),
    STEP_FAILED("step-failed", true),
    SCREEN_AFTER("screen-after", true),
    NO_APP("no-app", true),
    TITLE("title", true),
    TOOL_OFF("tool-off", false),
    OTHER_REQUEST("other-request", false),
    NOT_UNIQUE("not-unique", false),
    SWITCH_STATE("switch-state", false),
    PAUSED("paused", false),
    OWNER_SPOKE("owner-spoke", false),
    REFUSED("refused", false),
    PERMISSION("permission", false),
    ;

    companion object {
        /**
         * The fault of a replayed step that ended with [outcome], or null when the outcome is no failure: the one place
         * that classifies a step's outcome, so that a new [Outcome] does not compile until it is classified.
         */
        fun of(outcome: Outcome): ReplayFault? = when (outcome) {
            is Outcome.Failed, is Outcome.CheckFailed -> STEP_FAILED
            // A refusal without a rule is the call's own form (a swipe that cannot act there); one with a rule is safety's.
            is Outcome.Refused -> if (outcome.rule == null) ARGUMENTS else REFUSED
            Outcome.PermissionRefused -> PERMISSION
            is Outcome.AnotherScreen, Outcome.TargetChanged, Outcome.ChangedElsewhere, Outcome.NothingChanged, Outcome.Uncertain,
            is Outcome.SliderAt, is Outcome.DataOk, Outcome.DataEmpty, Outcome.Answered, Outcome.NoAnswer,
            -> null
        }
    }
}

/**
 * A routine's replay that stopped at its [step] of [total] (1-based) by [fault] (spec 11.9; plan 8H): [note] is the text
 * that the agent reads, `Routine "<name>" failed at step <n> of <m>: <what differed>.`, and [outcome] what it counts for
 * the routine. toString prints no note.
 */
class ReplayFailure(val step: Int, val total: Int, val fault: ReplayFault, val note: String) {
    val outcome: ReplayOutcome get() = if (fault.ownStep) ReplayOutcome.FailedAtOwnStep(step) else ReplayOutcome.NotCounted

    override fun toString(): String = "ReplayFailure(step=$step, total=$total, fault=${fault.wire}, note=${note.length} chars)"
}
