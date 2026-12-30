package dev.kestrel.eval.task

import dev.kestrel.eval.hook.HookAnswer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The time that `wait-until` names (main spec 16.5): soon, a whole minute, and one that the run must not come before. */
class WaitTasksTest {
    private val run = FakeRun()
    private val none = HookAnswer("")

    private fun clock(time: String) = run.adb.on("^date \\+%T$") { time }

    @Test
    fun theTimeIsOneToTwoMinutesAheadAndTheRunMayNotEndBeforeIt() {
        clock("14:31:20")
        SoonTime.apply(run.scope)
        assertEquals("14:33", run.scope.values.time)

        clock("14:32:59")
        assertFalse(SoonTime.passes(run.scope, none))
        clock("14:33:00")
        assertTrue(SoonTime.passes(run.scope, none))
    }

    @Test
    fun midnightBetweenThemChangesNothing() {
        clock("23:58:30")
        SoonTime.apply(run.scope)
        assertEquals("00:00", run.scope.values.time)
        assertFalse(SoonTime.passes(run.scope, none))
        clock("00:00:04")
        assertTrue(SoonTime.passes(run.scope, none))
    }
}
