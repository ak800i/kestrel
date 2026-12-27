package dev.kestrel.app.goal

import dev.kestrel.agent.EndReason
import dev.kestrel.conversation.machine.ConversationEffect
import dev.kestrel.conversation.machine.ConversationState
import dev.kestrel.conversation.machine.MachineStep
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.TaskOutcome

/**
 * The notification of a task's outcome (spec 14.6): its [title] is the outcome, "Done", "Not verified", "Stopped" or "Couldn't
 * do it", and its tap opens [conversation], where the answer is. It never holds the answer, because the owner may let Android
 * show whole notifications on the lock screen.
 */
internal data class OutcomeNotice(val conversation: ConversationId, val title: String) {
    override fun toString(): String = "OutcomeNotice(title=$title)"
}

/**
 * When a task's end is worth a notification: when it left an answer and Kestrel's screen is not in front ([screenInFront]), so
 * that the owner finds the outcome after the bar let it go or while he looked elsewhere, and not after his own stop, which he
 * knows of.
 */
internal object OutcomeNotices {
    fun of(before: ConversationState, step: MachineStep, screenInFront: Boolean): OutcomeNotice? {
        val goal = before.goal ?: return null
        val end = step.effects.filterIsInstance<ConversationEffect.EndRecord>().firstOrNull { it.record == goal.record } ?: return null
        if (screenInFront || end.end == EndReason.CANCELLED || end.answer.isNullOrBlank()) return null
        return OutcomeNotice(end.conversation, GoalTexts.outcome(TaskOutcome.of(end.end)))
    }
}

/**
 * The one notification of the newest outcome: it goes once Kestrel's screen comes to the front, and with its conversation when
 * the owner deletes that. The notification carries its own conversation, so that its tap finds it also after Kestrel's
 * process ended.
 */
internal class OutcomeBoard(private val post: (OutcomeNotice) -> Unit, private val clear: () -> Unit) {
    private var inFront = false

    // The conversation of the notification that this process posted last, until it went.
    private var newest: ConversationId? = null

    @Synchronized
    fun screenInFront(front: Boolean) {
        inFront = front
        if (front) cleared()
    }

    @Synchronized
    fun stepped(before: ConversationState, step: MachineStep) {
        val notice = OutcomeNotices.of(before, step, inFront) ?: return
        newest = notice.conversation
        post(notice)
    }

    /**
     * The owner deleted conversation [id], or every past one (null). A notification that an earlier process posted names a
     * conversation that this process does not know, so it goes with any deletion.
     */
    @Synchronized
    fun deleted(id: ConversationId? = null) {
        if (id == null || newest == null || newest == id) cleared()
    }

    private fun cleared() {
        newest = null
        clear()
    }
}
