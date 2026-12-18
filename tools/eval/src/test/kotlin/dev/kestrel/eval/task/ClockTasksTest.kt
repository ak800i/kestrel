package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.run.Reason
import dev.kestrel.eval.run.ScriptInstaller
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
        // The day on which the run's alarm rings: tomorrow (the 24th), today (the 23rd), as Android's alarm intent alone sets
        // an alarm whose time is still ahead today (plan 9A), or none.
        var rings: Int? = 24
        bench.adb.hook("VOICE") { extras ->
            if (extras["text"] == "Kestrel, set an alarm for 23:45 tomorrow") rings?.let { phone.alarmAt(23, 45, day = it) }
            "sent"
        }

        assertEquals(Reason.OK, bench.run(ClockTasks.ALARM).reason)
        assertTrue(phone.alarms.isEmpty())
        assertEquals(listOf(ClockPhone.CLEAR), bench.adb.commands.filter { it.startsWith("pm ") })
        rings = 23
        assertEquals(Reason.CHECK, bench.run(ClockTasks.ALARM).reason)
        rings = null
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
    // model; the run's conversations hold the routine's run and no request, and the run passes on its checks without
    // reaching a round that the owner's scan must have read. Its script fails at once, so only the replay can pass (review
    // I2 of Task 9).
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
            when (extras["do"]) {
                "requests-begin" -> FakeAdb.LEDGER_BEGUN
                "requests-check" -> "conversations=1 requests=0 withoutRuns=0 owner=0 unreadable=0"
                else -> FakeAdb.NOTHING_DELETED
            }
        }

        val scripts = ClockTasks.TIMER.dryRun!!.scriptsFor("assist")
        assertEquals(listOf("timer-assist.json"), scripts)
        val replies = Json.parseToJsonElement(ScriptInstaller.resource(scripts.single())).jsonArray
        assertEquals(listOf("fail"), replies.map { it.jsonObject.getValue("tool").jsonPrimitive.content })
        assertEquals(Reason.OK, bench.run(ClockTasks.TIMER, fixture = "assist").reason)
        assertFalse(bench.reachedRounds)
        assertTrue(phone.alarms.isEmpty())
        bench.assertPutBack()
    }

    // Recheck of fix 89 (plan 8F): with assist, a timer run whose request does not replay the routine reaches its rounds,
    // where the model gets assist's script for timer, which fails at once, so the run fails even with the timer set; a
    // script that set the timer, as timer.json does, would pass without the routine. The fake Kestrel ends its run as the
    // installed script's first reply says.
    @Test
    fun timerWithAssistFailsWhenItsRunReachesItsRounds() {
        val bench = TaskBench()
        val phone = ClockPhone(bench.run)
        bench.adb.hook("VOICE") { extras ->
            if (extras["text"] == "Kestrel, start a 5 minute timer") phone.timerIn(298)
            "sent"
        }
        bench.adb.hook("AGENT_SCRIPT") { extras ->
            if (extras["clear"] == "true") return@hook "script=none"
            val installed = Json.parseToJsonElement(java.nio.file.Files.readString(bench.run.scope.work.resolve("task.json"))).jsonArray
            val first = installed.first().jsonObject.getValue("tool").jsonPrimitive.content
            bench.end = bench.end.replace("end=FINISHED", if (first == "fail") "end=FAILED_BY_MODEL" else "end=FINISHED")
            "script=installed replies=${installed.size}"
        }
        bench.adb.hook("CONVERSATION_CONTROL") { extras ->
            when (extras["do"]) {
                "requests-begin" -> FakeAdb.LEDGER_BEGUN
                "requests-check" -> "conversations=1 requests=1 withoutRuns=0 owner=0 unreadable=0"
                else -> FakeAdb.NOTHING_DELETED
            }
        }

        val line = bench.run(ClockTasks.TIMER, fixture = "assist")

        assertTrue(bench.end, bench.end.contains("end=FAILED_BY_MODEL"))
        assertTrue(line.reason != Reason.OK)
        assertTrue(bench.reachedRounds)
        assertTrue(phone.alarms.isEmpty())
        bench.assertPutBack()
    }

    // Behaviour 11 of plan 8I, Task 5 (change 14): with assist, timer passes only by its routine's replay, so its checks hold
    // SentNoRequest and a run whose ledger shows a request fails on them, dry and live; with none they do not, and the same
    // run passes.
    @Test
    fun timersChecksWithAssistHoldSentNoRequestAndWithNoneTheyDoNot() {
        assertTrue(SentNoRequest in ClockTasks.TIMER.checksFor("assist"))
        assertFalse(SentNoRequest in ClockTasks.TIMER.checksFor("none"))
        assertEquals(ClockTasks.TIMER.check, ClockTasks.TIMER.checksFor("none"))

        fun run(fixture: String, live: Boolean): Reason {
            val bench = TaskBench(live = live)
            val phone = ClockPhone(bench.run)
            bench.adb.hook("VOICE") { extras ->
                if (extras["text"] == "Kestrel, start a 5 minute timer") {
                    phone.timerIn(298)
                    phone.localOnly = true
                }
                "sent"
            }
            bench.adb.hook("CONVERSATION_CONTROL") { extras ->
                when (extras["do"]) {
                    "requests-begin" -> FakeAdb.LEDGER_BEGUN
                    "requests-check" -> "conversations=1 requests=1 withoutRuns=0 owner=0 unreadable=0"
                    else -> FakeAdb.NOTHING_DELETED
                }
            }
            return bench.run(ClockTasks.TIMER, fixture).reason.also { bench.assertPutBack() }
        }

        assertEquals(Reason.OK, run("none", live = false))
        assertEquals(Reason.OK, run("none", live = true))
        assertEquals(Reason.CHECK, run("assist", live = false))
        assertEquals(Reason.CHECK, run("assist", live = true))
    }

    // Plan 8F (review I1 of Task 9; fix 91): a run reached its rounds unless every conversation in its own ledger, which
    // Kestrel began before its first command, holds runs, could be read, saw no act of the owner's and sent no request: a
    // first conversation with requests and a last one that only replayed a routine, one without a run, one that the owner
    // acted in, one that cannot be read, none at all, a ledger that was not begun, or an answer that cannot be read all
    // count as sent.
    @Test
    fun aRunReachesItsRoundsUnlessEveryConversationOfItProvesThatItSentNoRequest() {
        fun reached(answer: String?, begun: String = FakeAdb.LEDGER_BEGUN): Boolean {
            val bench = TaskBench()
            val phone = ClockPhone(bench.run)
            bench.adb.hook("VOICE") { extras ->
                if (extras["text"] == "Kestrel, start a 5 minute timer") {
                    phone.timerIn(298)
                    phone.localOnly = true
                }
                "sent"
            }
            // A null answer is one that Kestrel refuses to give, as a build without the check does.
            bench.adb.hookWith("CONVERSATION_CONTROL") { extras ->
                when {
                    extras["do"] == "requests-begin" -> FakeAdb.ANSWERED to begun
                    extras["do"] != "requests-check" -> FakeAdb.ANSWERED to FakeAdb.NOTHING_DELETED
                    answer == null -> FakeAdb.FAILED to "unknown do"
                    else -> FakeAdb.ANSWERED to answer
                }
            }
            assertEquals(Reason.OK, bench.run(ClockTasks.TIMER).reason)
            return bench.reachedRounds
        }

        // Two conversations: the first sent requests, the last only replayed a routine.
        assertTrue(reached("conversations=2 requests=3 withoutRuns=0 owner=0 unreadable=0"))
        assertFalse(reached("conversations=1 requests=0 withoutRuns=0 owner=0 unreadable=0"))
        assertTrue(reached("conversations=2 requests=0 withoutRuns=1 owner=0 unreadable=0"))
        assertTrue(reached("conversations=1 requests=0 withoutRuns=0 owner=1 unreadable=0"))
        assertTrue(reached("conversations=1 requests=0 withoutRuns=0 owner=0 unreadable=1"))
        assertTrue(reached("conversations=0 requests=0 withoutRuns=0 owner=0 unreadable=0"))
        // An answer of the form before the ledger, and a ledger that Kestrel did not begin for the run.
        assertTrue(reached("conversations=1 requests=0 withoutRuns=0"))
        assertTrue(reached("ledger=none"))
        assertTrue(reached("conversations=1 requests=0 withoutRuns=0 owner=0 unreadable=0", begun = FakeAdb.NOTHING_DELETED))
        assertTrue(reached(null))
        assertTrue(reached(FakeAdb.NOTHING_DELETED))
    }

    @Test
    fun eachRehearsalSetsItsItemThroughAndroidsIntentAndTheRestoreDeletesIt() {
        val bench = TaskBench()
        val phone = ClockPhone(bench.run)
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
