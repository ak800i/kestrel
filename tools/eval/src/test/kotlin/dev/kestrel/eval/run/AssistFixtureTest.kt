package dev.kestrel.eval.run

import dev.kestrel.customization.gate.GateResult
import dev.kestrel.customization.gate.WriteGate
import dev.kestrel.customization.memory.MemoryFormat
import dev.kestrel.customization.memory.MemoryRead
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The repository's `assist` fixture (main spec 22.9.2), read by Kestrel's own formats. */
class AssistFixtureTest {
    // The tests run in tools/eval, so the repository's fixtures are two folders up.
    private val fixtures = File("../../eval/customizations")

    // Spec 22.9.2 (plan 8E): assist's memory file is read as Kestrel reads it, passes the write gate, and names the suite's keys.
    @Test
    fun assistsMemoryFileHoldsTheSuitesAliases() {
        val bytes = File(fixtures, "assist/memory/owner.md").readBytes()
        val read = MemoryFormat.read("memory/owner.md", bytes) as MemoryRead.Used

        assertEquals(setOf("home", "Saved Messages"), read.entries.mapNotNull { it.key }.toSet())
        assertEquals(GateResult.Passes, WriteGate().check("memory/owner.md", bytes))
    }
}
