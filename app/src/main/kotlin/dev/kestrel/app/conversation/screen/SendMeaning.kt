package dev.kestrel.app.conversation.screen

import androidx.annotation.StringRes
import dev.kestrel.app.R
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.engine.ConversationView
import dev.kestrel.conversation.model.GoalPhase

/**
 * What the owner's next message does (design 6.4 of sub-project 7), which the screen says beside Send before he sends it
 * ([words]), with the field's own [hint]. It follows the conversation's rules: a message is steering while the task works,
 * the answer while a question waits, and a new task otherwise.
 */
internal enum class SendMeaning(@StringRes val words: Int, @StringRes val hint: Int) {
    NEW_TASK(R.string.conversation_sends_task, R.string.conversation_hint),
    NEW_CONVERSATION(R.string.conversation_sends_conversation, R.string.conversation_hint),
    ADDS(R.string.conversation_sends_addition, R.string.conversation_hint_add),
    ANSWERS(R.string.conversation_sends_answer, R.string.conversation_hint_answer),

    /** Only the card in the app answers a confirmation, so any words count as a no (design 10.3). */
    DECLINES(R.string.conversation_sends_no, R.string.conversation_hint_no),

    /** A paused or handed-over task takes no message until the owner goes on or stops it. */
    GOES_ON_FIRST(R.string.conversation_sends_nothing, R.string.conversation_hint_go_on),
    STEP_FIRST(R.string.conversation_sends_step_first, R.string.conversation_hint_step),
    CONTINUES(R.string.conversation_sends_continue, R.string.conversation_hint_continue),
    ;

    companion object {
        /** For [view], while the screen still shows a conversation that has [ended] or an open one. */
        fun of(view: ConversationView, ended: Boolean): SendMeaning {
            val asking = view.asking
            return when {
                asking == QuestionKind.CONFIRM -> DECLINES
                asking != null && asking != QuestionKind.CONTINUE_GOAL -> ANSWERS
                view.goalEnding != null -> NEW_TASK
                else -> when (view.goal) {
                    null -> if (ended) NEW_CONVERSATION else NEW_TASK
                    GoalPhase.ACTING, GoalPhase.ASKING, GoalPhase.WAITING -> ADDS
                    GoalPhase.HANDED_OVER -> STEP_FIRST
                    GoalPhase.PAUSED -> GOES_ON_FIRST
                    GoalPhase.PAUSED_AT_LIMIT, GoalPhase.INTERRUPTED -> CONTINUES
                }
            }
        }
    }
}
