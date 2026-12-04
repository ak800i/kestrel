package dev.kestrel.app.debug

import dev.kestrel.conversation.machine.ConversationEffect
import dev.kestrel.conversation.machine.ConversationEvent
import dev.kestrel.conversation.machine.ConversationState
import dev.kestrel.conversation.machine.MachineStep
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.conversation.model.OwnerInput
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.TurnSummary
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The run's ledger (plan 8F's fix 91): requests-check counts the conversations that the run's work reached since its
 * begin, by the run's own record and not by the hooks' marks, so that an act of the owner's in one of them makes the run
 * count as having sent requests rather than dropping the conversation, an earlier run's conversations do not count, and
 * one that cannot be read counts as one that sent.
 */
class RunLedgerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val tags = CommandTags()
    private var steps: StepWatcher? = null
    private var input = 0L
    private var command = 0

    @After
    fun clearTheMarks() = HookConversations.reset()

    private fun start() = HookConversations.watch(folder.root, tags) { steps = it }

    // A hook's input whose work opens [id] after [before].
    private fun hooksOpen(id: ConversationId, before: ConversationId? = null) {
        val hooks = OwnerInput(++input, InputChannel.TEXT, InputIntent.Command("set a timer"), 0)
        tags.untagged(hooks)
        command++
        checkNotNull(steps)(
            ConversationEvent.Input(hooks), ConversationState(id = before),
            MachineStep(ConversationState(id = id), listOf(ConversationEffect.StartGoal(command, 1, hooks, "set a timer"))),
        )
    }

    // An act of the owner's, his command, in [id].
    private fun ownerActs(id: ConversationId) {
        val owners = OwnerInput(++input, InputChannel.VOICE, InputIntent.Command("and the prices"), 0)
        val open = ConversationState(id = id)
        command++
        checkNotNull(steps)(ConversationEvent.Input(owners), open, MachineStep(open, listOf(ConversationEffect.StartGoal(command, 2, owners, "and the prices"))))
    }

    private fun check(transcripts: Map<ConversationId, List<EventSummary>>): String =
        runBlocking { ConversationHookAnswers.requests(RunLedger.reads { transcripts[it] ?: throw IllegalStateException("gone") }) }

    @Test
    fun aRunWhoseConversationWithRequestsTheOwnerReachedCountsItAndItsRequests() {
        start()
        RunLedger.begin()
        hooksOpen(ASKING)
        ownerActs(ASKING)
        // A restart of Kestrel within the run keeps its ledger.
        HookConversations.reset()
        start()
        hooksOpen(REPLAYING, before = ASKING)

        assertEquals(listOf(REPLAYING), HookConversations.all())
        assertEquals("conversations=2 requests=2 withoutRuns=0 owner=1 unreadable=0", check(mapOf(ASKING to ASKED, REPLAYING to REPLAYED)))
    }

    @Test
    fun aRunWhoseOnlyConversationReplayedARoutineSentNoRequest() {
        start()
        assertEquals("ledger=none", check(emptyMap()))
        RunLedger.begin()
        hooksOpen(REPLAYING)

        assertEquals("conversations=1 requests=0 withoutRuns=0 owner=0 unreadable=0", check(mapOf(REPLAYING to REPLAYED)))
    }

    @Test
    fun anEarlierRunsMarkedConversationWithRequestsIsNotThisRuns() {
        start()
        RunLedger.begin()
        hooksOpen(ASKING)
        RunLedger.begin()
        hooksOpen(REPLAYING)

        assertEquals(listOf(ASKING, REPLAYING), HookConversations.all())
        assertEquals("conversations=1 requests=0 withoutRuns=0 owner=0 unreadable=0", check(mapOf(ASKING to ASKED, REPLAYING to REPLAYED)))
    }

    @Test
    fun aConversationOfTheRunThatCannotBeReadCountsAsUnreadable() {
        start()
        RunLedger.begin()
        hooksOpen(REPLAYING)

        assertEquals("conversations=1 requests=0 withoutRuns=0 owner=0 unreadable=1", check(emptyMap()))
    }

    private companion object {
        val ASKING = ConversationId("1".repeat(32))
        val REPLAYING = ConversationId("2".repeat(32))

        fun event(seq: Long, kind: EventKind) = EventSummary("e$seq", seq, 1, "run", kind, 0, TurnSummary(), removed = false)

        val ASKED = listOf(event(1, EventKind.RUN_STARTED), event(2, EventKind.REQUEST_SENT), event(3, EventKind.REQUEST_SENT), event(4, EventKind.RUN_ENDED))
        val REPLAYED = listOf(event(1, EventKind.RUN_STARTED), event(2, EventKind.RUN_ENDED))
    }
}
