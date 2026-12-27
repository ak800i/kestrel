package dev.kestrel.app.goal

import dev.kestrel.agent.EndReason
import dev.kestrel.conversation.machine.ConversationEffect
import dev.kestrel.conversation.machine.ConversationState
import dev.kestrel.conversation.machine.MachineStep
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.model.GoalState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** When a task's end gets a notification, and what it says (spec 14.6). */
class OutcomeNoticesTest {
    private val id = ConversationId("0123456789abcdef0123456789abcdef")
    private val working = ConversationState(id = id, goal = GoalState(record = 2, phase = GoalPhase.ACTING, changedAtWall = 0))

    private fun ended(end: EndReason, answer: String?, record: Int = 2) =
        MachineStep(ConversationState(id = id), listOf(ConversationEffect.EndRecord(id, record, end, answer)))

    private fun notice(end: EndReason, answer: String?, inFront: Boolean = false) = OutcomeNotices.of(working, ended(end, answer), inFront)

    @Test
    fun aTaskThatEndsWhileKestrelsScreenIsAwayLeavesItsOutcome() {
        val done = notice(EndReason.FINISHED, "Set the alarm for 7.30. It rings on weekdays.")!!
        assertEquals("Done", done.title)
        assertEquals("Set the alarm for 7.30.", done.text)
        assertEquals("Set the alarm for 7.30. It rings on weekdays.", done.whole)
        assertEquals(id, done.conversation)
        assertFalse("alarm" in done.toString())
    }

    @Test
    fun anUnverifiedResultIsNeverCalledDone() {
        assertEquals("Not verified", notice(EndReason.UNVERIFIED, "I think it's done, but I couldn't check it.")!!.title)
        assertEquals("Couldn't do it", notice(EndReason.STUCK, "I stopped because I wasn't getting anywhere.")!!.title)
        assertEquals("Stopped", notice(EndReason.PAUSED_TOO_LONG, "I stopped the task because it was paused for a long time.")!!.title)
    }

    @Test
    fun theNotificationGoesWithHisLookAndItsTapFindsItsConversationOnce() {
        val shown = mutableListOf<String>()
        val board = OutcomeBoard({ shown += it.title }, { shown += "cleared" })
        board.stepped(working, ended(EndReason.FINISHED, "Done."))
        assertEquals(id, board.take())
        assertNull(board.take())

        board.stepped(working, ended(EndReason.FINISHED, "Done."))
        board.screenInFront(true)
        assertNull(board.take())
        board.stepped(working, ended(EndReason.FINISHED, "Done."))
        assertEquals(listOf("Done", "Done", "cleared"), shown)
    }

    @Test
    fun nothingShowsWhileHeLooksAfterHisOwnStopOrForAnotherRequest() {
        assertNull(notice(EndReason.FINISHED, "Done.", inFront = true))
        assertNull(notice(EndReason.CANCELLED, "Cancelled."))
        assertNull(notice(EndReason.FINISHED, null))
        // Kestrel's own request, such as "remember", ends its own record and is no task.
        assertNull(OutcomeNotices.of(working.copy(goal = null), ended(EndReason.FINISHED, "I'll remember that."), screenInFront = false))
        assertNull(OutcomeNotices.of(working, ended(EndReason.FINISHED, "Done.", record = 1), screenInFront = false))
    }
}
