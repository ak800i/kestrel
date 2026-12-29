package dev.kestrel.conversation.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.ThinkingKind
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.testing.MemoryTranscript
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.profiles.ModelRole
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** The transcript's store over its port (spec 22.2.3; plan 8A). */
class TranscriptStoreTest {
    private val a = ConversationId("0123456789abcdef0123456789abcdef")
    private val b = ConversationId("fedcba9876543210fedcba9876543210")
    private val archive = MemoryTranscript { setOf(a.value, b.value) }
    private val store = TranscriptStore(archive)

    private fun line(conversation: ConversationId, text: String) = PendingEvent(conversation, 1, TranscriptEvent.KestrelLine(KestrelLineKind.SAID, text), atWall = 7)

    // Spec 22.2.2 and 22.2.4: one sequence per conversation, read in pages of 100 by seq.
    @Test
    fun appendNumbersTheEventsOfEachConversationAndPagesReadThemInOrder() = runTest {
        val numbers = store.append(a, (1..150).map { line(a, "Line $it") })

        assertEquals((1L..150L).toList(), numbers)
        assertEquals(listOf(1L), store.append(b, listOf(line(b, "Other"))))
        val first = store.page(a)
        val second = store.page(a, afterSeq = first.last().seq)
        assertEquals(100, first.size)
        assertEquals((101L..150L).toList(), second.map { it.seq })
        assertEquals("Line 101", second.first().summary!!.text)
        assertEquals(EventKind.KESTREL_LINE, second.first().kind)
        assertEquals(7L, second.first().atWall)
        assertEquals(listOf(TranscriptStore.CONVERSATION_DETAILS_BYTES), archive.limits.distinct())
    }

    // Spec 22.2.3: each event goes to the table with a random 128-bit id of its own and its plain columns, and a page gives
    // them back as the store took them.
    @Test
    fun eachEventGoesToTheTableWithARandomIdAndItsPlainColumns() = runTest {
        val run = "fedcba9876543210fedcba9876543210"
        val started = PendingEvent(a, 2, TranscriptEvent.Run(TurnEvent.RunStarted(run, RunKind.AGENT, RunCause.COMMAND, "copilot", "light", "versatile")), atWall = 9)
        store.append(a, listOf(line(a, "Said"), started))

        val rows = archive.of(a.value)
        assertTrue(rows.all { it.id.matches(Regex("[0-9a-f]{32}")) })
        assertEquals(2, rows.map { it.id }.distinct().size)
        val read = store.page(a)
        assertEquals(rows.map { it.id }, read.map { it.id })
        assertEquals(listOf(1, 2), read.map { it.command })
        assertEquals(listOf(null, run), read.map { it.runId })
        assertEquals(listOf(EventKind.KESTREL_LINE, EventKind.RUN_STARTED), read.map { it.kind })
        assertEquals(listOf("kestrel-line", "run-started"), rows.map { it.kind })
        assertEquals(listOf(7L, 9L), read.map { it.atWall })
    }

    // Spec 22.2.3: an event read whole, one whose details the bound removed, one that cannot be read, and one that is gone.
    @Test
    fun detailsReadTheWholeEventOrSayWhyNot() = runTest {
        val owner = PendingEvent(a, 1, TranscriptEvent.OwnerLine(OwnerLineKind.REQUEST, "Read my latest SMS", InputChannel.TEXT), atWall = 7)
        store.append(a, listOf(owner, line(a, "Removed"), line(a, "Damaged")))
        archive.of(a.value)[1].details = null
        archive.unreadable += archive.of(a.value)[2].id

        val read = store.details(a, 1) as EventDetails.Readable
        assertEquals(owner.event, read.event)
        assertEquals(EventDetails.Removed, store.details(a, 2))
        assertTrue(store.page(a)[1].removed)
        assertEquals(EventDetails.Unreadable, store.details(a, 3))
        assertEquals(null, store.page(a)[2].summary)
        assertEquals(EventDetails.Gone, store.details(a, 4))
    }

    // Spec 22.2.4; plan 8B: the screen opens at the newest events and reads the page before them as the owner scrolls up.
    @Test
    fun beforeReadsTheNewestPageBeforeANumberInOrder() = runTest {
        store.append(a, (1..150).map { line(a, "Line $it") })

        val newest = store.before(a, beforeSeq = Long.MAX_VALUE)
        val older = store.before(a, beforeSeq = newest.first().seq)

        assertEquals((51L..150L).toList(), newest.map { it.seq })
        assertEquals((1L..50L).toList(), older.map { it.seq })
        assertEquals("Line 50", older.last().summary!!.text)
        assertTrue(store.before(a, beforeSeq = 1).isEmpty())
    }

    // Plan 8B: a turn's footer and the conversation's total read the runs' starts and ends alone.
    @Test
    fun runsReadOnlyTheStartsAndEndsOfTheRuns() = runTest {
        val run = "fedcba9876543210fedcba9876543210"
        val started = TranscriptEvent.Run(TurnEvent.RunStarted(run, RunKind.AGENT, RunCause.COMMAND, "copilot", "light", "versatile"))
        val ended = TranscriptEvent.Run(TurnEvent.RunEnded(run, EndReason.FINISHED, false, 1, 1, 2_000, 2_500, 0.3, TokenUsage.NONE))
        store.append(a, listOf(line(a, "Said"), PendingEvent(a, 1, started, 8), line(a, "Again"), PendingEvent(a, 1, ended, 9)))

        assertEquals(listOf(EventKind.RUN_STARTED to 2L, EventKind.RUN_ENDED to 4L), store.runs(a).map { it.kind to it.seq })
        assertTrue(store.runs(b).isEmpty())
    }

    // Spec 22.2.4: a page of a long task knows where its steps stand from every line and run of the conversation, without them.
    @Test
    fun theOutlineReadsTheLinesAndTheRunsWithoutTheSteps() = runTest {
        val run = "fedcba9876543210fedcba9876543210"
        val started = TranscriptEvent.Run(TurnEvent.RunStarted(run, RunKind.AGENT, RunCause.COMMAND, "copilot", "light", "versatile"))
        val step = TranscriptEvent.Run(TurnEvent.ResultSent(run, "call-1", 1, 1, "tap", CallStatus.DONE, "Result (step 1): tapped.", null, false, 100))
        store.append(a, listOf(line(a, "Asked"), PendingEvent(a, 1, started, 8), PendingEvent(a, 1, step, 8), line(a, "Said")))

        assertEquals(listOf(1L, 2L, 4L), store.outline(a).map { it.seq })
        assertEquals("Said", store.outline(a).last().summary!!.text)
    }

    // Spec 22.2.4: the open command's newest events come from memory as they arrive: each append gives its summaries with
    // their numbers, every field as a page would read it; an append that stored nothing gives nothing.
    @Test
    fun anAppendGivesItsStoredSummariesFromMemory() = runTest {
        val seen = mutableListOf<StoredEvents>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { store.appended.toList(seen) }
        val gone = ConversationId("00000000000000000000000000000000")
        val run = "fedcba9876543210fedcba9876543210"
        val started = PendingEvent(a, 3, TranscriptEvent.Run(TurnEvent.RunStarted(run, RunKind.AGENT, RunCause.COMMAND, "copilot", "light", "versatile")), atWall = 11)

        store.append(a, listOf(line(a, "First"), started))
        store.append(gone, listOf(line(gone, "Too late")))

        val given = seen.single()
        val read = store.page(a)
        assertEquals(a, given.conversation)
        assertEquals(read.map(::fields), given.events.map(::fields))
        assertEquals(listOf(1 to null, 3 to run), given.events.map { it.command to it.runId })
    }

    // Every field of a summary, for a comparison of two reads.
    private fun fields(event: EventSummary) = listOf(event.id, event.seq, event.command, event.runId, event.kind, event.atWall, event.summary, event.removed)

    // Plan 8B: a run that the end of an earlier process cut gets an interrupted end with the totals that its events know,
    // after the conversation's newest event; a run that ended, and a run that this process still runs, keep theirs.
    @Test
    fun closeUnfinishedEndsTheCutRunsWithTheirKnownTotalsAndLeavesTheOthers() = runTest {
        fun run(run: String, event: TurnEvent, at: Long) = PendingEvent(a, 2, TranscriptEvent.Run(event), at)
        val response = TurnEvent.ResponseReceived(
            "cut", 1, 1_500, null, ThinkingKind.NONE, null, emptyList(), null, StopReason.TOOL_CALL,
            TokenUsage(100, 20, 10, 0, 0, estimated = false), credits = 0.4, usd = 0.0, costEstimated = false, hidden = false,
        )
        val result = TurnEvent.ResultSent("cut", "c1", 1, 1, "tap", CallStatus.DONE, "Result (step 1): tapped.", null, false, 500)
        store.append(
            a,
            listOf(
                run("cut", TurnEvent.RunStarted("cut", RunKind.AGENT, RunCause.COMMAND, "copilot", "light", "versatile"), 1_000),
                run("cut", TurnEvent.RequestSent("cut", 1, 1, ModelRole.LIGHTWEIGHT, "light", name = "GPT-6 Luna"), 1_100),
                run("cut", response, 2_600),
                run("cut", result, 3_100),
                run("cut", TurnEvent.RequestSent("cut", 2, 2, ModelRole.LIGHTWEIGHT, "light", name = "GPT-6 Luna"), 3_200),
                run("done", TurnEvent.RunStarted("done", RunKind.AGENT, RunCause.COMMAND, "copilot", "light", "versatile"), 4_000),
                run("done", TurnEvent.RunEnded("done", EndReason.FINISHED, false, 0, 0, 0, 0, 0.0, TokenUsage.NONE), 4_100),
                run("live", TurnEvent.RunStarted("live", RunKind.AGENT, RunCause.RESUME_RESTART, "copilot", "light", "versatile"), 5_000),
                line(a, "Said"),
            ),
        )

        assertEquals(1, store.closeUnfinished(a, running = setOf("live"), atWall = 9_000))

        val end = store.page(a).last()
        assertEquals(10L, end.seq)
        assertEquals("cut" to 2, end.runId to end.command)
        assertEquals(9_000L, end.atWall)
        val ended = ((store.details(a, end.seq) as EventDetails.Readable).event as TranscriptEvent.Run).event as TurnEvent.RunEnded
        assertEquals(
            TurnEvent.RunEnded("cut", EndReason.INTERRUPTED, false, 2, 1, 2_000, 2_200, 0.4, TokenUsage(100, 20, 10, 0, 0, estimated = false), listOf("GPT-6 Luna")),
            ended,
        )
        assertEquals(0, store.closeUnfinished(a, running = setOf("live"), atWall = 9_500))
    }

    // Plan 8A: an append that fails reaches its caller, the engine's queue, which tries its events again; it numbered
    // nothing, so the next append starts the sequence.
    @Test
    fun aFailedAppendReachesItsCallerAndLeavesNothingToRead() = runTest {
        archive.failingAppends = 1

        val failure = runCatching { store.append(a, listOf(line(a, "Kept back"), line(a, "Too"))) }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertTrue(store.page(a).isEmpty())
        assertEquals(listOf(1L), store.append(a, listOf(line(a, "Again"))))
    }

    // Spec 22.2.3: the events of a conversation that a deletion took are left out, and the append says so; one append
    // stores the events of one conversation, so that one conversation's failure never costs another's events.
    @Test
    fun anAppendOfAConversationThatIsGoneStoresNothingAndAnAppendHoldsOneConversation() = runTest {
        val gone = ConversationId("00000000000000000000000000000000")

        assertNull(store.append(gone, listOf(line(gone, "Too late"))))
        assertTrue(archive.of(gone.value).isEmpty())
        assertTrue(runCatching { store.append(a, listOf(line(a, "Mine"), line(b, "Other"))) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(archive.appends.none { it == a.value })
    }
}
