package dev.kestrel.app.settings

import dev.kestrel.app.R
import org.junit.Assert.assertEquals
import org.junit.Test

class LogPagesTest {
    @Test
    fun aDurationIsInMillisecondsBelowTenSecondsAndInWholeSecondsFromThere() {
        assertEquals(CountedText(R.string.log_network_millis, 9_999), durationText(9_999))
        assertEquals(CountedText(R.string.log_network_seconds, 10), durationText(10_000))
        assertEquals(CountedText(R.string.log_network_seconds, 12), durationText(12_999))
    }
}
