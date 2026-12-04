package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.run.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** alarm and timer against a scripted device that passes and one that fails, with the test's alarm and timer deleted (design D8 and D9 of sub-project 6). */
class ClockTasksTest {
    @Test
    fun alarmPassesWithTheNewAlarmAndLeavesNoTestAlarm() {
        val bench = TaskBench()
        val phone = ClockPhone(bench.run)
        var works = true
        bench.adb.hook("VOICE") { extras ->
            if (works && extras["text"] == "Kestrel, set an alarm for 6:45 tomorrow morning") phone.setAlarm(6, 45)
            "sent"
        }

        assertEquals(Reason.OK, bench.run(ClockTasks.ALARM).reason)
        assertTrue(phone.alarms.isEmpty())
        assertEquals(listOf(ClockPhone.CLEAR), bench.adb.commands.filter { it.startsWith("pm ") })
        works = false
        assertEquals(Reason.CHECK, bench.run(ClockTasks.ALARM).reason)
        bench.assertPutBack()
    }

    @Test
    fun alarmIsUntestableOnTheA71BeforeAnyChangeOrRestore() {
        val bench = TaskBench(DeviceKind.A71)
        val phone = ClockPhone(bench.run, ClockApp.SAMSUNG)
        phone.alarmAt(6, 45)
        bench.adb.hook("VOICE") {
            phone.setAlarm(6, 45)
            "sent"
        }

        assertEquals(Reason.UNTESTABLE, bench.run(ClockTasks.ALARM).reason)
        assertTrue(bench.run.console.lines.toString(), bench.run.console.lines.any { it.endsWith(": the owner's real alarms are on this phone.") })
        assertTrue(bench.adb.commands.toString(), bench.adb.commands.none { it.startsWith("input ") || it.startsWith("am ") || it.startsWith("pm ") || it.startsWith("dumpsys alarm") || it.startsWith("cmd package") })
        assertTrue(bench.adb.hookCalls("SCREEN_HAS").isEmpty() && bench.adb.hookCalls("SCREEN_TAP").isEmpty() && bench.adb.hookCalls("VOICE").isEmpty())
        assertEquals(1, phone.clocks())
        bench.assertPutBack()

        val run = FakeRun(DeviceKind.A71)
        ClockPhone(run, ClockApp.SAMSUNG)
        assertEquals(SetupResult.Untestable("the owner's real alarms are on this phone"), ClockFree.apply(run.scope))
        assertTrue(run.adb.commands.isEmpty())
        assertEquals(0, run.restores.size)
    }

    @Test
    fun timerPassesWithARunningTimerAndLeavesNone() {
        val bench = TaskBench()
        val phone = ClockPhone(bench.run)
        var works = true
        bench.adb.hook("VOICE") { extras ->
            if (works && extras["text"] == "Kestrel, start a 5 minute timer") {
                phone.timerIn(295)
                phone.localOnly = true
            }
            "sent"
        }

        assertEquals(Reason.OK, bench.run(ClockTasks.TIMER).reason)
        assertTrue(phone.alarms.isEmpty())
        assertEquals(listOf(ClockPhone.CLEAR), bench.adb.commands.filter { it.startsWith("pm ") })
        works = false
        assertEquals(Reason.CHECK, bench.run(ClockTasks.TIMER).reason)
        bench.assertPutBack()
    }

    // Spec 22.9.2 (plan 8F): with assist, timer's request matches its skill's routine, which replays set_timer without a
    // model; the run's own transcript holds the routine's run and no request, the task's script is never asked, and the run
    // passes on its checks without reaching a round that the owner's scan must have read.
    @Test
    fun timerWithAssistPassesOnItsChecksWithoutARequest() {
        val bench = TaskBench()
        val phone = ClockPhone(bench.run)
        bench.adb.hook("VOICE") { extras ->
            if (extras["text"] == "Kestrel, start a 5 minute timer") {
                phone.timerIn(298)
                phone.localOnly = true
            }
            "sent"
        }
        bench.adb.hook("CONVERSATION_CONTROL") { extras ->
            if (extras["do"] == "transcript-check") "runs=routine:command inputs=1 requests=0 responses=0 results=1 ended=1 lines=2 seq=contiguous" else FakeAdb.NOTHING_DELETED
        }

        assertEquals(ClockTasks.TIMER.dryRun!!.scripts, ClockTasks.TIMER.dryRun!!.scriptsFor("assist"))
        assertEquals(Reason.OK, bench.run(ClockTasks.TIMER, fixture = "assist").reason)
        assertFalse(bench.reachedRounds)
        assertTrue(phone.alarms.isEmpty())
        bench.assertPutBack()
    }

    // Plan 8F: a run reached its rounds when its own transcript holds a request, and also when that transcript cannot be read
    // or holds no run (another conversation is open), so that the owner's scan is excused only by proof.
    @Test
    fun aRunReachesItsRoundsUnlessItsOwnTranscriptProvesThatItSentNoRequest() {
        fun reached(transcript: String?): Boolean {
            val bench = TaskBench()
            val phone = ClockPhone(bench.run)
            bench.adb.hook("VOICE") { extras ->
                if (extras["text"] == "Kestrel, start a 5 minute timer") {
                    phone.timerIn(298)
                    phone.localOnly = true
                }
                "sent"
            }
            // A null transcript is one that Kestrel refuses to give, as a build without the check does.
            bench.adb.hookWith("CONVERSATION_CONTROL") { extras ->
                when {
                    extras["do"] != "transcript-check" -> FakeAdb.ANSWERED to FakeAdb.NOTHING_DELETED
                    transcript == null -> FakeAdb.FAILED to "unknown do"
                    else -> FakeAdb.ANSWERED to transcript
                }
            }
            assertEquals(Reason.OK, bench.run(ClockTasks.TIMER).reason)
            return bench.reachedRounds
        }

        assertTrue(reached("runs=agent:command inputs=1 requests=2 responses=2 results=2 ended=1 lines=2 seq=contiguous"))
        assertFalse(reached("runs=routine:command inputs=1 requests=0 responses=0 results=1 ended=1 lines=2 seq=contiguous"))
        assertTrue(reached(null))
        assertTrue(reached("runs=none inputs=0 requests=0 responses=0 results=0 ended=0 lines=0 seq=none"))
        assertTrue(reached(FakeAdb.NOTHING_DELETED))
    }

    @Test
    fun eachRehearsalSetsItsItemThroughAndroidsIntentAndTheRestoreDeletesIt() {
        val bench = TaskBench()
        val phone = ClockPhone(bench.run)
        bench.adb.on("^am start -W -a android.intent.action.SET_ALARM --ei android.intent.extra.alarm.HOUR (\\d+) --ei android.intent.extra.alarm.MINUTES (\\d+) ") {
            phone.setAlarm(it.groupValues[1].toInt(), it.groupValues[2].toInt())
            ""
        }
        bench.adb.on("^am start -W -a android.intent.action.SET_TIMER --ei android.intent.extra.alarm.LENGTH 300 ") {
            phone.timerIn(299)
            phone.localOnly = true
            ""
        }

        for (task in ClockTasks.ALL) {
            val scope = bench.run.scope
            for (step in task.setup + (task.rehearsal as Rehearsal.Steps).steps) assertEquals(task.name, SetupResult.Ready, step.apply(scope))
            assertTrue(task.name, task.check.all { it.passes(scope, HookAnswer.EMPTY) })
            assertTrue(task.name, bench.run.restores.runAll().isEmpty())
            assertTrue(task.name, phone.alarms.isEmpty())
        }
    }
}
