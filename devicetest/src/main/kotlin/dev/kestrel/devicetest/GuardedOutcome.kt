package dev.kestrel.devicetest

import org.junit.internal.AssumptionViolatedException

/**
 * What a test that a guard wraps reports, when its body ended with a failure or passed, and the guard's own work after the
 * body failed or not (`:app`'s OwnerStoreGuard; plan 8H, Task 10's review, M2).
 */
object GuardedOutcome {
    /**
     * The throwable to throw for a body that ended with [failure] (null when it passed) and the guard's failures [after]:
     * the body's own failure, with [after] suppressed, so that no guard failure takes its place; else [after]'s first, with
     * the rest suppressed; null when there is none. A skipped body (a failed assumption) is no failure: JUnit reports
     * nothing that it suppresses, so a guard failure after it is thrown instead, with the assumption suppressed.
     */
    fun of(failure: Throwable?, after: List<Throwable>): Throwable? {
        val own = failure?.takeUnless { it is AssumptionViolatedException && after.isNotEmpty() }
        val thrown = own ?: after.firstOrNull() ?: return failure
        (after + listOfNotNull(failure)).filter { it !== thrown }.forEach(thrown::addSuppressed)
        return thrown
    }
}
