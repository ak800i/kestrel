package dev.kestrel.app.conversation.screen

import dev.kestrel.app.goal.GoalTexts
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.engine.ConversationView
import dev.kestrel.conversation.model.GoalHold
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.model.TaskOutcome

/**
 * How one of the owner's tasks stands (spec 22.2.1), the one state that the screen says of it, on the line of its last
 * steps, right above what came of it. A reply that needed no work, such as to "remember that …", is [ANSWERED].
 */
internal enum class TaskState {
    WORKING,
    WAITING_FOR_YOU,
    PAUSED,
    DONE,
    NOT_CHECKED,
    STOPPED,
    COULD_NOT,
    ANSWERED,
    ;

    val words: String get() = when (this) {
        WORKING -> "Working"
        WAITING_FOR_YOU -> "Waiting for you"
        PAUSED -> "Paused"
        DONE -> GoalTexts.outcome(TaskOutcome.DONE)
        NOT_CHECKED -> GoalTexts.outcome(TaskOutcome.NOT_VERIFIED)
        STOPPED -> GoalTexts.outcome(TaskOutcome.STOPPED)
        COULD_NOT -> GoalTexts.outcome(TaskOutcome.COULD_NOT)
        ANSWERED -> "Answered"
    }

    companion object {
        fun of(outcome: TaskOutcome): TaskState = when (outcome) {
            TaskOutcome.DONE -> DONE
            TaskOutcome.NOT_VERIFIED -> NOT_CHECKED
            TaskOutcome.STOPPED -> STOPPED
            TaskOutcome.COULD_NOT -> COULD_NOT
        }

        fun of(phase: GoalPhase): TaskState = when (phase) {
            GoalPhase.ACTING, GoalPhase.WAITING -> WORKING
            GoalPhase.ASKING, GoalPhase.HANDED_OVER -> WAITING_FOR_YOU
            GoalPhase.PAUSED, GoalPhase.PAUSED_AT_LIMIT, GoalPhase.INTERRUPTED -> PAUSED
        }
    }
}

/** The conversation's open task: its [record]'s number and how it stands. */
internal data class OpenTask(val record: Int, val state: TaskState) {
    companion object {
        fun of(view: ConversationView): OpenTask? {
            val phase = view.goal ?: return null
            return view.goalRecord?.let { OpenTask(it, TaskState.of(phase)) }
        }
    }
}

/** What the screen says of the open task beside its buttons (spec 22.2.1). */
internal object TaskWords {
    const val NEXT_STEP = "Thinking about the next step"
    const val GOES_ON_AFTER_ANSWER = "Goes on when you answer"
    const val GOES_ON_AFTER_CONFIRM = "Goes on when you confirm"
    const val GOES_ON_AFTER_STEP = "Goes on after your step in the app"

    /** What the open task does now, or what it waits for. */
    fun now(view: ConversationView): String = when {
        view.waitsBehindCommand -> GoalTexts.BEHIND_COMMAND
        view.asking == QuestionKind.CONFIRM -> GOES_ON_AFTER_CONFIRM
        view.goal == GoalPhase.ASKING -> GOES_ON_AFTER_ANSWER
        view.goal == GoalPhase.HANDED_OVER -> GOES_ON_AFTER_STEP
        else -> "Now: ${view.doing ?: NEXT_STEP}"
    }

    /** What the task waits for, over Stop and Continue, whose Continue ends the wait early. */
    fun waiting(view: ConversationView): String = "${view.waiting.orEmpty()}. Continue goes on now."

    /** Why the task is paused, in words that the owner can check against what he did. */
    fun paused(hold: GoalHold?): String = when (hold) {
        GoalHold.TOUCH -> "Paused because you touched the screen."
        GoalHold.SCREEN_LOST -> "Paused because Kestrel could no longer watch that page. Return to the page before continuing."
        GoalHold.KESTREL_SCREEN -> "Paused because Kestrel can't work while its own screen is open. Continue brings the app back."
        GoalHold.LOCK -> "Paused because the phone was locked."
        GoalHold.INCOMING_CALL, GoalHold.OUTGOING_CALL -> "Paused because of a phone call."
        GoalHold.LIMIT -> "Paused because the task reached its limit."
        GoalHold.RESTART -> "Paused because Kestrel was restarted."
        GoalHold.BACKGROUND_REFUSED -> "Paused because Android didn't let Kestrel work in the background."
        null -> "Paused."
    }
}
