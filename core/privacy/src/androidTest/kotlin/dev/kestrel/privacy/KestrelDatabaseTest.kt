package dev.kestrel.privacy

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.privacy.db.ConversationIndexRow
import dev.kestrel.privacy.db.ConversationRow
import dev.kestrel.privacy.db.ConversationStamp
import dev.kestrel.privacy.db.CustomizationCandidateRow
import dev.kestrel.privacy.db.CustomizationItemRow
import dev.kestrel.privacy.db.CustomizationRevisionRow
import dev.kestrel.privacy.db.CustomizationUsageRow
import dev.kestrel.privacy.db.IndexRowUpdate
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.db.LogEntryRow
import dev.kestrel.privacy.db.SecureDeletion
import dev.kestrel.privacy.db.SettingRow
import dev.kestrel.privacy.db.TurnEventRow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class KestrelDatabaseTest {
    private lateinit var db: KestrelDatabase

    @Before
    fun open() {
        db = KestrelDatabase.build(Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, KestrelDatabase::class.java))
    }

    @After
    fun close() {
        db.close()
    }

    private fun event(id: String, conversation: String, details: Int = 10) =
        TurnEventRow(id, conversation, 0, 1, "run-1", "result-sent", 5, byteArrayOf(1), ByteArray(details))

    // Plan 8C: an item's upsert keeps its revisions and candidates, which its deletion takes; a revision needs its item,
    // and a new file's candidate needs none.
    @Test
    fun anItemKeepsItsRevisionsAndCandidatesThroughItsUpsertAndItsDeletionTakesThem() {
        val store = db.customizationDao()
        store.putItem(CustomizationItemRow("i1", "instructions", "active", 1, byteArrayOf(1)))
        store.insertRevision(CustomizationRevisionRow("r1", "i1", 2, byteArrayOf(2)))
        store.insertCandidate(CustomizationCandidateRow("c1", "i1", "import-1", 3, byteArrayOf(3)))
        store.insertCandidate(CustomizationCandidateRow("c2", null, "import-1", 3, byteArrayOf(4)))

        store.putItem(CustomizationItemRow("i1", "instructions", "active", 5, byteArrayOf(5)))

        assertEquals(listOf("r1" to "i1"), store.revisionHeads().map { it.id to it.itemId })
        assertEquals(listOf("i1" to "active"), store.itemHeads().map { it.id to it.state })
        assertEquals(listOf("i1"), store.items("active").map { it.id })
        assertEquals(emptyList<String>(), store.items("deleted").map { it.id })
        assertEquals(setOf("c1", "c2"), store.candidates().map { it.id }.toSet())
        assertEquals(5L, store.item("i1")!!.changedMillis)
        assertThrows(SQLiteConstraintException::class.java) { store.insertRevision(CustomizationRevisionRow("r2", "missing", 2, byteArrayOf(2))) }

        store.deleteItem("i1")

        assertNull(store.revision("r1"))
        assertEquals(listOf("c2"), store.candidates().map { it.id })
    }

    // Plan 8C: "Delete all customizations" empties the four tables, and leaves every other table as it was.
    @Test
    fun deleteAllEmptiesTheFourTablesOfTheStoreAndNothingElse() {
        val store = db.customizationDao()
        store.putItem(CustomizationItemRow("i1", "instructions", "active", 1, byteArrayOf(1)))
        store.insertRevision(CustomizationRevisionRow("r1", "i1", 2, byteArrayOf(2)))
        store.insertCandidate(CustomizationCandidateRow("c1", null, null, 3, byteArrayOf(3)))
        store.putUsage(CustomizationUsageRow("u1", byteArrayOf(4)))
        db.settingsDao().let { runBlocking { it.put(SettingRow("test-volume", byteArrayOf(7))) } }
        assertFalse(store.isEmpty())

        store.deleteAll()

        assertTrue(store.isEmpty())
        assertNull(store.revision("r1"))
        assertArrayEquals(byteArrayOf(7), runBlocking { db.settingsDao().get("test-volume") }!!.payload)
    }

    // Plan 8A: each conversation's events are numbered in the append's transaction, from the table's highest number.
    @Test
    fun appendNumbersEachConversationsEventsAndAPageReadsThemBySeq() {
        db.conversationDao().write(listOf(conversation("a", 2, open = false), conversation("b", 2, open = false)), emptyList(), IndexRowUpdate.Keep)
        val events = db.turnEventDao()

        assertEquals(listOf(1L, 2L), events.append("a", listOf(event("e1", "a"), event("e2", "a")), LIMIT))
        assertEquals(listOf(1L), events.append("b", listOf(event("e3", "b")), LIMIT))
        assertEquals(listOf(3L), events.append("a", listOf(event("e4", "a")), LIMIT))

        assertEquals(listOf("e2", "e4"), events.page("a", afterSeq = 1, limit = 10).map { it.id })
        assertEquals(listOf(1L), events.page("b", afterSeq = 0, limit = 10).map { it.seq })
        assertEquals("e4", events.details("a", 3)!!.id)
        assertNull(events.details("a", 9))
    }

    // Plan 8B: SQLite reads the newest events before a number, newest first, the events of the asked kinds alone, and one
    // run's events in their order.
    @Test
    fun beforeReadsTheNewestEventsBeforeANumberAndOfKindsReadsOnlyThoseKinds() {
        db.conversationDao().write(listOf(conversation("a", 2, open = false)), emptyList(), IndexRowUpdate.Keep)
        val events = db.turnEventDao()
        val started = TurnEventRow("s", "a", 0, 1, "run-1", "run-started", 5, byteArrayOf(1), ByteArray(1))
        val other = TurnEventRow("o", "a", 0, 1, "run-2", "run-started", 5, byteArrayOf(1), ByteArray(1))
        events.append("a", (1..5).map { event("e$it", "a") } + started + other, LIMIT)

        assertEquals(listOf(7L, 6L), events.before("a", beforeSeq = 8, limit = 2).map { it.seq })
        assertEquals(listOf(2L, 1L), events.before("a", beforeSeq = 3, limit = 10).map { it.seq })
        assertEquals(listOf("s", "o"), events.ofKinds("a", listOf("run-started", "run-ended")).map { it.id })
        assertEquals(listOf("e1", "e2", "e3", "e4", "e5", "s"), events.ofRun("a", "run-1").map { it.id })
    }

    // Spec 22.2.3; plan 8A: every statement that deletes a conversation deletes its events (one conversation, the purge,
    // "Delete all past conversations" and "delete history"), and an append of a conversation that a deletion took stores
    // nothing and says so. The foreign keys are on for the connection that writes, which a transaction uses.
    @Test
    fun everyDeletionOfAConversationTakesItsEventsAndAnEventNeedsItsConversation() {
        val conversations = db.conversationDao()
        val events = db.turnEventDao()
        conversations.write(
            listOf(conversation("a", 2, open = false), conversation("b", 2, open = false), conversation("c", 50, open = false), conversation("d", 50, open = true)),
            emptyList(),
            IndexRowUpdate.Keep,
        )
        for ((id, conversation) in listOf("e1" to "a", "e2" to "b", "e3" to "c", "e4" to "d")) events.append(conversation, listOf(event(id, conversation)), LIMIT)
        assertEquals(1L, db.runInTransaction<Long> { db.openHelper.writableDatabase.query("PRAGMA foreign_keys").use { it.moveToFirst(); it.getLong(0) } })

        conversations.write(emptyList(), listOf("a"), IndexRowUpdate.Keep)
        assertTrue(events.page("a", 0, 10).isEmpty())
        assertEquals(1, conversations.purge(oldest = 10, newest = 100, index = IndexRowUpdate.Keep))
        assertTrue(events.page("b", 0, 10).isEmpty())
        assertEquals(1, conversations.deleteClosed(emptyList(), IndexRowUpdate.Keep))
        assertTrue(events.page("c", 0, 10).isEmpty())
        assertEquals(1, events.page("d", 0, 10).size)
        conversations.deleteAll {}
        assertTrue(events.page("d", 0, 10).isEmpty())

        assertNull(events.append("d", listOf(event("e5", "d")), LIMIT))
        assertTrue(events.page("d", 0, 10).isEmpty())
    }

    // Plan 8A: a save of a conversation updates its row in place and a switch only closes the other one, so neither takes
    // their events; a save that deleted the row, as a REPLACE would, would delete its transcript through the foreign key.
    @Test
    fun aSaveOfAConversationAndASwitchToAnotherKeepTheirEvents() {
        val conversations = db.conversationDao()
        val events = db.turnEventDao()
        conversations.write(listOf(conversation("a", 2, open = true), conversation("b", 2, open = false)), emptyList(), IndexRowUpdate.Keep)
        events.append("a", listOf(event("e1", "a"), event("e2", "a")), LIMIT)
        events.append("b", listOf(event("e3", "b"), event("e4", "b")), LIMIT)

        conversations.write(listOf(conversation("a", 3, open = true)), emptyList(), IndexRowUpdate.Keep)
        conversations.write(listOf(conversation("b", 4, open = true)), emptyList(), IndexRowUpdate.Keep)

        assertEquals(listOf("e1" to 1L, "e2" to 2L), events.page("a", 0, 10).map { it.id to it.seq })
        assertEquals(listOf("e3" to 1L, "e4" to 2L), events.page("b", 0, 10).map { it.id to it.seq })
        assertEquals(listOf(false, false), events.page("a", 0, 10).map { it.removed })
        assertEquals(listOf(false), conversations.rows(listOf("a")).map { it.open })
    }

    // Plan 8A: an append is one transaction on SQLite, so an event that fails a constraint (here the id of an event that is
    // stored already) takes the append's earlier events and its clearing of details with it, and the conversation's
    // numbers go on as if the append had never run.
    @Test
    fun anAppendThatFailsStoresNoneOfItsEvents() {
        db.conversationDao().write(listOf(conversation("a", 2, open = false)), emptyList(), IndexRowUpdate.Keep)
        val events = db.turnEventDao()
        events.append("a", listOf(event("e1", "a")), LIMIT)

        assertThrows(SQLiteConstraintException::class.java) { events.append("a", listOf(event("e2", "a"), event("e1", "a")), detailsLimit = 0) }

        assertEquals(listOf("e1" to false), events.page("a", 0, 10).map { it.id to it.removed })
        assertEquals(listOf(2L), events.append("a", listOf(event("e4", "a")), LIMIT))
    }

    // Spec 22.2.3: a conversation keeps at most its bound of details; its oldest events lose theirs and keep their summaries.
    @Test
    fun theBoundClearsTheOldestDetailsAndKeepsTheirSummaries() {
        db.conversationDao().write(listOf(conversation("a", 2, open = false)), emptyList(), IndexRowUpdate.Keep)
        val events = db.turnEventDao()
        events.append("a", listOf(event("e1", "a", details = 100), event("e2", "a", details = 100)), LIMIT)

        events.append("a", listOf(event("e3", "a", details = 100)), detailsLimit = 250)

        val page = events.page("a", 0, 10)
        assertEquals(listOf(true, false, false), page.map { it.removed })
        assertArrayEquals(byteArrayOf(1), page.first().summary)
        assertNull(events.details("a", 1)!!.details)
    }

    @Test
    fun newestReturnsOneLogNewestFirst() = runBlocking {
        val dao = db.logDao()
        dao.insert(LogEntryRow(log = "activity", timestampMillis = 1, payload = byteArrayOf(1)))
        dao.insert(LogEntryRow(log = "activity", timestampMillis = 3, payload = byteArrayOf(3)))
        dao.insert(LogEntryRow(log = "network", timestampMillis = 2, payload = byteArrayOf(2)))

        assertEquals(listOf(3L, 1L), dao.newest("activity", 10).map { it.timestampMillis })
        assertEquals(listOf(3L), dao.newest("activity", 1).map { it.timestampMillis })
    }

    @Test
    fun deleteOutsideKeepsEntriesAtBothLimits() = runBlocking {
        val dao = db.logDao()
        dao.insert(LogEntryRow(log = "activity", timestampMillis = 99, payload = byteArrayOf(1)))
        dao.insert(LogEntryRow(log = "network", timestampMillis = 100, payload = byteArrayOf(2)))
        dao.insert(LogEntryRow(log = "network", timestampMillis = 200, payload = byteArrayOf(3)))
        dao.insert(LogEntryRow(log = "activity", timestampMillis = 201, payload = byteArrayOf(4)))

        assertEquals(2, dao.deleteOutside(oldestMillis = 100, newestMillis = 200))
        assertEquals(listOf(200L, 100L), dao.newest("network", 10).map { it.timestampMillis })
        assertEquals(emptyList<Long>(), dao.newest("activity", 10).map { it.timestampMillis })
    }

    @Test
    fun replaceChangesAnEntrysPayloadAndOpenMarkAndOpenEntriesFindsTheOpenEntriesOfOneLog() = runBlocking {
        val dao = db.logDao()
        val running = dao.insert(LogEntryRow(log = "network", timestampMillis = 1, payload = byteArrayOf(1), open = true))
        val ended = dao.insert(LogEntryRow(log = "network", timestampMillis = 2, payload = byteArrayOf(2), open = true))
        dao.insert(LogEntryRow(log = "activity", timestampMillis = 3, payload = byteArrayOf(3), open = true))
        dao.insert(LogEntryRow(log = "network", timestampMillis = 4, payload = byteArrayOf(4)))

        assertEquals(1, dao.replace(ended, byteArrayOf(5), open = false))
        assertEquals(0, dao.replace(999, byteArrayOf(6), open = false))

        assertEquals(listOf(running), dao.openEntries("network").map { it.id })
        val replaced = dao.newest("network", 10).single { it.id == ended }
        assertArrayEquals(byteArrayOf(5), replaced.payload)
        assertFalse(replaced.open)
        assertEquals(2L, replaced.timestampMillis)
    }

    @Test
    fun settingsUpsertReplacesTheValue() = runBlocking {
        val dao = db.settingsDao()
        assertNull(dao.observe("volume").first())

        dao.put(SettingRow("volume", byteArrayOf(1)))
        dao.put(SettingRow("volume", byteArrayOf(2)))

        assertArrayEquals(byteArrayOf(2), dao.get("volume")!!.payload)
        assertArrayEquals(byteArrayOf(2), dao.observe("volume").first()!!.payload)
    }

    @Test
    fun writtenAfterReturnsOneLogInTheOrderOfItsIdsAndNewestIdIsThatLogsOwn() = runBlocking {
        val dao = db.logDao()
        assertEquals(null, dao.newestId("network"))
        val first = dao.insert(LogEntryRow(log = "network", timestampMillis = 9_000, payload = byteArrayOf(1)))
        val second = dao.insert(LogEntryRow(log = "network", timestampMillis = 1_000, payload = byteArrayOf(2)))
        val third = dao.insert(LogEntryRow(log = "network", timestampMillis = 5_000, payload = byteArrayOf(3)))
        dao.insert(LogEntryRow(log = "activity", timestampMillis = 9_500, payload = byteArrayOf(4)))

        assertEquals(third, dao.newestId("network"))
        assertEquals(listOf(second, third), dao.writtenAfter("network", first, 10).map { it.id })
        assertEquals(listOf(second), dao.writtenAfter("network", first, 1).map { it.id })
    }

    @Test
    fun newestBeforeReturnsOneLogNewestFirstFromAPlace() = runBlocking {
        val dao = db.logDao()
        dao.insert(LogEntryRow(log = "activity", timestampMillis = 2, payload = byteArrayOf(2)))
        dao.insert(LogEntryRow(log = "activity", timestampMillis = 1, payload = byteArrayOf(1)))
        dao.insert(LogEntryRow(log = "activity", timestampMillis = 2, payload = byteArrayOf(3)))
        dao.insert(LogEntryRow(log = "activity", timestampMillis = 5, payload = byteArrayOf(5)))
        dao.insert(LogEntryRow(log = "network", timestampMillis = 2, payload = byteArrayOf(4)))

        val first = dao.newestBefore("activity", 2, Long.MAX_VALUE, 1)
        assertEquals(listOf(3), first.map { it.payload.single().toInt() })
        val rest = dao.newestBefore("activity", first.last().timestampMillis, first.last().id, 5)
        assertEquals(listOf(2, 1), rest.map { it.payload.single().toInt() })
    }

    @Test
    fun oldestAfterReturnsOneLogOldestFirstFromAPlace() = runBlocking {
        val dao = db.logDao()
        dao.insert(LogEntryRow(log = "activity", timestampMillis = 2, payload = byteArrayOf(2)))
        dao.insert(LogEntryRow(log = "activity", timestampMillis = 1, payload = byteArrayOf(1)))
        val sameTime = dao.insert(LogEntryRow(log = "activity", timestampMillis = 2, payload = byteArrayOf(3)))
        dao.insert(LogEntryRow(log = "network", timestampMillis = 1, payload = byteArrayOf(4)))

        val first = dao.oldestAfter("activity", Long.MIN_VALUE, Long.MIN_VALUE, 2)
        assertEquals(listOf(1, 2), first.map { it.payload.single().toInt() })
        val rest = dao.oldestAfter("activity", first.last().timestampMillis, first.last().id, 2)
        assertEquals(listOf(sameTime), rest.map { it.id })
    }

    // Design 6.1 of sub-project 7: at most one conversation is open, whatever the caller writes.
    @Test
    fun writingAnOpenConversationClosesTheOpenOne() {
        val dao = db.conversationDao()
        dao.write(listOf(conversation("a", last = 1, open = true)), emptyList(), IndexRowUpdate.Keep)
        dao.write(listOf(conversation("b", last = 2, open = true)), emptyList(), IndexRowUpdate.Keep)

        assertEquals(setOf("b" to true, "a" to false), dao.rows(listOf("a", "b")).map { it.id to it.open }.toSet())
        assertEquals("b", dao.open()!!.id)
    }

    // Design 9.2 and 9.6 of sub-project 7: a switch writes the closed and the opened conversation and the shards in one transaction.
    @Test
    fun oneWriteStoresItsRowsDeletesItsRowsAndChangesTheShards() {
        val dao = db.conversationDao()
        dao.write(listOf(conversation("a", last = 1, open = false), conversation("b", last = 2, open = true), conversation("c", last = 2, open = false)), emptyList(), IndexRowUpdate.Replace(listOf(shard("0", 5), shard("1", 6))))

        dao.write(
            listOf(conversation("b", last = 3, open = false), conversation("a", last = 3, open = true)),
            listOf("c"),
            IndexRowUpdate.Update(listOf(shard("1", 7), shard("2", 8)), listOf("0")),
        )

        val rows = dao.rows(listOf("a", "b", "c"))
        assertEquals(setOf("a" to true, "b" to false), rows.map { it.id to it.open }.toSet())
        assertEquals(3L, rows.single { it.id == "b" }.lastMillis)
        assertEquals(mapOf("1" to 7.toByte(), "2" to 8.toByte()), dao.shards().associate { it.name to it.payload.single() })
        dao.write(emptyList(), emptyList(), IndexRowUpdate.Replace(emptyList()))
        assertTrue(dao.shards().isEmpty())
    }

    // Design 9.2 and R3 of sub-project 7: a restore reads the open row alone; the shards and the closed rows' stamp apart.
    @Test
    fun theOpenRowTheShardsAndTheStampOfTheClosedRowsAreReadApart() {
        val dao = db.conversationDao()
        assertEquals(ConversationStamp(0, 0, 0), dao.stamp())
        dao.write(
            listOf(conversation("b", last = 300, open = false), conversation("a", last = 100, open = false), conversation("c", last = 500, open = true)),
            emptyList(),
            IndexRowUpdate.Update(listOf(shard("0", 9)), emptyList()),
        )

        assertArrayEquals(byteArrayOf(9), dao.shards().single().payload)
        assertEquals(ConversationStamp(closed = 2, newest = 300, total = 400), dao.stamp())
        assertEquals(listOf<Any>("c", 499L, 500L, true, 2), dao.open()!!.let { listOf(it.id, it.openedMillis, it.lastMillis, it.open, it.commands) })
        assertEquals(listOf("a", "b"), dao.closedIds())
    }

    // Plan 7F: "Delete all past conversations" deletes every closed row but the one that it keeps, and changes the shards,
    // in one transaction; the open row and the logs stay. With nothing to keep (`NOT IN ()`), it deletes every closed row.
    @Test
    fun deleteClosedDeletesEveryClosedRowButTheKeptOneAndLeavesTheOpenRowAndTheLogs() = runBlocking {
        db.logDao().insert(LogEntryRow(log = "activity", timestampMillis = 1, payload = byteArrayOf(1)))
        val dao = db.conversationDao()
        dao.write(
            listOf(
                conversation("old", last = 1, open = false),
                conversation("kept", last = 2, open = false),
                conversation("new", last = 3, open = false),
                conversation("open", last = 4, open = true),
            ),
            emptyList(),
            IndexRowUpdate.Update(listOf(shard("0", 1)), emptyList()),
        )

        assertEquals(2, dao.deleteClosed(keep = listOf("kept", "gone"), index = IndexRowUpdate.Update(listOf(shard("0", 2)), emptyList())))
        assertEquals(setOf("kept", "open"), dao.rows(listOf("old", "kept", "new", "open")).map { it.id }.toSet())
        assertArrayEquals(byteArrayOf(2), dao.shards().single().payload!!)

        assertEquals(1, dao.deleteClosed(keep = emptyList(), index = IndexRowUpdate.Keep))
        assertEquals(listOf("open"), dao.rows(listOf("kept", "open")).map { it.id })
        assertEquals(1, db.logDao().newest("activity", 10).size)
    }

    // Design 9.3 of sub-project 7: retention deletes by the table's own times, keeps the rows at both limits and the open
    // row, and changes the shards in one transaction.
    @Test
    fun purgeDeletesTheClosedRowsOutsideTheWindowAndChangesTheShards() {
        val dao = db.conversationDao()
        dao.write(
            listOf(
                conversation("before", last = 9, open = false),
                conversation("oldest", last = 10, open = false),
                conversation("newest", last = 100, open = false),
                conversation("after", last = 101, open = false),
                conversation("open", last = 1, open = true),
            ),
            emptyList(),
            IndexRowUpdate.Update(listOf(shard("0", 1)), emptyList()),
        )

        assertEquals(2, dao.purge(oldest = 10, newest = 100, index = IndexRowUpdate.Update(listOf(shard("0", 2)), emptyList())))

        assertEquals(setOf("oldest", "newest", "open"), dao.rows(listOf("before", "oldest", "newest", "after", "open")).map { it.id }.toSet())
        assertArrayEquals(byteArrayOf(2), dao.shards().single().payload)
    }

    @Test
    fun rowsReadsOnlyTheAskedRowsAndDeleteAllEmptiesBothTables() {
        val dao = db.conversationDao()
        assertTrue(dao.isEmpty())
        dao.write(emptyList(), emptyList(), IndexRowUpdate.Update(listOf(shard("0", 1)), emptyList()))
        assertFalse(dao.isEmpty())
        dao.write(
            listOf(conversation("a", last = 1, open = false), conversation("b", last = 2, open = false), conversation("c", last = 3, open = true)),
            emptyList(),
            IndexRowUpdate.Update(listOf(shard("0", 1)), emptyList()),
        )

        assertEquals(setOf("a", "c"), dao.rows(listOf("a", "c", "gone")).map { it.id }.toSet())

        dao.deleteAll {}
        assertTrue(dao.rows(listOf("a", "b", "c")).isEmpty())
        assertTrue(dao.shards().isEmpty())
        assertTrue(dao.isEmpty())
    }

    // Design 9.7 of sub-project 7: "delete history" deletes both logs, every conversation and the index in one
    // transaction of the one database, so that a failure between the logs and the conversations deletes nothing.
    @Test
    fun deleteHistoryIsOneTransactionOfTheLogsTheConversationsAndTheIndex() = runBlocking {
        val logs = db.logDao()
        val dao = db.conversationDao()
        logs.insert(LogEntryRow(log = "activity", timestampMillis = 1, payload = byteArrayOf(1)))
        dao.write(listOf(conversation("a", last = 1, open = true)), emptyList(), IndexRowUpdate.Update(listOf(shard("0", 1)), emptyList()))

        val failure = runCatching {
            dao.deleteAll {
                logs.deleteEveryEntry()
                throw IOException("the disk failed")
            }
        }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals(1, logs.newest("activity", 10).size)
        assertFalse(dao.isEmpty())
        dao.deleteAll(logs::deleteEveryEntry)
        assertTrue(logs.newest("activity", 10).isEmpty())
        assertTrue(dao.isEmpty())
    }

    // A row larger than Android's cursor window (2 MB on AOSP, so on kestrel-api37; a phone's build may give more)
    // fails a query that reads it at once; the DAO reads a payload or a shard larger than a piece in pieces, in one
    // transaction, so that a conversation of any size reads back on every phone.
    @Test
    fun aRowAndAShardLargerThanTheCursorWindowReadBackWhole() {
        val dao = db.conversationDao()
        val payload = ByteArray(5 * MB) { (it % 251).toByte() }
        val shard = ByteArray(3 * MB) { (it % 241).toByte() }
        dao.write(listOf(ConversationRow("big", 1, 2, open = true, commands = 1, payload = payload)), emptyList(), IndexRowUpdate.Update(listOf(ConversationIndexRow("0", shard)), emptyList()))

        assertArrayEquals(payload, dao.open()!!.payload)
        assertArrayEquals(payload, dao.rows(listOf("big")).single().payload)
        assertArrayEquals(shard, dao.shards().single().payload)
    }

    // Design 9.1 and 9.7 of sub-project 7: when the database opens, Kestrel turns on SQLite's secure deletion on the
    // connection that writes, so that an older copy of a shard or a deleted conversation is overwritten in the file's
    // free pages. It turns it on also where SQLite was built without it, so it does not depend on the phone's build.
    @Test
    fun theDatabaseTurnsOnSecureDeletionOnTheConnectionThatWrites() {
        val database = db.openHelper.writableDatabase
        assertEquals(1, database.secureDelete())
        database.beginTransaction()
        try {
            database.query("PRAGMA secure_delete = OFF").use { it.moveToFirst() }
        } finally {
            database.endTransaction()
        }
        assertEquals(0, database.secureDelete())

        SecureDeletion.onOpen(database)

        assertEquals(1, database.secureDelete())
    }

    // The pragma's value on the connection that writes, which a transaction uses.
    private fun SupportSQLiteDatabase.secureDelete(): Int {
        beginTransaction()
        try {
            return query("PRAGMA secure_delete").use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getInt(0)
            }
        } finally {
            endTransaction()
        }
    }

    private fun conversation(id: String, last: Long, open: Boolean) =
        ConversationRow(id, openedMillis = last - 1, lastMillis = last, open = open, commands = 2, payload = byteArrayOf(1))

    private fun shard(name: String, payload: Int) = ConversationIndexRow(name, byteArrayOf(payload.toByte()))

    private companion object {
        const val MB = 1024 * 1024

        // A bound that the tests' events never reach.
        const val LIMIT = 1_000_000L
    }
}
