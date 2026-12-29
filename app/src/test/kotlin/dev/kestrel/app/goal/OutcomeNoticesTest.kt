package dev.kestrel.app.goal

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.agent.EndReason
import dev.kestrel.app.conversation.screen.ConversationActivity
import dev.kestrel.conversation.machine.ConversationEffect
import dev.kestrel.conversation.machine.ConversationState
import dev.kestrel.conversation.machine.MachineStep
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.model.GoalState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** When a task's end gets a notification, and what it says (spec 14.6). */
@RunWith(RobolectricTestRunner::class)
class OutcomeNoticesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val id = ConversationId("0123456789abcdef0123456789abcdef")
    private val working = ConversationState(id = id, goal = GoalState(record = 2, phase = GoalPhase.ACTING, changedAtWall = 0))

    private fun ended(end: EndReason, answer: String?, record: Int = 2) =
        MachineStep(ConversationState(id = id), listOf(ConversationEffect.EndRecord(id, record, end, answer)))

    private fun notice(end: EndReason, answer: String?, inFront: Boolean = false) = OutcomeNotices.of(working, ended(end, answer), inFront)

    @Test
    fun aTaskThatEndsWhileKestrelsScreenIsAwayLeavesItsOutcome() {
        assertEquals(OutcomeNotice(id, "Done and checked"), notice(EndReason.FINISHED, "Set the alarm for 7.30. It rings on weekdays."))
    }

    @Test
    fun anUnverifiedResultIsNeverCalledDone() {
        assertEquals("Probably done, not checked", notice(EndReason.UNVERIFIED, "I think it's done, but I couldn't check it.")!!.title)
        assertEquals("Couldn't do it", notice(EndReason.STUCK, "I stopped because I wasn't getting anywhere.")!!.title)
        assertEquals("Stopped", notice(EndReason.PAUSED_TOO_LONG, "I stopped the task because it was paused for a long time.")!!.title)
    }

    // The owner may let Android show whole notifications on the lock screen, so the answer is in none of them.
    @Test
    fun theNotificationSaysThatThereIsAnAnswerAndNeverTheAnswer() {
        val notification = GoalNotification.outcome(context, notice(EndReason.FINISHED, "Ana wrote that she is late.")!!)
        val texts = notification.extras.keySet().mapNotNull { notification.extras.getCharSequence(it)?.toString() }

        assertEquals(setOf("Done and checked", "Kestrel finished: tap to see the answer"), texts.toSet())
        assertEquals("Kestrel finished a task", notification.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE))
    }

    // The tap can come after Kestrel's process ended, so the notification itself names its conversation, by its random id.
    @Test
    fun eachNotificationsTapNamesItsOwnConversation() {
        val other = ConversationId("fedcba9876543210fedcba9876543210")
        val taps = listOf(id, other).map { GoalNotification.outcome(context, OutcomeNotice(it, "Done")).contentIntent }

        assertEquals(listOf(id, other), taps.map { ConversationActivity.outcomeOf(shadowOf(it).savedIntent) })
        assertNull(ConversationActivity.outcomeOf(Intent(Intent.ACTION_VIEW, Uri.parse("kestrel-outcome:${id.value}"))))
        assertNull(ConversationActivity.outcomeOf(shadowOf(taps[0]).savedIntent.setData(Uri.parse("kestrel-outcome:me"))))
    }

    @Test
    fun theNotificationGoesWithHisLook() {
        val shown = mutableListOf<String>()
        val board = OutcomeBoard({ shown += it.title }, { shown += "cleared" })
        board.stepped(working, ended(EndReason.FINISHED, "Done."))
        board.screenInFront(true)
        board.stepped(working, ended(EndReason.FINISHED, "Done."))
        assertEquals(listOf("Done and checked", "cleared"), shown)
    }

    // The owner deletes the history by voice or on a page while Kestrel's conversation screen is not in front.
    @Test
    fun theNotificationGoesWithItsDeletedConversation() {
        val other = ConversationId("fedcba9876543210fedcba9876543210")
        val shown = mutableListOf<String>()
        val board = OutcomeBoard({ shown += it.title }, { shown += "cleared" })
        // One that an earlier process posted names a conversation that this one does not know, so any deletion takes it.
        board.deleted(other)
        board.stepped(working, ended(EndReason.FINISHED, "Done."))
        board.deleted(other)
        assertEquals(listOf("cleared", "Done and checked"), shown)

        board.deleted(id)
        board.stepped(working, ended(EndReason.FINISHED, "Done."))
        board.deleted()
        assertEquals(listOf("cleared", "Done and checked", "cleared", "Done and checked", "cleared"), shown)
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
