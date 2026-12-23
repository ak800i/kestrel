package dev.kestrel.screen.act

import dev.kestrel.screen.model.ScrollMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScrollTraceTest {
    @Test
    fun theGestureSumsTheListsDeltasAndKeepsItsLastRange() {
        val trace = ScrollTrace(1254)
        trace.record(292, 26, 17, 25)
        trace.record(28, 26, 17, 25)
        assertEquals(ScrollMotion(320, 1254, 26, 17, 25), trace.motion())
    }

    @Test
    fun aReversalOrAnInconsistentRangeInvalidatesTheWholeGesture() {
        for (bad in listOf(ScrollMotion(-1, 904), ScrollMotion(1, 904, 27, 4, 14), ScrollMotion(1, 904, 26, 2, 14))) {
            val trace = ScrollTrace(904)
            trace.record(186, 26, 3, 12)
            trace.record(bad.delta, bad.count, bad.first, bad.last)
            trace.record(210, 26, 4, 14)
            assertNull(trace.motion())
        }
    }
}
