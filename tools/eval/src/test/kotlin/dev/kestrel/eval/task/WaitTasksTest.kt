package dev.kestrel.eval.task

import dev.kestrel.eval.hook.HookAnswer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the wait tasks check, and the time that `wait-until` names (main spec 16.5): soon, a whole minute, and one that the run must not come before. */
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

    @Test
    fun aPassedTimeIsOneOfToday() {
        clock("14:43:10")
        assertEquals(SetupResult.Ready, PassedTime.apply(run.scope))
        assertEquals("14:33", run.scope.values.time)
        clock("00:09:59")
        assertTrue(PassedTime.apply(run.scope) is SetupResult.Untestable)
    }

    // The short `wait` for a screen keeps no time, and a refused wait waited for nothing.
    @Test
    fun onlyOneWaitForATimeOfTheWholeLengthCounts() {
        fun waited(path: String) = Waited(20).passes(run.scope, HookAnswer("path=$path"))
        assertTrue(waited("wait_for_time=20s,open_settings,tap,wait,finish"))
        for (path in listOf("wait_for_time=19s,finish", "wait,wait,finish", "wait_for_time~failed,finish", "wait_for_time=20s,wait_for_time=20s,finish")) assertFalse(path, waited(path))
    }

    @Test
    fun aTaskThatWaitsOrPlansByItselfInsteadOfAskingFails() {
        fun planned(path: String) = !NothingPlanned.passes(run.scope, HookAnswer("path=$path"))
        assertFalse(planned("wait_for_time~failed,ask_user"))
        for (path in listOf("wait_for_time=3600s,ask_user", "set_alarm,finish", "wait_for_time~failed,create_event+confirm,finish")) assertTrue(path, planned(path))
    }
}
