package dev.kestrel.conversation.transcript

import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.testing.MemoryTranscript
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** The transcript's queue between the engine's loop, its writer and the store (spec 22.2; plan 8A). */
class TranscriptQueueTest {
    private val a = ConversationId("0123456789abcdef0123456789abcdef")
    private val b = ConversationId("fedcba9876543210fedcba9876543210")
    private val conversations = mutableSetOf(a.value, b.value)
    private val archive = MemoryTranscript { conversations }
    private val store = TranscriptStore(archive)
    private val reports = mutableListOf<Pair<String, Throwable>>()
    private val queue = TranscriptQueue(store) { what, error -> reports += what to error }

    private fun line(conversation: ConversationId, text: String) = PendingEvent(conversation, 1, TranscriptEvent.KestrelLine(KestrelLineKind.SAID, text), atWall = 7)

    private suspend fun texts(conversation: ConversationId) = store.page(conversation).map { it.summary!!.text }

    @Test
    fun theLoopTakesTheEventsThatCameSinceItsLastTakeInTheirOrder() {
        queue.add(line(a, "First"))
        queue.add(line(b, "Second"))

        assertEquals(listOf("First", "Second"), queue.take().map { (it.event as TranscriptEvent.KestrelLine).text })
        assertTrue(queue.take().isEmpty())
    }

    // Plan 8A: each conversation's events go in a transaction of their own, in their order, so that a conversation whose
    // appends fail never costs another's events.
    @Test
    fun eachConversationIsAppendedInATransactionOfItsOwnSoThatOnesFailureNeverCostsAnothers() = runTest {
        archive.failingConversations += a.value

        queue.write(listOf(line(a, "A1"), line(b, "B1"), line(a, "A2")))

        assertEquals(listOf(a.value, b.value), archive.appends)
        assertEquals(listOf("B1"), texts(b))
        assertTrue(texts(a).isEmpty())
        assertEquals(listOf("Storing the transcript"), reports.map { it.first })
        assertTrue(reports.single().second is IOException)
    }

    // Plan 8A: a failed append goes again with the next write, before the newer events of its conversation.
    @Test
    fun aFailedAppendGoesAgainWithTheNextWriteBeforeItsConversationsNewerEvents() = runTest {
        archive.failingAppends = 1

        queue.write(listOf(line(a, "1"), line(a, "2")))
        queue.write(listOf(line(a, "3")))

        assertEquals(listOf("1", "2", "3"), texts(a))
        assertEquals(listOf(1L, 2L, 3L), store.page(a).map { it.seq })
        assertEquals(1, reports.size)
    }

    // Plan 8A: an event whose appends keep failing is given up after MAX_TRIES tries and never tried again, so that a store
    // that keeps failing never makes the queue grow; the newer events go on.
    @Test
    fun anAppendThatKeepsFailingIsGivenUpAfterThreeTriesAndNeverTriedAgain() = runTest {
        archive.failingAppends = TranscriptQueue.MAX_TRIES

        queue.write(listOf(line(a, "Given up")))
        queue.write(listOf(line(a, "Second")))
        queue.write(emptyList())
        assertEquals(TranscriptQueue.MAX_TRIES, reports.size)
        queue.write(listOf(line(a, "Stored")))

        assertEquals(listOf("Second", "Stored"), texts(a))
        val appends = archive.appends.size
        queue.write(emptyList())
        assertEquals(appends, archive.appends.size)
        assertEquals(TranscriptQueue.MAX_TRIES, reports.size)
    }

    // Plan 8A: while the open conversation's save fails, its row may not exist, so its events wait without a try; the write
    // right after its next save appends them, in their order.
    @Test
    fun whileTheOpenConversationsSaveFailsItsEventsWaitWithoutATryUntilItsNextSave() = runTest {
        conversations -= a.value
        queue.saveFailed(a, open = true)

        queue.write(listOf(line(a, "1")))
        queue.write(listOf(line(b, "Other"), line(a, "2")))
        assertEquals(listOf(b.value), archive.appends)

        conversations += a.value
        queue.saved(a, open = true)
        queue.write(listOf(line(a, "3")))

        assertEquals(listOf("1", "2", "3"), texts(a))
        assertTrue(reports.isEmpty())
    }

    // Plan 8A: no save of a conversation comes while another is open, so a save of another as open ends its events' wait;
    // the store keeps them only when their conversation exists, and leaves them out without a report when it does not.
    @Test
    fun aSaveOfAnotherConversationAsOpenEndsTheWaitAndTheStoreKeepsTheEventsOnlyIfTheirConversationExists() = runTest {
        conversations -= a.value
        queue.saveFailed(a, open = true)
        queue.write(listOf(line(a, "Never saved")))

        queue.saved(b, open = true)
        queue.write(listOf(line(b, "Opened")))
        queue.write(emptyList())

        assertEquals(listOf(a.value, b.value), archive.appends)
        assertEquals(listOf("Opened"), texts(b))
        assertTrue(reports.isEmpty())
    }

    // Plan 8A: a closing save that failed ends the wait of its conversation's events, which go at once: its row exists from
    // an earlier save, so they are stored.
    @Test
    fun aClosingSaveThatFailedEndsTheWaitOfItsConversationsEvents() = runTest {
        queue.saveFailed(a, open = true)
        queue.write(listOf(line(a, "Last words")))
        assertTrue(archive.appends.isEmpty())

        queue.saveFailed(a, open = false)
        queue.write(emptyList())

        assertEquals(listOf("Last words"), texts(a))
    }

    // Spec 22.2.3: whichever deletion took a conversation, its waiting events are left out in the transaction that would have
    // stored them, with no report and no further try, and the other conversations' events are stored.
    @Test
    fun theWaitingEventsOfAConversationThatADeletionTookGoWithItWithoutAReport() = runTest {
        archive.failingAppends = 1
        queue.write(listOf(line(a, "Waits")))
        conversations -= a.value

        queue.write(listOf(line(b, "Other")))
        queue.write(emptyList())

        assertEquals(listOf(a.value, a.value, b.value), archive.appends)
        assertEquals(1, reports.size)
        assertTrue(archive.of(a.value).isEmpty())
        assertEquals(listOf("Other"), texts(b))
    }
}
