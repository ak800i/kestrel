package dev.kestrel.app.agent

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.app.conversation.GoalNoticeProbe
import dev.kestrel.app.goal.GoalTexts
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.screen.model.ScreenTree
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/**
 * A task's wait for a time on a test AVD (main spec 11.7): the clock, the screen's turn, a real touch, another app in front,
 * the screen that turns off and Android's alarm. The scripted model asks for the wait and then ends the task, so its second
 * request is the moment when the task went on. The AVDs have no lock screen, so waking the screen unlocks it.
 */
@RunWith(AndroidJUnit4::class)
class WaitForTimeDeviceTest {
    @get:Rule
    val screen = ScreenServiceRule()

    private val conversations = AgentTests.graph.conversations
    private val fail = call("fail", null, null, null, "reason" to "I stop here.")

    @Before
    fun start() {
        VoiceTests.assumeEmulator()
        AgentTests.start()
    }

    @After
    fun stop() {
        wake()
        AgentTests.stop()
        screen.shell("input keyevent KEYCODE_HOME")
    }

    @Test
    fun twentySecondsAreKeptAlsoWhenTheOwnerTouchesTheScreen() {
        val model = free(waitFor("seconds" to 20))
        AgentTests.run("wait 20 seconds, then stop", model)
        awaitWaiting()
        val started = SystemClock.elapsedRealtime()
        assertEquals("Waiting 20 seconds", conversations.view.value.waiting)
        assertFalse(AgentTests.graph.screenTurns.roundHolds())

        screen.shell("input tap 540 1200")
        Thread.sleep(SETTLE_MILLIS)
        assertEquals(GoalPhase.WAITING, conversations.view.value.goal)
        assertEquals(1, model.calls)

        awaitCalls(model, 2, 40_000)
        val took = SystemClock.elapsedRealtime() - started
        assertTrue("The wait took $took ms", took in 19_000L..30_000L)
    }

    @Test
    fun aWaitThatEndsWhileTheScreenIsOffGoesOnAfterTheUnlock() {
        val now = LocalTime.now()
        val end = now.plusMinutes(if (now.second < 40) 1 else 2).truncatedTo(ChronoUnit.MINUTES)
        val model = free(waitFor("clock" to end.toString()))
        AgentTests.run("at $end stop", model)
        awaitWaiting()
        assertTrue(conversations.view.value.waiting.orEmpty().startsWith("Waiting until "))

        screen.shell("input keyevent KEYCODE_SLEEP")
        // Android lets it be exact for its listener, not for a permission, which the debug build has and a release has not.
        assertTrue(alarm(), alarm().contains("exactAllowReason=listener"))
        Thread.sleep(ChronoUnit.MILLIS.between(LocalTime.now(), end) + SETTLE_MILLIS)
        assertEquals(GoalPhase.WAITING, conversations.view.value.goal)
        assertEquals(1, model.calls)

        wake()
        awaitCalls(model, 2, 30_000)
    }

    @Test
    fun afterTheWaitTheTasksAppIsInFrontAgain() {
        val scripted = ScriptedModel(listOf(call("open_settings", null, null, null, "page" to "display", "reason" to "Opening the display settings"), waitFor("seconds" to 20), fail))
        val model = HeldModel(scripted).also { model -> repeat(3) { model.release() } }
        AgentTests.run("open the display settings, wait 20 seconds, then stop", model)
        awaitWaiting()
        val app = front()

        screen.shell("am start -W -a android.intent.action.SHOW_ALARMS")
        check(VoiceTests.waitUntil(10_000) { front() != app }) { "The other app did not come to the front" }
        assertEquals(GoalPhase.WAITING, conversations.view.value.goal)

        awaitCalls(model, 3, 40_000)
        assertEquals(app, front())
        assertTrue(AgentTests.read(scripted).contains("The owner used another app meanwhile"))
    }

    @Test
    fun goOnNowEndsTheWaitByVoice() {
        val model = free(waitFor("seconds" to 600))
        AgentTests.run("wait ten minutes, then stop", model)
        awaitWaiting()

        AgentTests.say("Kestrel, go on now")

        awaitCalls(model, 2, 15_000)
    }

    @Test
    fun theNotificationShowsTheWaitAndItsGoOnNowEndsIt() {
        val model = free(waitFor("seconds" to 600))
        AgentTests.run("wait ten minutes, then stop", model)
        awaitWaiting()
        val notice = GoalNoticeProbe.await("the wait") { it.title.orEmpty().startsWith("Waiting until ") }
        assertEquals(listOf(GoalTexts.STOP, GoalTexts.GO_ON, GoalTexts.OPEN), notice.actions)

        GoalNoticeProbe.press(GoalTexts.GO_ON)

        awaitCalls(model, 2, 15_000)
    }

    @Test
    fun stopEndsTheTaskDuringItsWait() {
        val model = free(waitFor("seconds" to 600))
        val command = AgentTests.run("wait ten minutes, then stop", model)
        awaitWaiting()

        AgentTests.say("Kestrel, stop")

        assertEquals(EndReason.CANCELLED, AgentTests.ended(command, 15_000).report.end)
        assertEquals(1, model.calls)
        check(VoiceTests.waitUntil(5_000) { alarm().isEmpty() }) { "The wait's alarm outlived the task" }
    }

    private fun waitFor(time: Pair<String, Any?>) = call("wait_for_time", null, null, null, time)

    // The model answers at once: the wait and then the end.
    private fun free(wait: JsonObject) = HeldModel(ScriptedModel(listOf(wait, fail))).also { model -> repeat(2) { model.release() } }

    private fun awaitWaiting() {
        check(VoiceTests.waitUntil(30_000) { conversations.view.value.goal == GoalPhase.WAITING }) { "The task does not wait: ${conversations.view.value}" }
    }

    private fun awaitCalls(model: HeldModel, calls: Int, millis: Long) {
        check(VoiceTests.waitUntil(millis) { model.calls == calls }) { "The model did not get request $calls: ${conversations.view.value}" }
    }

    // The wait's alarm as Android lists it while it is pending, or nothing; the list's history names it otherwise.
    private fun alarm(): String =
        screen.shell("dumpsys alarm").lines().map { it.trim() }.dropWhile { it != "tag=*walarm*:kestrel:wait" }.take(ALARM_LINES).joinToString("\n")

    private fun front(): String? = ScreenTree.frontWindow(runBlocking { screen.session.snapshots.current() }.snapshot)?.packageName

    private fun wake() {
        screen.shell("input keyevent KEYCODE_WAKEUP")
        screen.shell("wm dismiss-keyguard")
    }

    private companion object {
        const val SETTLE_MILLIS = 3_000L
        const val ALARM_LINES = 3
    }
}
