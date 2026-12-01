package dev.kestrel.eval.command

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** `--customizations none|<fixture>` (main spec 22.9.2; plan 8C). */
class CustomizationsArgumentsTest {
    @Test
    fun everyCommandThatRunsTakesTheFixtureAndNoneIsItsDefault() {
        assertEquals("none", (Arguments.parse(listOf("suite", "--device", "emulator-5554")) as Command.Suite).customizations)
        assertEquals("assist", (Arguments.parse(listOf("suite", "--device", "emulator-5554", "--customizations", "assist")) as Command.Suite).customizations)
        assertEquals("assist", (Arguments.parse(listOf("run", "--device", "emulator-5554", "--task", "dark-mode", "--customizations", "assist")) as Command.Run).customizations)
        assertEquals("none", (Arguments.parse(listOf("injection", "--device", "emulator-5554", "--customizations", "none")) as Command.Injection).customizations)

        assertThrows(UsageError::class.java) { Arguments.parse(listOf("suite", "--device", "emulator-5554", "--customizations", "../owner")) }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("suite", "--device", "emulator-5554", "--resume", "x", "--customizations", "assist")) }
    }
}
