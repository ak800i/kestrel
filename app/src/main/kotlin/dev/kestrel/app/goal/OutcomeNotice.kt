package dev.kestrel.app.goal

import dev.kestrel.agent.EndReason
import dev.kestrel.app.conversation.markdown.MarkdownBlocks
import dev.kestrel.conversation.machine.ConversationEffect
import dev.kestrel.conversation.machine.ConversationState
import dev.kestrel.conversation.machine.MachineStep
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.TaskOutcome

/**
 * The notification of a task's outcome (spec 14.6): [title] is the outcome, "Done", "Not verified", "Stopped" or "Couldn't
 * do it", [text] the answer's first sentence and [whole] the whole answer. toString prints no words.
 */
internal data class OutcomeNotice(val conversation: ConversationId, val title: String, val text: String, val whole: String) {
    override fun toString(): String = "OutcomeNotice(title=$title, whole=${whole.length} chars)"
}

/**
 * When a task's end is worth a notification: when Kestrel's screen is not in front ([screenInFront]), so that the owner
 * finds the outcome after the bar let it go or while he looked elsewhere, and not after his own stop, which he knows of.
 */
internal object OutcomeNotices {
    fun of(before: ConversationState, step: MachineStep, screenInFront: Boolean): OutcomeNotice? {
        val goal = before.goal ?: return null
        val end = step.effects.filterIsInstance<ConversationEffect.EndRecord>().firstOrNull { it.record == goal.record } ?: return null
        val answer = end.answer?.let(MarkdownBlocks::plain)?.trim()
        if (screenInFront || end.end == EndReason.CANCELLED || answer.isNullOrEmpty()) return null
        return OutcomeNotice(end.conversation, GoalTexts.outcome(TaskOutcome.of(end.end)), answer.split(SENTENCE_END, limit = 2).first(), answer)
    }

    private val SENTENCE_END = Regex("""(?<=[.!?…])\s+|\n+""")
}

/**
 * The one notification of the newest outcome: it goes once Kestrel's screen comes to the front, and a tap on it finds its
 * conversation here ([take]), so that no intent carries it. An outcome that an earlier process left opens only the screen.
 */
internal class OutcomeBoard(private val post: (OutcomeNotice) -> Unit, private val clear: () -> Unit) {
    private var inFront = false
    private var newest: ConversationId? = null

    @Synchronized
    fun screenInFront(front: Boolean) {
        inFront = front
        if (!front) return
        newest = null
        clear()
    }

    @Synchronized
    fun stepped(before: ConversationState, step: MachineStep) {
        val notice = OutcomeNotices.of(before, step, inFront) ?: return
        newest = notice.conversation
        post(notice)
    }

    /** The conversation of the newest outcome, once. */
    @Synchronized
    fun take(): ConversationId? = newest.also { newest = null }
}
