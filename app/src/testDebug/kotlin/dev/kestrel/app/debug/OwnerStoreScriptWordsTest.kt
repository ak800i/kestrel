package dev.kestrel.app.debug

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Kestrel's words for the owner's store snapshot and `scripts\lib\DeviceGuard.ps1`'s are one (plan 8H, Task 10's review,
 * M1 and M3): the run id's pattern, the run of a snapshot that cannot be read, and what a left snapshot asks of the
 * controller, read from the script's own lines.
 */
class OwnerStoreScriptWordsTest {
    private val script = File("../scripts/lib/DeviceGuard.ps1").readText()

    @Test
    fun theScriptsRunIdPatternIsKestrels() {
        assertEquals(OwnerStoreSnapshots.RUN.pattern, variable("OwnerStoreRunPattern", '\''))
        assertEquals(OwnerStoreSnapshots.UNREADABLE, variable("OwnerStoreUnreadableRun", '\''))
    }

    @Test
    fun theScriptsLeftoverMessagesAreKestrels() {
        assertEquals(OwnerStoreSnapshots.leftover(RUN), variable("OwnerStoreLeftoverMessage", '"').replace("{0}", RUN))
        assertEquals(OwnerStoreSnapshots.leftover(OwnerStoreSnapshots.UNREADABLE), variable("OwnerStoreUnreadableMessage", '"'))
    }

    // The value of the script's one line `$name = <quote>value<quote>`: a single-quoted one holds no quote, a double-quoted
    // one also no `$` or backtick, so that PowerShell reads each as written.
    private fun variable(name: String, quote: Char): String {
        val others = if (quote == '"') "\"$`" else "'"
        val lines = Regex("^\\$$name = $quote([^$others]*)$quote$", RegexOption.MULTILINE).findAll(script).toList()
        assertEquals("one line of \$$name in DeviceGuard.ps1", 1, lines.size)
        return lines.single().groupValues[1]
    }

    private companion object {
        const val RUN = "0123456789abcdef0123456789abcdef"
    }
}
