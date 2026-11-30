package dev.kestrel.conversation.transcript

import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.testing.MemoryTranscript
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The transcript's store over its port (spec 22.2.3; plan 8A). */
class TranscriptStoreTest {
    private val a = ConversationId("0123456789abcdef0123456789abcdef")
    private val b = ConversationId("fedcba9876543210fedcba9876543210")
    private val conversations = mutableSetOf(a.value, b.value)
    private val archive = MemoryTranscript { conversations }
    private val store = TranscriptStore(archive)

    private fun line(conversation: ConversationId, text: String) = PendingEvent(conversation, 1, TranscriptEvent.KestrelLine(KestrelLineKind.SAID, text), atWall = 7)

    // Spec 22.2.2 and 22.2.4: one sequence per conversation, read in pages of 100 by seq.
    @Test
    fun appendNumbersTheEventsOfEachConversationAndPagesReadThemInOrder() = runTest {
        val numbers = store.append((1..150).map { line(a, "Line $it") } + line(b, "Other"))

        assertEquals((1L..150L).toList() + 1L, numbers)
        val first = store.page(a)
        val second = store.page(a, afterSeq = first.last().seq)
        assertEquals(100, first.size)
        assertEquals((101L..150L).toList(), second.map { it.seq })
        assertEquals("Line 101", second.first().summary!!.text)
        assertEquals(EventKind.KESTREL_LINE, second.first().kind)
        assertEquals(7L, second.first().atWall)
        assertEquals(listOf(TranscriptStore.CONVERSATION_DETAILS_BYTES), archive.limits.distinct())
    }

    // Spec 22.2.2: the sequence goes on across a restart, from the table.
    @Test
    fun aStoreOfTheNextProcessGoesOnWithTheSequence() = runTest {
        store.append(listOf(line(a, "First"), line(a, "Second")))

        assertEquals(listOf(3L), TranscriptStore(archive).append(listOf(line(a, "Third"))))
        assertEquals(listOf("First", "Second", "Third"), store.page(a).map { it.summary!!.text })
    }

    // Spec 22.2.3: an event read whole, one whose details the bound removed, one that cannot be read, and one that is gone.
    @Test
    fun detailsReadTheWholeEventOrSayWhyNot() = runTest {
        val owner = PendingEvent(a, 1, TranscriptEvent.OwnerLine(OwnerLineKind.REQUEST, "Read my latest SMS", InputChannel.TEXT), atWall = 7)
        store.append(listOf(owner, line(a, "Removed"), line(a, "Damaged")))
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

    // Plan 8A: the table's key refuses an event of a conversation that does not exist, and the whole batch with it.
    @Test
    fun anEventOfAConversationThatDoesNotExistIsRefusedWithItsBatch() = runTest {
        conversations -= b.value

        val failure = runCatching { store.append(listOf(line(a, "Kept back"), line(b, "Gone"))) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(store.page(a).isEmpty())
    }
}
