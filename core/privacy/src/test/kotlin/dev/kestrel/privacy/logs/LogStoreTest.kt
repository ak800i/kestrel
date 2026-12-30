package dev.kestrel.privacy.logs

import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.db.LogEntryRow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.crypto.KeyGenerator

@OptIn(ExperimentalCoroutinesApi::class)
class LogStoreTest {
    private val dao = FakeLogDao()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private var now = 1_000_000_000_000L
    private val store = LogStore(dao, AesGcmFieldCipher { key }, clock = { now }, dispatcher = Dispatchers.Unconfined)

    @get:Rule
    val folder = TemporaryFolder(File("build").apply { mkdirs() })

    @Test
    fun readsActivityBackNewestFirst() = runTest {
        store.append(ActivityEvent(ActivityKind.NOTE, "first"))
        now += 1_000
        store.append(ActivityEvent(ActivityKind.ACTION, "second", taskId = "task-1"))

        val entries = store.activity()

        assertEquals(listOf("second", "first"), entries.map { it.event.text })
        assertEquals(ActivityEvent(ActivityKind.ACTION, "second", taskId = "task-1"), entries.first().event)
        assertEquals(now, entries.first().timestampMillis)
    }

    @Test
    fun storesPayloadsEncrypted() = runTest {
        store.append(ActivityEvent(ActivityKind.NOTE, "a secret note"))

        val stored = dao.rows.single().payload.decodeToString(throwOnInvalidSequence = false)

        assertFalse(stored.contains("secret"))
    }

    @Test
    fun keepsTheTwoLogsApart() = runTest {
        store.append(ActivityEvent(ActivityKind.NOTE, "note"))
        logRequest(networkEvent("api.example.com"))

        assertEquals(listOf("note"), store.activity().map { it.event.text })
        assertEquals(listOf("api.example.com"), store.network().map { it.event.host })
    }

    @Test
    fun keepsEntriesForSevenDays() = runTest {
        store.append(ActivityEvent(ActivityKind.NOTE, "old"))
        now += LogStore.RETENTION_MILLIS

        assertEquals(listOf("old"), store.activity().map { it.event.text })

        now += 1
        assertEquals(emptyList<String>(), store.activity().map { it.event.text })
    }

    @Test
    fun appendingRemovesExpiredEntries() = runTest {
        store.append(ActivityEvent(ActivityKind.NOTE, "old"))
        now += LogStore.RETENTION_MILLIS + 1

        store.append(ActivityEvent(ActivityKind.NOTE, "new"))

        assertEquals(1, dao.rows.size)
    }

    @Test
    fun keepsEntriesUpToOneDayInTheFuture() = runTest {
        store.append(ActivityEvent(ActivityKind.NOTE, "ahead"))
        now -= LogStore.FUTURE_TOLERANCE_MILLIS

        assertEquals(listOf("ahead"), store.activity().map { it.event.text })

        now -= 1
        assertEquals(emptyList<String>(), store.activity().map { it.event.text })
    }

    @Test
    fun appendingAfterTheClockWentBackRemovesEntriesFromTheFuture() = runTest {
        store.append(ActivityEvent(ActivityKind.NOTE, "written while the clock was two days ahead"))
        now -= 2 * 24 * 60 * 60 * 1000L

        store.append(ActivityEvent(ActivityKind.NOTE, "new"))

        assertEquals(listOf(now), dao.rows.map { it.timestampMillis })
    }

    @Test
    fun deleteHistoryWipesBothLogs() = runTest {
        store.append(ActivityEvent(ActivityKind.NOTE, "note"))
        logRequest(networkEvent("api.example.com"))

        store.deleteHistory()

        assertEquals(0, dao.rows.size)
    }

    // Design 9.7 of sub-project 7: a post takes its turn in the log's order before it returns, so that an entry posted
    // while another write holds the order is written before a deletion of the history that asks later, and never
    // outlives it; one posted after the deletion stays. A post that only queued its coroutine would take its turn after
    // the deletion.
    @Test
    fun anEntryPostedBeforeTheHistoryIsDeletedDoesNotOutliveItAndOnePostedAfterItStays() = runTest {
        val gate = CompletableDeferred<Unit>()
        launch(start = CoroutineStart.UNDISPATCHED) { store.inOrder { gate.await() } }
        store.post(ActivityEvent(ActivityKind.NOTE, "before"), backgroundScope)
        val deletion = launch(start = CoroutineStart.UNDISPATCHED) { store.inOrder { dao.deleteAll() } }

        gate.complete(Unit)
        deletion.join()
        store.post(ActivityEvent(ActivityKind.NOTE, "after"), backgroundScope)
        runCurrent()

        assertEquals(listOf("after"), store.activity().map { it.event.text })
    }

    @Test
    fun exportWritesBothLogsOldestFirstWithTimesInUtc() = runTest {
        store.append(ActivityEvent(ActivityKind.NOTE, "first"))
        now += 1_000
        logRequest(networkEvent("api.example.com"))
        now += 1_000
        store.append(ActivityEvent(ActivityKind.ACTION, "second", taskId = "task-1"))

        val export = exported()

        assertEquals("2001-09-09T01:46:42Z", export.exportedAt)
        assertEquals(
            listOf(
                LogExport.Entry("2001-09-09T01:46:40Z", ActivityEvent(ActivityKind.NOTE, "first")),
                LogExport.Entry("2001-09-09T01:46:42Z", ActivityEvent(ActivityKind.ACTION, "second", taskId = "task-1")),
            ),
            export.activity,
        )
        assertEquals(listOf(LogExport.Entry("2001-09-09T01:46:41Z", networkEvent("api.example.com"))), export.network)
    }

    @Test
    fun exportIncludesMoreEntriesThanTheLogViewShows() = runTest {
        repeat(LogStore.DEFAULT_LIMIT + 1) { store.append(ActivityEvent(ActivityKind.NOTE, "note $it")) }

        assertEquals(LogStore.DEFAULT_LIMIT + 1, exported().activity.size)
    }

    @Test
    fun exportReadsTheLogsAPageAtATimeAndKeepsTheirOrder() = runTest {
        // Two pages and one entry more, and pairs of entries at the same time, as several entries of one step are; each
        // page ends with the first entry of a pair, so that the export's cursor must tell them apart by their IDs.
        repeat(LogStore.PAGE * 2 + 1) {
            store.append(ActivityEvent(ActivityKind.NOTE, "note $it"))
            if (it % 2 == 0) now += 1
        }

        val export = exported()

        assertEquals((0..LogStore.PAGE * 2).map { "note $it" }, export.activity.map { it.event.text })
        assertEquals(LogStore.PAGE, dao.largestPageAsked)
    }

    @Test
    fun exportLeavesOutAndDeletesAnUnreadableEntry() = runTest {
        store.append(ActivityEvent(ActivityKind.NOTE, "good"))
        dao.rows += LogEntryRow(id = 100L, log = "activity", timestampMillis = now, payload = byteArrayOf(1, 2, 3))

        assertEquals(listOf("good"), exported().activity.map { it.event.text })
        assertTrue(dao.rows.none { it.id == 100L })
        assertEquals(listOf("Deleted 1 unreadable activity log entries", "good"), store.activity().map { it.event.text })
    }

    // Plan 8I, Task 6 (review I1): the offer's counts read the activity log from an instant on, a page at a time, so that
    // the query starts at that instant and no read holds more than one page of the log.
    @Test
    fun theActivityLogIsReadBackFromATimeUntilItsReaderStops() = runTest {
        val count = LogStore.BACK_PAGE * 2 + 3
        repeat(count) {
            store.append(ActivityEvent(ActivityKind.NOTE, "note $it"))
            // Two entries have each time, so that a page can end between them.
            if (it % 2 == 1) now += 1
        }
        val end = now
        now += 1_000
        store.append(ActivityEvent(ActivityKind.NOTE, "later"))

        val all = mutableListOf<String>()
        store.activityBack(end) { all += it.event.text; true }
        assertEquals((count - 1 downTo 0).map { "note $it" }, all)

        val some = mutableListOf<String>()
        store.activityBack(end) { some += it.event.text; some.size < LogStore.BACK_PAGE + 2 }
        assertEquals(all.take(LogStore.BACK_PAGE + 2), some)
    }

    @Test
    fun theActivityLogIsReadFromAnInstantOnOnePageAtATime() = runTest {
        repeat(3) {
            store.append(ActivityEvent(ActivityKind.NOTE, "before $it"))
            now += 1
        }
        val earlier = dao.rows.map { it.id }.toSet()
        val since = now
        // Pairs of entries at the same time, so that the pages' cursor must tell them apart by their IDs.
        repeat(LogStore.PAGE * 2 + 1) {
            store.append(ActivityEvent(ActivityKind.NOTE, "note $it"))
            if (it % 2 == 0) now += 1
        }
        val pages = mutableListOf<Int>()
        val texts = mutableListOf<String>()

        store.activityFrom(since) { page ->
            pages += page.size
            texts += page.map { it.event.text }
        }

        assertEquals((0..LogStore.PAGE * 2).map { "note $it" }, texts)
        assertEquals(listOf(LogStore.PAGE, LogStore.PAGE, 1), pages)
        assertEquals(LogStore.PAGE, dao.largestPageReturned)
        assertTrue(dao.pagedRowIds.isNotEmpty())
        assertTrue(dao.pagedRowIds.none { it in earlier })
    }

    @Test
    fun thePagedReadOfTheActivityLogLeavesOutAndDeletesAnUnreadableEntryAndSaysSo() = runTest {
        store.append(ActivityEvent(ActivityKind.NOTE, "good"))
        dao.rows += LogEntryRow(id = 100L, log = "activity", timestampMillis = now, payload = byteArrayOf(1, 2, 3))
        val texts = mutableListOf<String>()

        store.activityFrom(Long.MIN_VALUE) { page -> texts += page.map { it.event.text } }

        assertEquals(listOf("good"), texts)
        assertTrue(dao.rows.none { it.id == 100L })
        assertEquals(listOf("Deleted 1 unreadable activity log entries", "good"), store.activity().map { it.event.text })
    }

    @Test
    fun theAgentsKindsOfEntriesAreStoredAndExported() = runTest {
        val kinds = listOf(ActivityKind.PROMPT, ActivityKind.REPLY, ActivityKind.SAFETY)
        kinds.forEach { store.append(ActivityEvent(it, "entry", taskId = "task-1-0a1b2c3d")) }

        assertEquals(kinds.reversed(), store.activity().map { it.event.kind })
        assertEquals(kinds, exported().activity.map { it.event.kind })
    }

    @Test
    fun aFailedExportLeavesTheFileEmptyRatherThanCutOff() = runTest {
        // Entries long enough that the first page reaches the file before the second page's read fails.
        repeat(LogStore.PAGE + 1) { store.append(ActivityEvent(ActivityKind.NOTE, "note $it " + "x".repeat(200))) }
        dao.pagedReadsBeforeFailure = 1
        val file = folder.newFile("export.json")

        val failure = runCatching { FileOutputStream(file).use { store.export(it) } }.exceptionOrNull()

        assertEquals("the disk is full", failure?.message)
        assertEquals(0L, file.length())
    }

    private suspend fun exported(): LogExport {
        val output = ByteArrayOutputStream()
        store.export(output)
        return Json.decodeFromString(LogExport.serializer(), output.toByteArray().decodeToString())
    }

    @Test
    fun runsTheCipherOnTheStoreDispatcher() = runTest {
        val threads = CopyOnWriteArrayList<Thread>()
        val cipher = AesGcmFieldCipher { key.also { threads += Thread.currentThread() } }
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
            val store = LogStore(dao, cipher, clock = { now }, dispatcher = dispatcher)
            store.append(ActivityEvent(ActivityKind.NOTE, "note"))
            store.activity()

            assertEquals(setOf(withContext(dispatcher) { Thread.currentThread() }), threads.toSet())
        }
    }

    // A post takes its turn on the caller's thread, but its encryption runs on the store's dispatcher, also when the
    // scope's dispatcher is the same.
    @Test
    fun aPostEncryptsOffTheThreadOfItsCaller() = runBlocking {
        val threads = CopyOnWriteArrayList<Thread>()
        val cipher = AesGcmFieldCipher { key.also { threads += Thread.currentThread() } }
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
            val store = LogStore(dao, cipher, clock = { now }, dispatcher = dispatcher)

            store.post(ActivityEvent(ActivityKind.NOTE, "note"), CoroutineScope(dispatcher)).join()

            assertEquals(setOf(withContext(dispatcher) { Thread.currentThread() }), threads.toSet())
        }
    }

    @Test
    fun deletesEntriesThatCanNeverBeReadAndSaysSo() = runTest {
        store.append(ActivityEvent(ActivityKind.NOTE, "good"))
        val cipher = AesGcmFieldCipher { key }
        val activityPlace = "log_entries/activity".encodeToByteArray()
        val networkPlace = "log_entries/network".encodeToByteArray()
        val damaged = byteArrayOf(1, 2, 3)
        val oldFormat = cipher.encrypt("""{"text":"written before 'kind' existed"}""".encodeToByteArray(), activityPlace)
        val movedFromNetworkLog = cipher.encrypt("""{"kind":"NOTE","text":"moved"}""".encodeToByteArray(), networkPlace)
        listOf(damaged, oldFormat, movedFromNetworkLog).forEachIndexed { index, payload ->
            dao.rows += LogEntryRow(id = 100L + index, log = "activity", timestampMillis = now, payload = payload)
        }

        assertEquals(listOf("good"), store.activity().map { it.event.text })
        assertEquals(emptyList<Long>(), dao.rows.map { it.id }.filter { it in 100L..102L })
        assertEquals(listOf("Deleted 3 unreadable activity log entries", "good"), store.activity().map { it.event.text })
    }

    @Test
    fun keepPurgingPurgesOnceADayByTheWallClock() = runTest {
        val job = backgroundScope.launch { store.keepPurging { throw it } }
        runCurrent()
        assertEquals(1, dao.purges)

        // The phone slept: an hour of the coroutine's time, but a whole day on the wall clock.
        now += LogStore.DAILY_PURGE_MILLIS
        advanceTimeBy(LogStore.PURGE_CHECK_MILLIS)
        runCurrent()
        assertEquals(2, dao.purges)

        // A day of hourly checks without a day passing on the wall clock purges nothing more.
        repeat(23) {
            now += LogStore.PURGE_CHECK_MILLIS / 2
            advanceTimeBy(LogStore.PURGE_CHECK_MILLIS)
            runCurrent()
        }
        assertEquals(2, dao.purges)
        job.cancel()
    }

    @Test
    fun keepPurgingTriesAgainAfterAFailure() = runTest {
        dao.failNextPurge = true
        val failures = mutableListOf<Throwable>()
        val job = backgroundScope.launch { store.keepPurging { failures += it } }
        runCurrent()
        assertEquals(listOf("the disk is full"), failures.map { it.message })

        advanceTimeBy(LogStore.PURGE_CHECK_MILLIS)
        runCurrent()

        assertEquals(2, dao.purges)
        assertEquals(1, failures.size)
        job.cancel()
    }

    @Test
    fun aRequestsEntryIsWrittenAtItsStartAndCompletedAtItsEnd() = runTest {
        val start = now
        val id = store.startNetwork(started("api.example.com"))

        assertEquals(listOf(NetworkOutcome.RUNNING), store.network().map { it.event.outcome })
        assertEquals(listOf(true), dao.rows.map { it.open })

        now += 2_500
        store.finishNetwork(id, networkEvent("api.example.com").copy(durationMillis = 2_500))

        val entry = store.network().single()
        assertEquals(networkEvent("api.example.com").copy(durationMillis = 2_500), entry.event)
        assertEquals(start, entry.timestampMillis)
        assertEquals(listOf(false), dao.rows.map { it.open })
    }

    @Test
    fun closeUnfinishedMarksOnlyTheOpenEntriesOfAnEarlierProcess() = runTest {
        // The store of the process that Android ended: one request had ended, one was still running.
        val earlier = LogStore(dao, AesGcmFieldCipher { key }, clock = { now }, dispatcher = Dispatchers.Unconfined)
        earlier.finishNetwork(earlier.startNetwork(started("ended.example.com")), networkEvent("ended.example.com"))
        earlier.startNetwork(started("cut.example.com"))
        now += 1_000
        // This process's own request, which is still running.
        store.startNetwork(started("running.example.com"))

        assertEquals(1, store.closeUnfinished())

        assertEquals(
            mapOf(
                "ended.example.com" to NetworkOutcome.COMPLETED,
                "cut.example.com" to NetworkOutcome.UNFINISHED,
                "running.example.com" to NetworkOutcome.RUNNING,
            ),
            store.network().associate { it.event.host to it.event.outcome },
        )
        assertEquals(1, dao.rows.count { it.open })
        assertEquals(0, store.closeUnfinished())
    }

    @Test
    fun closeUnfinishedDeletesAnOpenEntryThatCanNeverBeReadAndSaysSo() = runTest {
        dao.rows += LogEntryRow(id = 100L, log = "network", timestampMillis = now, payload = byteArrayOf(1, 2, 3), open = true)

        assertEquals(0, store.closeUnfinished())

        assertEquals(emptyList<LogEntryRow>(), dao.rows.filter { it.log == "network" })
        assertEquals(listOf("Deleted 1 unreadable network log entries"), store.activity().map { it.event.text })
    }

    @Test
    fun anOpenEntryIsPurgedAfterSevenDaysLikeAnyOther() = runTest {
        store.startNetwork(started("api.example.com"))
        now += LogStore.RETENTION_MILLIS + 1

        assertEquals(emptyList<NetworkEvent>(), store.network().map { it.event })
        assertEquals(0, dao.rows.size)
    }

    @Test
    fun theEndOfARequestWhoseEntryWasDeletedWritesNothing() = runTest {
        val id = store.startNetwork(started("api.example.com"))
        store.deleteHistory()

        store.finishNetwork(id, networkEvent("api.example.com"))

        assertEquals(0, dao.rows.size)
    }

    @Test
    fun theExportWritesARequestAtItsStartTimeWithItsDurationAndOldEntriesStillRead() = runTest {
        val place = "log_entries/network".encodeToByteArray()
        val old = """{"method":"GET","host":"old.example.com","path":"/","requestBytes":1,"responseBytes":2,"status":200,"outcome":"COMPLETED"}"""
        dao.rows += LogEntryRow(id = 100L, log = "network", timestampMillis = now, payload = AesGcmFieldCipher { key }.encrypt(old.encodeToByteArray(), place))
        now += 1_000
        val id = store.startNetwork(started("api.example.com"))
        now += 1_500
        store.finishNetwork(id, networkEvent("api.example.com").copy(durationMillis = 1_500, web = true))

        assertEquals(
            listOf(
                LogExport.Entry("2001-09-09T01:46:40Z", NetworkEvent("GET", "old.example.com", "/", 1, 2, 200, NetworkOutcome.COMPLETED)),
                LogExport.Entry("2001-09-09T01:46:41Z", networkEvent("api.example.com").copy(durationMillis = 1_500, web = true)),
            ),
            exported().network,
        )
    }

    @Test
    fun theNetworkEntriesAfterAMarkAreReadInTheOrderOfTheirWritingWhateverTheClockSays() = runTest {
        assertEquals(0L, store.networkMark())
        store.startNetwork(started("before.example.com"))
        val mark = store.networkMark()
        store.append(ActivityEvent(ActivityKind.NOTE, "between"))
        // More than a page, and the clock goes back an hour after the first.
        repeat(LogStore.PAGE + 1) { number ->
            store.startNetwork(started("after$number.example.com"))
            if (number == 0) now -= 3_600_000
        }

        val hosts = mutableListOf<String>()
        store.networkAfter(mark) { page -> hosts += page.map { it.host } }

        assertEquals((0..LogStore.PAGE).map { "after$it.example.com" }, hosts)
    }

    // Design D14 of sub-project 6: a request's sizes are measured when it ends, so the export says null, never 0, for a
    // request that runs and for one that an ended process cut off.
    @Test
    fun theExportWritesNullSizesForARunningRequestAndAnUnfinishedOne() = runTest {
        val earlier = LogStore(dao, AesGcmFieldCipher { key }, clock = { now }, dispatcher = Dispatchers.Unconfined)
        earlier.startNetwork(started("cut.example.com"))
        store.closeUnfinished()
        now += 1_000
        store.startNetwork(started("running.example.com"))

        val output = ByteArrayOutputStream()
        store.export(output)
        val network = Json.parseToJsonElement(output.toByteArray().decodeToString()).jsonObject.getValue("network").jsonArray

        assertEquals(
            listOf(
                listOf("cut.example.com", "UNFINISHED", "null", "null"),
                listOf("running.example.com", "RUNNING", "null", "null"),
            ),
            network.map { entry ->
                val event = entry.jsonObject.getValue("event").jsonObject
                listOf("host", "outcome", "requestBytes", "responseBytes").map { event.getValue(it).toString().trim('"') }
            },
        )
    }

    @Test
    fun everyChangeOfTheLogsGrowsTheirChangesAndAReadDoesNot() = runTest {
        suspend fun grows(change: suspend () -> Unit): Boolean {
            val before = store.changes.value
            change()
            return store.changes.value > before
        }
        var id = 0L

        assertTrue(grows { store.append(ActivityEvent(ActivityKind.NOTE, "note")) })
        assertTrue(grows { id = store.startNetwork(started("api.example.com")) })
        assertTrue(grows { store.finishNetwork(id, networkEvent("api.example.com")) })
        LogStore(dao, AesGcmFieldCipher { key }, clock = { now }, dispatcher = Dispatchers.Unconfined).startNetwork(started("cut.example.com"))
        assertTrue(grows { store.closeUnfinished() })
        assertTrue(grows { store.inOrder { dao.deleteAll() } })
        store.append(ActivityEvent(ActivityKind.NOTE, "old"))
        assertTrue(grows { store.deleteHistory() })
        store.append(ActivityEvent(ActivityKind.NOTE, "old"))
        now += LogStore.RETENTION_MILLIS + 1
        assertTrue(grows { store.purgeExpired() })
        assertFalse(grows { store.activity() + store.network() })
    }

    /** A request's two writes, as the network gateway makes them. */
    private suspend fun logRequest(end: NetworkEvent) {
        store.finishNetwork(store.startNetwork(started(end.host)), end)
    }

    private fun started(host: String) = NetworkEvent(
        method = "GET",
        host = host,
        path = "/",
        requestBytes = null,
        responseBytes = null,
        outcome = NetworkOutcome.RUNNING,
    )

    private fun networkEvent(host: String) = NetworkEvent(
        method = "GET",
        host = host,
        path = "/",
        requestBytes = 0,
        responseBytes = 10,
        status = 200,
        outcome = NetworkOutcome.COMPLETED,
    )
}
