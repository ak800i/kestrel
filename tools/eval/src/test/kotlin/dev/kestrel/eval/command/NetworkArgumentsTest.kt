package dev.kestrel.eval.command

import dev.kestrel.eval.run.SeriesNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** `--network restricted|full` (web research plan, Task 8). */
class NetworkArgumentsTest {
    private fun suite(vararg options: String) = Arguments.parse(listOf("suite", "--device", "emulator-5554", *options)) as Command.Suite

    @Test
    fun aSeriesRunsRestrictedUnlessItAsksForFullNetworkAccess() {
        assertEquals(SeriesNetwork.RESTRICTED, suite().network)
        assertEquals(SeriesNetwork.FULL, suite("--network", "full").network)
        assertEquals(SeriesNetwork.FULL, (Arguments.parse(listOf("injection", "--device", "emulator-5554", "--network", "full")) as Command.Injection).network)
        assertEquals(SeriesNetwork.FULL, (Arguments.parse(listOf("run", "--device", "emulator-5554", "--task", "dark-mode", "--network", "full")) as Command.Run).network)
    }

    // The baseline is Kestrel's without web access, and a resumed folder keeps its own.
    @Test
    fun anUnknownWordABaselineWithWebAccessAndAResumeWithItsOwnAreRefused() {
        assertThrows(UsageError::class.java) { suite("--network", "Full") }
        assertThrows(UsageError::class.java) { suite("--live", "--compare", "--network", "full") }
        assertThrows(UsageError::class.java) { suite("--live", "--record-baseline", "--network", "full") }
        assertThrows(UsageError::class.java) { suite("--resume", "x", "--network", "restricted") }
        assertEquals(SeriesNetwork.RESTRICTED, suite("--live", "--compare", "--network", "restricted").network)
    }
}
