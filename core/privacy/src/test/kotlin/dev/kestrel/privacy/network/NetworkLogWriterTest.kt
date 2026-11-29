package dev.kestrel.privacy.network

import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.logs.FakeLogDao
import dev.kestrel.privacy.logs.LogStore
import dev.kestrel.privacy.logs.NetworkEvent
import dev.kestrel.privacy.logs.NetworkOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.crypto.KeyGenerator

/** The network log's writer, which orders a request's two writes in the logs' one order (design D14 of sub-project 6). */
@OptIn(ExperimentalCoroutinesApi::class)
class NetworkLogWriterTest {
    private val dao = FakeLogDao()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val store = LogStore(dao, AesGcmFieldCipher { key }, clock = { 1_000_000_000_000L }, dispatcher = Dispatchers.Unconfined)

    @Test
    fun aRequestsEndWaitsForItsStartsEntryAndThenCompletesIt() = runTest {
        val writer = NetworkLogWriter(store, backgroundScope)
        val gate = CompletableDeferred<Unit>()
        launch(start = CoroutineStart.UNDISPATCHED) { store.inOrder { gate.await() } }

        writer.started(started("api.example.com")).finished(ended("api.example.com"))
        runCurrent()
        assertEquals(0, dao.rows.size)

        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf(ended("api.example.com")), store.network().map { it.event })
        assertEquals(listOf(false), dao.rows.map { it.open })
    }

    // Design 9.7 of sub-project 7: a start takes its turn before started() returns, so a request that started before
    // "delete history" is deleted with it, its end writes nothing, and a request that starts after it stays.
    @Test
    fun aRequestThatStartedBeforeTheHistoryWasDeletedGoesWithItAndOneThatStartedAfterStays() = runTest {
        val writer = NetworkLogWriter(store, backgroundScope)
        val gate = CompletableDeferred<Unit>()
        launch(start = CoroutineStart.UNDISPATCHED) { store.inOrder { gate.await() } }
        val before = writer.started(started("before.example.com"))
        val deletion = launch(start = CoroutineStart.UNDISPATCHED) { store.inOrder { dao.deleteAll() } }

        gate.complete(Unit)
        deletion.join()
        before.finished(ended("before.example.com"))
        writer.started(started("after.example.com")).finished(ended("after.example.com"))
        runCurrent()

        assertEquals(listOf(ended("after.example.com")), store.network().map { it.event })
    }

    @Test
    fun aStartThatCouldNotBeWrittenFailsItsEndOnceAndWritesNothing() {
        val failures = CopyOnWriteArrayList<Throwable>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, error -> failures += error })
        dao.failNextInsert = true

        NetworkLogWriter(store, scope).started(started("api.example.com")).finished(ended("api.example.com"))

        assertEquals(listOf("the disk is full"), failures.map { it.message })
        assertEquals(0, dao.rows.size)
    }

    // LogStore's promise: its encryption runs on its own dispatcher, also when the writer's scope has the same dispatcher,
    // so that a request started on the main thread never waits there for the Keystore.
    @Test
    fun aStartEncryptsOffTheThreadOfItsCaller() = runBlocking {
        val threads = CopyOnWriteArrayList<Thread>()
        val cipher = AesGcmFieldCipher { key.also { threads += Thread.currentThread() } }
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { io ->
            val store = LogStore(dao, cipher, clock = { 1_000_000_000_000L }, dispatcher = io)
            val scope = CoroutineScope(SupervisorJob() + io)

            NetworkLogWriter(store, scope).started(started("api.example.com"))
            scope.coroutineContext.job.children.toList().joinAll()

            assertEquals(setOf(withContext(io) { Thread.currentThread() }), threads.toSet())
            assertEquals(1, dao.rows.size)
        }
    }

    private fun started(host: String) = NetworkEvent("GET", host, "/", null, null, outcome = NetworkOutcome.RUNNING)

    private fun ended(host: String) = NetworkEvent("GET", host, "/", 0, 10, 200, NetworkOutcome.COMPLETED, durationMillis = 5)
}
