package dev.kestrel.conversation.transcript

import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.testing.MemoryTranscript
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
