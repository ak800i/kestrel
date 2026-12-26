package dev.kestrel.eval.androidworld

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plan 9B, decision 25 (I14): termination, the final claim and the audit stay apart, and `done` is the claim's alone. */
class TaskLineTest {
    @Test
    fun doneIsTrueExactlyForAFinalClaimWhateverTheRunsTermination() {
        for (termination in END_REASONS) {
            assertTrue(termination, TaskLine("a-1", "evaluated", termination, claim = "complete", done = true).done)
            assertTrue(termination, TaskLine("a-1", "evaluated", termination, claim = "impossible", done = true).done)
            assertFalse(termination, TaskLine("a-1", "evaluated", termination, claim = "none", done = false).done)
        }
    }

    @Test
    fun anUnverifiedClaimOfCompletionWithAnUnavailableAuditIsDone() {
        val line = TaskLine("a-1", "evaluated", "UNVERIFIED", claim = "complete", audit = "unavailable", done = true)

        assertTrue(line.done)
        assertEquals("unavailable", line.audit)
    }

    @Test
    fun aReportThatTheTaskIsImpossibleIsDoneButNeverAFalseCompletion() {
        val line = TaskLine("a-1", "evaluated", "FAILED_BY_MODEL", claim = "impossible", done = true)

        assertTrue(line.done)
        assertFalse(TaskLine.falseCompletion(line.claim, score = 0.0))
        assertTrue(TaskLine.falseCompletion("complete", score = 0.0))
    }

    @Test
    fun aLineWhoseDoneDisagreesWithItsClaimOrAnUnknownClaimIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { TaskLine("a-1", "ended", "FINISHED", claim = "complete", done = false) }
        assertThrows(IllegalArgumentException::class.java) { TaskLine("a-1", "ended", "STUCK", claim = "none", done = true) }
        assertThrows(IllegalArgumentException::class.java) { TaskLine.doneOf("maybe") }
    }

    private companion object {
        // Kestrel's EndReason, by name: `:tools:eval` reads it from `agent-task`'s line and does not link core:agent.
        val END_REASONS = listOf(
            "FINISHED", "UNVERIFIED", "FAILED_BY_MODEL", "CANCELLED", "DECLINED", "HAND_OVER_EXPIRED", "STOPPED_AT_LIMIT",
            "PAUSED_AT_LIMIT", "INTERRUPTED", "STUCK", "INVALID_CALLS", "PROVIDER", "NO_PROFILE", "NO_SCREEN", "AGENT_FREE",
            "PAUSED_TOO_LONG", "TEST_MODE", "CONTEXT_TOO_SMALL", "MODEL_UNUSABLE", "KESTREL_ERROR",
        )
    }
}
