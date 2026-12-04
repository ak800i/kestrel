package dev.kestrel.privacy.conversations

import dev.kestrel.privacy.db.DetailsSize
import dev.kestrel.privacy.db.TurnEventDao
import dev.kestrel.privacy.db.TurnEventDetailsRead
import dev.kestrel.privacy.db.TurnEventRow
import dev.kestrel.privacy.db.TurnEventSummaryRead
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The transcript's encrypted store (spec 22.2.3; plan 8A) on the DAO's own transaction, with a fake of its queries. */
class TurnEventArchiveStoreTest {
    private val conversations = mutableSetOf("a", "b")
    private val dao = FakeTurnEventDao { conversations }
    private val key = MemoryKey()
    private val store = TurnEventArchiveStore(dao, key, nothingStored = { false }, dispatcher = Dispatchers.Unconfined)

    private fun event(id: String, conversation: String = "a", summary: String = "summary of $id", details: String = "details of $id") =
        PlainTurnEvent(id, conversation, command = 1, runId = "run-1", kind = "result-sent", atMillis = 5, summary = summary.encodeToByteArray(), details = details.encodeToByteArray())

    // Spec 22.2.2: one sequence per conversation, from the table, so that it goes on in the next process.
    @Test
    fun appendNumbersEachConversationsEventsFrom1InTheirOrderAndAPageReadsThemAfterASeq() = runTest {
        assertEquals(listOf(1L, 2L), store.append("a", listOf(event("e1"), event("e2")), LIMIT))
        assertEquals(listOf(1L), store.append("b", listOf(event("e3", "b")), LIMIT))
        assertEquals(listOf(3L), store.append("a", listOf(event("e4")), LIMIT))
        val restarted = TurnEventArchiveStore(dao, key.inTheNextProcess(), nothingStored = { false }, dispatcher = Dispatchers.Unconfined)
        assertEquals(listOf(4L), restarted.append("a", listOf(event("e5")), LIMIT))

        val page = store.page("a", afterSeq = 1, limit = 2)

        assertEquals(listOf("e2" to 2L, "e4" to 3L), page.map { it.id to it.seq })
        assertEquals("summary of e2", page.first().summary!!.decodeToString())
        assertEquals(listOf("run-1", "run-1"), page.map { it.runId })
        assertEquals("details of e4", (store.details("a", 3) as StoredTurnDetails.Readable).details.decodeToString())
        assertEquals(StoredTurnDetails.Gone, store.details("a", 99))
    }

    // Plan 8B: the page before a number reads the newest events first and gives them in their order, the runs' starts and
    // ends read apart, and one run's events too, each decrypted.
    @Test
    fun beforeOfKindsAndOfRunReadTheirEventsInOrderDecrypted() = runTest {
        val other = PlainTurnEvent("o", "a", 1, "run-2", "result-sent", 5, "other run".encodeToByteArray(), "d".encodeToByteArray())
        store.append("a", listOf(event("e1"), event("e2"), PlainTurnEvent("s", "a", 1, "run-1", "run-started", 5, "started".encodeToByteArray(), "d".encodeToByteArray()), other), LIMIT)

        assertEquals(listOf("e2", "s"), store.before("a", beforeSeq = 4, limit = 2).map { it.id })
        assertEquals("summary of e1", store.before("a", beforeSeq = 2, limit = 10).single().summary!!.decodeToString())
        assertEquals(listOf("started"), store.ofKinds("a", setOf("run-started", "run-ended")).map { it.summary!!.decodeToString() })
        assertEquals(listOf("summary of e1", "summary of e2", "started"), store.ofRun("a", "run-1").map { it.summary!!.decodeToString() })
    }

    // Spec 22.2.3; plan 8A: each column is bound to its row's id and its own name, so neither can be moved.
    @Test
    fun eachColumnIsEncryptedUnderItsRowAndItsNameSoThatNeitherCanBeMoved() = runTest {
        store.append("a", listOf(event("e1", summary = "Ambar at 8", details = "Ambar at 8, the whole step"), event("e2")), LIMIT)
        val stored = dao.rows.associateBy { it.id }
        assertFalse(stored.getValue("e1").summary.decodeToString(throwOnInvalidSequence = false).contains("Ambar"))
        assertFalse(stored.getValue("e1").details!!.decodeToString(throwOnInvalidSequence = false).contains("Ambar"))

        // e2's summary in e1's summary column, and e1's summary in its own details column.
        dao.rows.replaceAll { row ->
            if (row.id != "e1") row else TurnEventRow(row.id, row.conversationId, row.seq, row.command, row.runId, row.kind, row.atMillis, stored.getValue("e2").summary, row.summary)
        }

        assertNull(store.page("a", 0, 10).first { it.id == "e1" }.summary)
        assertEquals(StoredTurnDetails.FailedCheck, store.details("a", 1))
    }

    // Spec 22.2.3: the bound per conversation clears the oldest events' details and keeps their summaries.
    @Test
    fun theBoundClearsTheDetailsOfTheOldestEventsAndKeepsTheirSummaries() = runTest {
        store.append("a", listOf(event("e1"), event("e2")), LIMIT)
        store.append("b", listOf(event("e3", "b")), LIMIT)
        val size = dao.rows.first().details!!.size.toLong()

        store.append("a", listOf(event("e4")), detailsLimit = 2 * size)

        val page = store.page("a", 0, 10)
        assertEquals(listOf(true, false, false), page.map { it.removed })
        assertEquals("summary of e1", page.first().summary!!.decodeToString())
        assertEquals(StoredTurnDetails.Removed, store.details("a", 1))
        assertFalse(store.page("b", 0, 10).single().removed)
    }

    // Plan 8A: the store passes the DAO's refusal on as it is; that SQLite then stores none of the append's events is
    // KestrelDatabaseTest's to show.
    @Test
    fun anAppendThatTheDaoRefusesFailsWithItsError() = runTest {
        val failure = runCatching { store.append("a", listOf(event("e1"), event("e1")), LIMIT) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertEquals("UNIQUE constraint failed", failure!!.message)
        assertTrue(dao.rows.isEmpty())
    }

    // Spec 22.2.3: an append of a conversation that a deletion took stores nothing and says so, and one append holds the
    // events of one conversation.
    @Test
    fun anAppendOfAConversationThatIsGoneStoresNothingAndReturnsNull() = runTest {
        assertNull(store.append("gone", listOf(event("e1", "gone")), LIMIT))
        assertTrue(dao.rows.isEmpty())
        assertTrue(runCatching { store.append("a", listOf(event("e2"), event("e3", "b")), LIMIT) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(dao.rows.isEmpty())
    }

    // Design 9.7 of sub-project 7: a read decrypts with the key as it is and never makes one.
    @Test
    fun aReadWithoutTheKeyMakesNoKeyAndFindsTheEventsUnreadable() = runTest {
        store.append("a", listOf(event("e1")), LIMIT)
        key.erase()

        assertNull(store.page("a", 0, 10).single().summary)
        assertEquals(StoredTurnDetails.FailedCheck, store.details("a", 1))
        assertFalse(key.exists)
    }

    // Design 9.7 of sub-project 7: the first store of a process erases a key that "delete history" left behind.
    @Test
    fun theFirstAppendOfAProcessErasesAKeyThatAnEmptyArchiveKept() = runTest {
        key.get()
        val made = key.made
        val next = TurnEventArchiveStore(dao, key.inTheNextProcess(), nothingStored = { true }, dispatcher = Dispatchers.Unconfined)

        next.append("a", listOf(event("e1")), LIMIT)

        assertEquals(1, key.erased)
        assertEquals(made + 1, key.made)
    }

    private companion object {
        const val LIMIT = 1_000_000L
    }
}

/**
 * Mimics the SQL of [TurnEventDao], its foreign key, its primary key and its unique index included; KestrelDatabaseTest
 * checks the real queries on a device. Its append is the DAO's own, run in a transaction of the fake's, which puts the
 * rows back when it throws, as SQLite's does.
 */
private class FakeTurnEventDao(private val conversations: () -> Set<String>) : TurnEventDao() {
    val rows = mutableListOf<TurnEventRow>()

    override fun append(conversation: String, rows: List<TurnEventRow>, detailsLimit: Long): List<Long>? {
        val before = this.rows.toList()
        return try {
            super.append(conversation, rows, detailsLimit)
        } catch (e: Exception) {
            this.rows.clear()
            this.rows += before
            throw e
        }
    }

    override fun page(conversation: String, afterSeq: Long, limit: Int): List<TurnEventSummaryRead> =
        of(conversation).filter { it.seq > afterSeq }.take(limit).map(::read)

    override fun before(conversation: String, beforeSeq: Long, limit: Int): List<TurnEventSummaryRead> =
        of(conversation).filter { it.seq < beforeSeq }.asReversed().take(limit).map(::read)

    override fun ofKinds(conversation: String, kinds: List<String>): List<TurnEventSummaryRead> =
        of(conversation).filter { it.kind in kinds }.map(::read)

    override fun ofRun(conversation: String, run: String): List<TurnEventSummaryRead> =
        of(conversation).filter { it.runId == run }.map(::read)

    // [conversation]'s rows in their order, and a row as the summaries' queries select it.
    private fun of(conversation: String) = rows.filter { it.conversationId == conversation }.sortedBy { it.seq }

    private fun read(row: TurnEventRow) =
        TurnEventSummaryRead(row.id, row.seq, row.command, row.runId, row.kind, row.atMillis, row.summary, row.details == null)

    override fun details(conversation: String, seq: Long): TurnEventDetailsRead? =
        rows.firstOrNull { it.conversationId == conversation && it.seq == seq }?.let { TurnEventDetailsRead(it.id, it.details) }

    override fun exists(conversation: String): Boolean = conversation in conversations()

    override fun lastSeq(conversation: String): Long = rows.filter { it.conversationId == conversation }.maxOfOrNull { it.seq } ?: 0

    override fun insert(row: TurnEventRow) {
        check(row.conversationId in conversations()) { "FOREIGN KEY constraint failed" }
        check(rows.none { it.id == row.id || (it.conversationId == row.conversationId && it.seq == row.seq) }) { "UNIQUE constraint failed" }
        rows += row
    }

    override fun detailsBytes(conversation: String): Long = rows.filter { it.conversationId == conversation }.sumOf { it.details?.size?.toLong() ?: 0 }

    override fun oldestDetails(conversation: String, limit: Int): List<DetailsSize> =
        rows.filter { it.conversationId == conversation && it.details != null }.sortedBy { it.seq }.take(limit).map { DetailsSize(it.id, it.details!!.size.toLong()) }

    override fun clearDetails(ids: List<String>): Int {
        var cleared = 0
        rows.replaceAll { row ->
            if (row.id !in ids) row else TurnEventRow(row.id, row.conversationId, row.seq, row.command, row.runId, row.kind, row.atMillis, row.summary, null).also { cleared++ }
        }
        return cleared
    }
}
