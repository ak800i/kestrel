package dev.kestrel.devicetest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.AssumptionViolatedException
import org.junit.Test

class GuardedOutcomeTest {
    private val guard = AssertionError("the guard's work after the test failed")
    private val later = AssertionError("more of the guard's work failed")

    // Plan 8H, Task 10's review, M2: a skipped test (a failed assumption) whose guard then fails reports the guard's
    // failure, with the assumption suppressed, because JUnit reports nothing of a skipped test's suppressed failures.
    @Test
    fun aGuardsFailureAfterASkippedTestIsReportedWithTheAssumptionSuppressed() {
        val skipped = AssumptionViolatedException("the device lacks a part")

        val thrown = GuardedOutcome.of(skipped, listOf(guard, later))

        assertSame(guard, thrown)
        assertEquals(listOf(later, skipped), guard.suppressed.toList())
    }

    // A test's own failure stays the one reported, with the guard's failures suppressed; a skipped test with no guard
    // failure stays skipped, and a test that passed fails by the guard's first failure.
    @Test
    fun aTestsOwnFailureOrSkipStaysAndAPassedTestFailsByTheGuard() {
        val own = AssertionError("the test's own failure")
        val skipped = AssumptionViolatedException("the device lacks a part")

        assertSame(own, GuardedOutcome.of(own, listOf(guard)))
        assertEquals(listOf(guard), own.suppressed.toList())
        assertSame(skipped, GuardedOutcome.of(skipped, emptyList()))
        assertSame(later, GuardedOutcome.of(null, listOf(later)))
        assertNull(GuardedOutcome.of(null, emptyList()))
    }
}
