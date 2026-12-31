package dev.kestrel.agent

import dev.kestrel.agent.goal.OpenWait
import dev.kestrel.agent.goal.ResumeCause
import dev.kestrel.agent.goal.ResumeNote
import dev.kestrel.agent.goal.Steer
import dev.kestrel.agent.goal.SteerChannel
import dev.kestrel.agent.goal.TraceEntry
import dev.kestrel.agent.loop.WaitSteps
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.CheckedLaunch
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.Gate
import dev.kestrel.agent.port.GlobalKind
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.port.TimedWait
import dev.kestrel.agent.port.WaitEnd
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.WindowKind
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `wait_for_time` in a run (spec 11.4 and 11.7): Kestrel keeps the owner's time and he keeps his phone until it comes. */
class WaitForTimeTest {
    private val stop = call("fail", null, null, null, "reason" to "Stop.")
    private val chats = Screens.chats()
    private val game = Screens.app("com.example.game", "Level 3")

    private fun seconds(seconds: Int) = call("wait_for_time", null, null, null, "seconds" to seconds)

    private fun clock(time: String) = call("wait_for_time", null, null, null, "clock" to time)

    // Both of the phone's clocks go on by [millis].
    private fun Harness.pass(millis: Long) {
        clock.elapsed += millis
        clock.time = clock.time.plusNanos(millis * 1_000_000)
    }

    // The wait goes on for its whole time and [late] more, and then [then] happens.
    private fun Harness.waitsOut(late: Long = 0, then: () -> Unit = {}) {
        owner.onWait = { wait: TimedWait ->
            pass(wait.left() + late)
            then()
            WaitEnd.TIME
        }
    }

    private fun typing(screen: ScreenSnapshot): ScreenSnapshot =
        screen.copy(windows = screen.windows + screen.windows.first().copy(id = 77, kind = WindowKind.INPUT_METHOD, packageName = "com.example.keyboard", active = false, focused = false))

    private fun Harness.waited() = goal.traces.filterIsInstance<TraceEntry.Waited>().map { it.text }

    @Test
    fun aFinishCanCiteTheClockOnlyWhenTheWaitWasKept() = runTest {
        val finish = call("finish", null, null, null, "summary" to "The time is up.", "evidence" to listOf(mapOf("step" to 1)))
        val kept = Harness(chats, listOf(clock("10:25"), finish, stop))
        kept.waitsOut()
        assertEquals(EndReason.FINISHED, kept.run("Wait until 10:25").end)

        val missed = Harness(chats, listOf(clock("10:25"), finish, stop))
        missed.owner.onWait = { wait ->
            missed.clock.time = missed.clock.time.minusHours(1)
            missed.pass(wait.left())
            WaitEnd.TIME
        }
        assertEquals(EndReason.FAILED_BY_MODEL, missed.run("Wait until 10:25").end)
    }

    @Test
    fun aTimedWaitTakesOneReplyKeepsItsTimeAndCostsNoWorkingTime() = runTest {
        val harness = Harness(chats, listOf(seconds(300), stop))
        harness.waitsOut()

        val report = harness.run("Wait 5 minutes and check again")

        assertEquals(2, harness.model.requests.size)
        assertEquals(listOf("Waiting until 10:25"), harness.owner.waits)
        assertEquals(listOf("I'll go on in 5 minutes. You can use your phone until then.", "The time is up. I'm going on."), harness.owner.said)
        assertEquals(listOf("Waited until 10:25"), harness.waited())
        assertTrue(harness.requestText(1), "waited until 10:25; go on now. It is 10:25 now." in harness.requestText(1))
        assertEquals(0, report.workMillis)
        assertEquals("the evaluation reads how long it waited", "wait_for_time=300s,fail", StepNote.wire(report.path))
        // Its record says the wait once, and not Kestrel's words about it too.
        assertTrue(harness.goal.traces.none { it is TraceEntry.Said })
        assertTrue(harness.screen.actions.isEmpty())
    }

    @Test
    fun theMeasuredWaitStartsWithItsDeadlineEvenWhenSetupTakesTime() = runTest {
        val harness = Harness(chats, listOf(seconds(20), stop))
        harness.clock.step = 1
        harness.owner.onWait = { wait ->
            harness.clock.step = 0
            val left = wait.left()
            assertTrue(left in 19_001L..19_999L)
            harness.pass(left)
            WaitEnd.TIME
        }

        assertEquals("wait_for_time=20s,fail", StepNote.wire(harness.run("Wait 20 seconds").path))
    }

    @Test
    fun thePathKeepsTheActualFractionWhenTheOwnerEndsAWaitEarly() = runTest {
        val harness = Harness(chats, listOf(seconds(20), stop))
        harness.owner.onWait = {
            harness.pass(4_999)
            WaitEnd.GO_ON
        }

        assertEquals("wait_for_time=4999ms,fail", StepNote.wire(harness.run("Wait 20 seconds").path))
    }

    // `wait` ends with the first change of the screen; an owner's time does not.
    @Test
    fun aChangeOfTheScreenDoesNotEndAShortTimedWait() = runTest {
        val harness = Harness(chats, listOf(seconds(5), stop))
        harness.screen.onSnapshot = { if (currentTime >= 0) harness.screen.current = Screens.chat("Ana Petrović", "at $currentTime") }

        harness.run("Wait 5 seconds")

        assertEquals(5_000, currentTime)
        assertTrue("too short to give the phone away", harness.owner.waits.isEmpty())
        assertTrue("at 5000" in harness.requestText(1))
    }

    @Test
    fun aTimeThatHasPassedOrIsTooFarIsNotWaitedForAndTheModelHearsWhatToDo() = runTest {
        val harness = Harness(chats, listOf(clock("10:15"), clock("18:00"), stop))

        val report = harness.run("At 10:15 open Ana's chat")

        assertEquals("wait_for_time~failed,wait_for_time~failed,fail", StepNote.wire(report.path))

        assertTrue(harness.owner.waits.isEmpty() && harness.waited().isEmpty())
        assertTrue(harness.requestText(1), "10:15 has passed today; it is 10:20 now" in harness.requestText(1))
        assertTrue("18:00 is 7 hours 40 minutes away" in harness.requestText(2))
    }

    @Test
    fun afterTheOwnerUsedAnotherAppKestrelOpensTheTasksAppAndReadsItAfresh() = runTest {
        val harness = Harness(chats, listOf(clock("10:33"), stop))
        val fresh = Screens.chats("Mila", "Ana Petrović")
        harness.screen.onOpen(fresh)
        harness.waitsOut { harness.screen.current = game }

        harness.run("At 10:33 open Ana's chat")

        assertEquals(listOf("dev.kestrel.testapp"), harness.screen.launched.map { (it as CheckedLaunch.Opens.App).packageName })
        val read = harness.requestText(1)
        assertTrue(read, "Kestrel opened \"Kestrel fixtures\" again" in read && "Mila" in read)
        assertFalse("the owner's app is not read", "Level 3" in read)
        assertEquals("It's 10:33. I'm going on.", harness.owner.said.last())
    }

    // A task that began on the home screen has no app to open, and the owner's app is not its place either.
    @Test
    fun aTaskThatHadNoAppGoesOnFromTheHomeScreen() = runTest {
        val home = Screens.app("com.example.launcher", "Apps")
        val harness = Harness(home, listOf(clock("10:33"), stop))
        harness.screen.on({ action, _ -> (action as? ScreenAction.Global)?.kind == GlobalKind.HOME }) { home }
        harness.waitsOut { harness.screen.current = game }

        harness.run("At 10:33 open Keep")

        assertFalse("Level 3" in harness.requestText(1))
        assertTrue(harness.requestText(1), "Kestrel went to the home screen" in harness.requestText(1))
    }

    @Test
    fun kestrelLetsTheOwnerFinishTypingBeforeItGoesOn() = runTest {
        val harness = Harness(chats, listOf(seconds(60), stop))
        harness.screen.onOpen(chats)
        harness.waitsOut { harness.screen.current = typing(game) }
        harness.screen.onSnapshot = { if (currentTime >= 7_000 && harness.owner.waits.isNotEmpty() && harness.owner.taken == 0) harness.screen.current = game }
        var saidAt = 0L
        harness.owner.onSay = { if ("going on" in it) saidAt = currentTime }

        harness.run("Wait a minute, then open Ana's chat")

        assertEquals(7_000, saidAt)
        assertTrue(harness.owner.asked.isEmpty())
    }

    @Test
    fun anOwnerWhoTypesOnIsAskedAndHisNoEndsTheTask() = runTest {
        val harness = Harness(chats, listOf(seconds(60), stop))
        harness.waitsOut { harness.screen.current = typing(game) }
        harness.owner.answers += Answer.No

        val report = harness.run("Wait a minute, then open Ana's chat")

        assertEquals("The time is up, and you're still typing. Should I go on now?", harness.owner.asked.single().first)
        assertEquals(EndReason.DECLINED, report.end)
        assertTrue(harness.screen.actions.isEmpty())
    }

    // The phone was locked as the time came: the wait ends with the unlock (GoalRules), and the owner hears how late it is.
    @Test
    fun aLittleLateIsSaidAndMuchTooLateIsAskedFirst() = runTest {
        val little = Harness(chats, listOf(clock("10:33"), stop))
        little.waitsOut(late = 180_000)
        little.run("At 10:33 open Ana's chat")
        assertEquals("It's 10:36, 3 minutes late. I'm going on.", little.owner.said.last())
        assertEquals(listOf("Waited until 10:33, went on at 10:36"), little.waited())
        assertTrue(little.owner.asked.isEmpty())

        val much = Harness(chats, listOf(clock("10:33"), stop))
        much.waitsOut(late = 29 * 60_000L)
        val unanswered = much.run("At 10:33 open Ana's chat")
        assertEquals("It's 11:02, 29 minutes later than planned. Should I still go on?", much.owner.asked.single().first)
        assertFalse(much.owner.said.any { "going on" in it })
        assertEquals(EndReason.PAUSED_TOO_LONG, unanswered.end)
        assertEquals(1, much.model.requests.size)

        val agreed = Harness(chats, listOf(clock("10:33"), stop))
        agreed.waitsOut(late = 29 * 60_000L)
        agreed.owner.answers += Answer.Yes
        agreed.run("At 10:33 open Ana's chat")
        assertEquals(2, agreed.model.requests.size)
    }

    @Test
    fun goOnNowEndsTheWaitEarlyWithoutMoreWords() = runTest {
        val harness = Harness(chats, listOf(clock("10:33"), stop))
        harness.owner.onWait = {
            harness.pass(60_000)
            WaitEnd.GO_ON
        }

        harness.run("At 10:33 open Ana's chat")

        assertTrue("the owner ended the wait early: go on now" in harness.requestText(1))
        assertEquals(1, harness.owner.said.size)
        assertEquals(listOf("Waited until 10:21, less than planned"), harness.waited())
    }

    // His words may change the wait or the task, so the model reads them at once, and nothing takes his phone meanwhile.
    @Test
    fun hisWordsDuringTheWaitReachTheModelWithTheTimeLeftAndHeKeepsHisApp() = runTest {
        val harness = Harness(chats, listOf(clock("10:33"), clock("10:40"), stop))
        harness.screen.onOpen(chats)
        harness.owner.onWait = {
            harness.owner.onWait = { wait ->
                harness.pass(wait.left())
                WaitEnd.TIME
            }
            harness.pass(60_000)
            harness.screen.current = game
            harness.goal.steering += Steer("Make it 10:40", SteerChannel.SPOKEN)
            WaitEnd.SPOKE
        }

        harness.run("At 10:33 open Ana's chat")

        val heard = harness.requestText(1)
        assertTrue(heard, "had 720 seconds left" in heard && "Make it 10:40" in heard)
        assertFalse("Level 3" in heard)
        assertEquals(listOf("Waiting until 10:33", "Waiting until 10:40"), harness.owner.waits)
        // The second wait ends where the task was, not in the app that he had opened.
        assertTrue("Kestrel opened \"Kestrel fixtures\" again" in harness.requestText(2))
    }

    // His words ended the wait while he used his own app. The screen that the model saw is old, so a step that needs one only
    // brings the task's app back, and the model chooses again from what it shows.
    private fun Harness.speaks(words: String = "Go down a bit") {
        screen.onOpen(Screens.chats("Mila", "Ana Petrović"))
        owner.onWait = {
            pass(60_000)
            screen.current = game
            goal.steering += Steer(words, SteerChannel.SPOKEN)
            WaitEnd.SPOKE
        }
    }

    @Test
    fun afterHisWordsNoScreenActionRunsUntilTheTasksAppIsBackAndReadAfresh() = runTest {
        val swipe = call("swipe", null, null, null, "direction" to "up", "reason" to "Going down", "category" to "reading")
        val harness = Harness(chats, listOf(seconds(300), swipe, swipe, stop))
        harness.speaks()
        val acted = mutableListOf<String?>()
        harness.screen.on({ action, before ->
            if (action !is ScreenAction.Launch) acted += before.windows.first().packageName
            false
        }) { it }

        val report = harness.run("Wait 5 minutes, then look at the list")

        assertEquals("only the second swipe ran, in the task's app", listOf<String?>("dev.kestrel.testapp"), acted)
        assertEquals("wait_for_time=60s,swipe~refused,swipe,fail", StepNote.wire(report.path))
        val back = harness.requestText(2)
        assertTrue(back, "Kestrel opened \"Kestrel fixtures\" again" in back && "Mila" in back)
        assertFalse(harness.requestText(3).contains("Level 3"))
    }

    // Looking and finishing read the screen too.
    @Test
    fun afterHisWordsNoStepReadsHisApp() = runTest {
        for (reading in listOf(
            call("wait", null, null, null, "seconds" to 1, "reason" to "Letting it load"),
            call("look_closer", null, null, null, "reason" to "Reading the picture"),
            call("finish", null, null, null, "summary" to "Done.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Ana Petrović")))),
        )) {
            val harness = Harness(chats, listOf(seconds(300), reading, stop))
            harness.speaks()
            harness.run("Wait 5 minutes, then open Ana's chat")
            val seen = harness.model.requests.indices.joinToString("\n") { harness.requestText(it) }
            assertFalse(reading.toString(), "Level 3" in seen)
            assertEquals(reading.toString(), 1, harness.screen.launched.size)
        }
    }

    // A resume or an instant command of his in between makes the run look again, but not at his app.
    @Test
    fun afterHisWordsHisPhoneStaysHisWhileTheTaskNeedsNoScreen() = runTest {
        val say = call("say", null, null, null, "text" to "Fine.")
        val events = call("list_events", null, null, null, "from" to "2026-11-24", "to" to "2026-11-24")
        val harness = Harness(chats, listOf(seconds(300), say, events, seconds(5), stop))
        harness.speaks("Tell me about today")
        harness.data.answer("list_events", DataResult.Ok(listOf(DataLine("Event 1.", emptyList()))))
        harness.owner.onSay = { if (it == "Fine.") harness.owner.gates += Gate.RESUMED }
        harness.data.onCall = {
            assertTrue("his app stays in front", harness.screen.launched.isEmpty() && harness.screen.current == game)
            harness.waitsOut()
        }

        harness.run("Wait 5 minutes, then open Ana's chat")

        assertEquals(listOf("list_events"), harness.data.calls)
        assertEquals("a short wait gives him his phone too while he still has it", 2, harness.owner.waits.size)
        assertEquals("the end of the next wait takes it back", 1, harness.screen.launched.size)
        assertFalse(harness.model.requests.indices.any { "Level 3" in harness.requestText(it) })
    }

    @Test
    fun theOwnerHearsBeforeTheWaitThatHisYesIsNeededAfterIt() = runTest {
        val harness = Harness(chats, listOf(clock("10:33"), stop))
        harness.waitsOut()

        harness.run("Send Ana a message that I'm late at 10:33")

        assertEquals("I'll go on at 10:33. You can use your phone until then. Then I'll need your yes.", harness.owner.said.first())
    }

    @Test
    fun aTaskWaitsOnlySoOften() = runTest {
        val harness = Harness(chats, List(WaitSteps.MAX_WAITS + 1) { seconds(30) } + stop)
        harness.waitsOut()

        harness.run("Check every 30 seconds")

        assertEquals(WaitSteps.MAX_WAITS, harness.owner.waits.size)
        assertTrue(WaitSteps.ENOUGH in harness.lastRequestText())
        // The first wait says how it goes; a repeated one is only shown.
        assertEquals(1, harness.owner.said.count { it.startsWith("I'll go on") })

        val long = Harness(chats, List(3) { seconds(3_600) } + stop)
        long.waitsOut()
        long.run("Check every hour")
        assertEquals("two hours in all", 2, long.owner.waits.size)
    }

    @Test
    fun aResumedTaskKnowsHowItsWaitStands() = runTest {
        suspend fun resumed(minutes: Long): String {
            val harness = Harness(chats, listOf(stop))
            val end = harness.clock.time.plusMinutes(minutes).toInstant().toEpochMilli()
            harness.run(TaskRequest(Harness.ID, "At 10:33 open Ana's chat", resume = ResumeNote(ResumeCause.RESTART, emptyList(), wait = OpenWait(end))))
            return harness.requestText(0)
        }

        assertTrue("until 10:33, which is 780 seconds away; wait for the rest first" in resumed(13))
        assertTrue("until 10:08, which was 12 minutes ago; that wait is over" in resumed(-12))
    }
}
