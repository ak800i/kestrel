package dev.kestrel.eval.run

import dev.kestrel.eval.task.FakeRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Android's accesses of Kestrel's file tools during a series (D56), which a later series puts back when this one dies. */
class FileToolAccessTest {
    private val run = FakeRun()
    private val modes = mutableMapOf(FileToolAccess.ALL_FILES to "ignore", FileToolAccess.INSTALLER to "default")
    private var listened = 0

    init {
        run.adb.on("^appops get .*") { command -> command.value.split(' ').first { it in modes }.let { "$it: ${modes[it]}" } }
        run.adb.on("^appops set .*") { command -> command.value.split(' ').takeLast(2).let { (op, mode) -> modes[op] = mode }; "" }
        run.adb.on("^pidof ") { modes.toString() }
    }

    private fun access(restores: Restores = run.restores) = FileToolAccess(run.device, restores, run.clock, run.scope.work) { listened++ }

    @Test
    fun theModesFromBeforeADeadSeriesComeBackAndKestrelIsWaitedForWhenItsProcessEnds() {
        // The first series dies with this, so its restores never run.
        access(FakeRun().restores).apply { start(); set(true) }
        assertEquals(setOf("allow"), modes.values.toSet())
        assertEquals(0, listened)

        val next = access().apply { start() }
        next.set(false)
        assertEquals(1, listened)
        next.set(true)
        run.restores.runAll()

        assertEquals(listOf("ignore", "default"), modes.values.toList())
        assertNull(SeriesJournal(run.scope.work).fileAccessBaseline())
    }
}
