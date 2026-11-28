package dev.kestrel.app.listen

import dev.kestrel.voice.NativeMemory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.coroutines.EmptyCoroutineContext

/** The purge of the allocator after each close of Kestrel's speech engines (design spec, section 8.5). */
class EngineMemoryTest {
    private val reports = mutableListOf<Pair<String, Throwable>>()
    private var purges = 0
    private var failure: Throwable? = null
    private val memory = EngineMemory(
        purge = {
            purges++
            failure?.let { throw it }
            NativeMemory.Purge.ALL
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
}
