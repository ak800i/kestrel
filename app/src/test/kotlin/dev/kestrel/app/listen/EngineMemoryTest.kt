package dev.kestrel.app.listen

import dev.kestrel.voice.NativeMemory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.EmptyCoroutineContext

/** The purge of the allocator after each close of Kestrel's speech engines (design spec, section 8.5). */
class EngineMemoryTest {
    private val reports = mutableListOf<Pair<String, Throwable>>()
    private var purges = 0
    private var failure: Throwable? = null
    private var taken = NativeMemory.Purge.ALL
    private val memory = EngineMemory(
        purge = {
            purges++
            failure?.let { throw it }
            taken
        },
        context = EmptyCoroutineContext,
        report = { what, error -> reports += what to error },
    )

    @Test
    fun eachCloseIsFollowedByAPurgeWhileItIsOnAndTheHooksPurgeRunsAlsoWhileItIsOff() = runTest {
        memory.enginesClosed()
        memory.enginesClosed()
        assertEquals(2, purges)

        // Only the debug hook voice-memory turns it off, to measure what one purge returns.
        memory.purgeAfterClose = false
        memory.enginesClosed()
        assertEquals(2, purges)
        assertEquals(NativeMemory.Purge.ALL, memory.purgeNow())
        assertEquals(3, purges)
    }

    @Test
    fun aPurgeThatFailsIsReportedAndTheCloseGoesOn() = runTest {
        // Such as a missing native library: an UnsatisfiedLinkError is a LinkageError.
        failure = UnsatisfiedLinkError("libkestrel_memory.so")
        memory.enginesClosed()
        failure = IllegalStateException("The allocator failed")
        memory.enginesClosed()

        assertEquals(listOf("Releasing the engines' memory", "Releasing the engines' memory"), reports.map { it.first })
    }

    @Test
    fun aPurgeThatTheAllocatorRefusesIsReportedByAClassOfItsOwn() = runTest {
        taken = NativeMemory.Purge.REFUSED
        memory.enginesClosed()

        assertEquals("Releasing the engines' memory", reports.single().first)
        assertTrue(reports.single().second is PurgeRefusedException)
    }

    @Test
    fun releasingPurgesAfterItsBlockAlsoWhenTheBlockFailsOrItsCallerIsCancelled() = runTest {
        assertEquals("spoke", memory.releasing { "spoke" })
        assertEquals(1, purges)

        val failed = runCatching { memory.releasing { error("The voice did not load") } }
        assertTrue(failed.exceptionOrNull() is IllegalStateException)
        assertEquals(2, purges)

        val loading = CompletableDeferred<Unit>()
        val caller = launch { memory.releasing { loading.await() } }
        runCurrent()
        caller.cancel()
        runCurrent()
        assertEquals(3, purges)
    }

    @Test
    fun loadingPurgesOnlyAfterALoadThatFailedOrWhoseCallerIsCancelled() = runTest {
        assertEquals("voice", memory.loading { "voice" })
        assertEquals(0, purges)

        val failed = runCatching { memory.loading { error("The voice did not load") } }
        assertTrue(failed.exceptionOrNull() is IllegalStateException)
        assertEquals(1, purges)

        val loading = CompletableDeferred<Unit>()
        val caller = launch { memory.loading { loading.await() } }
        runCurrent()
        caller.cancel()
        runCurrent()
        assertEquals(2, purges)
    }
}
