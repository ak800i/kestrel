package dev.kestrel.app.goal

import dev.kestrel.conversation.model.TaskOutcome

/**
 * The goal notification's own words (design 10.6 of sub-project 7; main spec, section 15), in English and built by code.
 * A held goal's question and how to go on are the conversation's (`ConversationTexts`).
 */
internal object GoalTexts {
    /** The notification channel's name in Android's settings. */
    const val CHANNEL = "Tasks"
    const val WORKING = "Kestrel is working"

    /**
     * In place of the current item while the goal's round waits behind the owner's instant command, whose own text the bar
     * shows then (plan 7E).
     */
    const val BEHIND_COMMAND = "Waiting for your command to finish"

    /** After the goal's end, while its final reply is spoken or shown, or waits for the owner's return (design 6.4). */
    const val FINISHED = "Kestrel finished the task"

    /** The lock screen's version: the current checklist item may hold names. */
    const val PUBLIC = "Kestrel is working on a task"

    /** The outcome notification's words, below the outcome's label: the answer is only inside Kestrel. */
    const val OUTCOME = "Kestrel finished: tap to see the answer"

    /** The lock screen's version of a task's outcome, for an owner who hides what notifications say. */
    const val PUBLIC_OUTCOME = "Kestrel finished a task"

    /**
     * The outcome's label, on its notification and under the owner's words in the transcript: whether the task is done and
     * whether Kestrel checked it, so that a result that it could not check never reads as done.
     */
    fun outcome(outcome: TaskOutcome): String = when (outcome) {
        TaskOutcome.DONE -> "Done and checked"
        TaskOutcome.NOT_VERIFIED -> "Probably done, not checked"
        TaskOutcome.STOPPED -> "Stopped"
        TaskOutcome.COULD_NOT -> "Couldn't do it"
    }

    const val STOP = "Stop"
    const val OPEN = "Open"
    const val CONTINUE = "Continue"
    const val GO_ON = "Go on now"
    const val CANCEL = "Cancel"
}
