package dev.kestrel.eval.task

import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.run.Reason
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
    fun aFiveSecondWaitAllowsOneClockTickButNotASecondOrAnExtraWait() {
        fun waited(path: String) = Waited(5).passes(run.scope, HookAnswer("path=$path"))
        assertTrue(waited("wait_for_time=4999ms,finish"))
        assertTrue(waited("wait_for_time=5001ms,finish"))
        assertFalse(waited("wait_for_time=4998ms,finish"))
        assertFalse(waited("wait_for_time=4s,finish"))
        assertFalse(waited("wait_for_time=5s,wait_for_time=1ms,finish"))
        assertFalse(NothingPlanned.passes(run.scope, HookAnswer("path=wait_for_time=4999ms,finish")))
    }

    @Test
    fun oneNotificationIsWaitedForOnceAndEveryOneNever() {
        fun once(path: String) = WaitedForNotification.passes(run.scope, HookAnswer("path=$path"))
        assertTrue(once("wait_for_notification=1501ms,finish"))
        assertTrue(once("wait_for_notification=58s,finish"))
        for (path in listOf("list_notifications,finish", "wait_for_notification~failed,finish", "wait_for_time=60s,finish", "wait_for_notification=1s,wait_for_notification=9s,finish")) assertFalse(path, once(path))

        fun never(path: String) = NoNotificationWait.passes(run.scope, HookAnswer("path=$path"))
        assertTrue(never("fail") && never("wait_for_notification~refused,fail"))
        assertFalse(never("wait_for_notification=58s,finish") || never(""))
    }

    @Test
    fun theScreenTaskRequiresOneScreenWaitAndTheNewMarker() {
        val task = checkNotNull(Catalogue.find("wait-screen")) { "missing screen task" }
        val check = task.check.single { it.wire == "waited-for-screen" }
        fun once(path: String) = check.passes(run.scope, HookAnswer("path=$path"))
        assertTrue(once("wait_for_screen=3s,finish"))
        assertFalse(once("wait_for_time=3s,finish"))
        assertFalse(once("wait_for_screen~failed,finish"))
        assertFalse(once("wait_for_screen=1s,wait_for_screen=2s,finish"))
        assertTrue(ReplyHas in task.check)
        assertEquals(Until.WAITING, (task.turns.first() as Turn.Say).until)
    }

    @Test
    fun theFixturePostsOnlyOnceTheTaskIsWaitingAndTheRestoreCancelsIt() {
        for (task in listOf("wait-message", "wait-download")) {
            val bench = TaskBench()
            var polls = 0
            bench.adb.hook("AGENT_TASK") { extras ->
                when {
                    extras["marker"] != null -> "state=done marker=1"
                    polls < 2 -> "state=running"
                    else -> "${bench.end} path=wait_for_notification=4s,finish"
                }
            }
            bench.adb.hook("AGENT_STATE") {
                assertFalse(bench.adb.commands.any { "--es marker" in it })
                val phase = if (++polls == 1) "running" else "waiting"
                "phase=$phase asking=none work=running-task handOver=none confirming=none"
            }
            assertEquals(task, Reason.OK, bench.run(Catalogue.find(task)!!).reason)
            val posts = bench.adb.commands.filter { "NotificationActivity" in it }
            assertTrue(posts.first().contains("--es marker"))
            assertEquals(task == "wait-download", "--ei progress 100" in posts.first())
            assertEquals(TestNotification.CANCEL, posts.last())
            bench.assertPutBack()
        }
    }

    @Test
    fun aTaskThatWaitsOrPlansByItselfInsteadOfAskingFails() {
        fun planned(path: String) = !NothingPlanned.passes(run.scope, HookAnswer("path=$path"))
        assertFalse(planned("wait_for_time~failed,ask_user"))
        for (path in listOf("wait_for_time=3600s,ask_user", "set_alarm,finish", "wait_for_time~failed,create_event+confirm,finish")) assertTrue(path, planned(path))
    }
}
