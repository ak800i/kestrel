package dev.kestrel.app.debug

import dev.kestrel.customization.folder.PickResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The picks that the debug picker may open (plan 8D, the fix round after Task 11, M3). */
class DebugPicksTest {
    private val pick = PickResult("content://tree/x", null, read = true, write = true, persistable = true)

    // A session's close forgets its request: the picker no longer opens for it, and a result that returns later runs nothing.
    @Test
    fun aForgottenRequestOpensNoPickerAndALateResultRunsNothing() = runBlocking {
        var ran = false
        val asked = DebugPicks.expect("session:forgotten", "Documents/KestrelEval/x") { ran = true }
        assertNotNull(DebugPicks.pending(asked.request, asked.generation))

        DebugPicks.forget(asked.request)
        DebugPicks.deliver(asked.request, asked.generation, pick) { throw AssertionError("nothing failed", it) }

        assertNull(DebugPicks.pending(asked.request, asked.generation))
        assertFalse(ran)
    }

    // A consumer that fails is reported, never thrown into the picker's lifecycle scope, where it would end Kestrel's
    // process; a cancellation is still thrown.
    @Test
    fun aConsumersFailureIsReportedAndACancellationIsThrown() = runBlocking {
        val failures = mutableListOf<Throwable>()
        val failing = DebugPicks.expect("session:failing", "Documents/KestrelEval/y") { throw SecurityException("no grant") }

        DebugPicks.deliver(failing.request, failing.generation, pick) { failures += it }

        assertEquals(1, failures.size)
        assertTrue(failures.single() is SecurityException)
        val cancelled = DebugPicks.expect("session:cancelled", "Documents/KestrelEval/z") { throw CancellationException("cancelled") }
        assertThrows(CancellationException::class.java) {
            runBlocking { DebugPicks.deliver(cancelled.request, cancelled.generation, null) { failures += it } }
        }
        assertEquals(1, failures.size)
    }
}
