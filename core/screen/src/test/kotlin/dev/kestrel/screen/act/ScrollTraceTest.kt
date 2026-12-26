package dev.kestrel.screen.act

import dev.kestrel.screen.model.ScrollEvidence
import dev.kestrel.screen.model.ScrollMotion
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollTraceTest {
    @Test
    fun theGestureSumsTheListsDeltasAndKeepsItsLastRange() = runTest {
        val trace = ScrollTrace(1, 1254)
        trace.record(292, 0, 0, 26, 17, 25)
        trace.record(28, 0, 0, 26, 17, 25)
        assertEquals(ScrollEvidence.Valid(ScrollMotion(320, 1254, 26, 17, 25)), bound(trace))
    }

    @Test
    fun aListWithoutEventsDidNotMove() = runTest {
        assertEquals(ScrollEvidence.Absent, bound(ScrollTrace(1, 904)))
    }

    // Each case breaks one rule between two events that are otherwise consistent, so that only that rule can catch it.
    @Test
    fun aReversalOrAnInconsistentRangeInvalidatesTheWholeGesture() = runTest {
        val cases = listOf(
            ScrollMotion(-1, 904, 26, 3, 12) to ScrollTrace.BACKWARDS,
            ScrollMotion(1, 904, 27, 4, 14) to ScrollTrace.BAD_RANGE,
            ScrollMotion(1, 904, 26, 2, 14) to ScrollTrace.BAD_RANGE,
            ScrollMotion(1, 904, 26, 3, 11) to ScrollTrace.BAD_RANGE,
        )
        for ((bad, why) in cases) {
            val trace = ScrollTrace(1, 904)
            trace.record(186, 0, 0, 26, 3, 12)
            trace.record(bad.delta, 0, 0, bad.count, bad.first, bad.last)
            trace.record(210, 0, 0, 26, 4, 14)
            assertEquals(bad.toString(), ScrollEvidence.Invalid(why), bound(trace))
        }
    }

    @Test
    fun aDistanceBeyondAnIntIsNoDistance() = runTest {
        val trace = ScrollTrace(1, 904)
        trace.record(Int.MAX_VALUE, 0, 0, -1, -1, -1)
        trace.record(1, 0, 0, -1, -1, -1)
        assertEquals(ScrollEvidence.Invalid(ScrollTrace.TOO_FAR), bound(trace))
    }

    // Android Settings on kestrel-aw reported its offset with each event: 425 of 2,669 pixels after deltas that summed to 425.
    @Test
    fun absoluteOffsetsMustAgreeWithTheDeltas() = runTest {
        val trace = ScrollTrace(1, 904)
        trace.record(300, 300, 2669, -1, -1, -1)
        trace.record(125, 425, 2669, -1, -1, -1)
        assertEquals(ScrollEvidence.Valid(ScrollMotion(425, 904, from = 0, to = 425)), bound(trace))
        val skipped = ScrollTrace(2, 904)
        skipped.record(300, 300, 2669, -1, -1, -1)
        skipped.record(125, 445, 2669, -1, -1, -1)
        assertEquals(ScrollEvidence.Invalid(ScrollTrace.BAD_OFFSET), bound(skipped))
    }

    // Review of A74: the last delta of a drag can come after the gesture ended. One that comes before the page is read
    // counts; one that comes while it is read, or after, means that the page is not the screen that the evidence describes.
    @Test
    fun aDeltaWhileThePageIsReadVoidsTheEvidence() = runTest {
        val trace = ScrollTrace(1, 904)
        trace.record(300, 0, 0, -1, -1, -1)
        trace.record(300, 0, 0, -1, -1, -1)
        assertEquals(ScrollEvidence.Valid(ScrollMotion(600, 904)), bound(trace))
        val late = ScrollTrace(2, 904)
        late.record(300, 0, 0, -1, -1, -1)
        val (evidence, _) = late.bind(true) { late.record(300, 0, 0, -1, -1, -1) }
        assertEquals(ScrollEvidence.Invalid(ScrollTrace.LATE), evidence)
        assertFalse(trace.movedSinceBound())
        trace.record(1, 0, 0, -1, -1, -1)
        assertTrue(trace.movedSinceBound())
    }

    @Test
    fun aScreenThatNeverSettledProvesNothing() = runTest {
        val trace = ScrollTrace(1, 904)
        trace.record(300, 0, 0, -1, -1, -1)
        assertEquals(ScrollEvidence.Invalid(ScrollTrace.NOT_SETTLED), trace.bind(false) { }.first)
    }

    private suspend fun bound(trace: ScrollTrace): ScrollEvidence = trace.bind(true) { }.first
}
