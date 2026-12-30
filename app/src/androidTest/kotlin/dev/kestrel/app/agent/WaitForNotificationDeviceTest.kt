package dev.kestrel.app.agent

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.app.screen.ScreenServiceRule.Companion.FIXTURES
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.datatools.notifications.KestrelNotificationListener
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

/**
 * A task's wait for a notification on a test AVD (main spec 11.7), with `:testapp`'s notifications: Android's own delivery,
 * a messenger's messages and a download's progress as Android gives them to a listener, real touches in another app, the
 * screen that is off, and the access that is turned off. The test puts Kestrel's notification access back as it found it.
 */
@RunWith(AndroidJUnit4::class)
class WaitForNotificationDeviceTest {
    @get:Rule
    val screen = ScreenServiceRule()

    private val conversations = AgentTests.graph.conversations
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val component by lazy { KestrelNotificationListener.component(context).flattenToString() }
    private var hadAccess = false
    private lateinit var scripted: ScriptedModel
    private val tell = call("finish", null, null, null, "summary" to "Ana is late.", "evidence" to listOf(mapOf("step" to 1)))

    @Before
    fun start() {
        VoiceTests.assumeEmulator()
        hadAccess = KestrelNotificationListener.hasAccess(context)
        screen.shell("pm grant $FIXTURES android.permission.POST_NOTIFICATIONS")
        access(true)
        AgentTests.start()
    }

    @After
    fun stop() {
        try {
            wake()
            AgentTests.stop()
        } finally {
            post("--ez cancel true")
            screen.shell("cmd notification ${if (hadAccess) "allow_listener" else "disallow_listener"} $component")
            screen.shell("input keyevent KEYCODE_HOME")
        }
    }

    // His own answer and the chat that is posted again change nothing; Ana's new message ends the wait, and he goes on touching
    // the app that he uses while Kestrel tells him.
    @Test
    fun aNewMessageIsToldWhileTheOwnerUsesAnotherApp() {
        post("--es chat Ana:hi")
        val model = held(waitFor("from" to "Ana", "app" to "Kestrel fixtures"), tell).also { it.release() }
        val command = AgentTests.run("when Ana writes, tell me", model)
        awaitWaiting()
        assertTrue(conversations.view.value.waiting.orEmpty().startsWith("Waiting for a message from Ana in Kestrel fixtures, until "))
        post("--es chat Ana:hi|:ok")
        screen.shell("am start -W -a android.intent.action.SHOW_ALARMS")
        Thread.sleep(SETTLE_MILLIS)
        val his = front()
        assertEquals(GoalPhase.WAITING, conversations.view.value.goal)

        // The activity that posts closes at once, so his app is in front again.
        post("--es chat Ana:hi|:ok|Mila:hello|Ana:late")
        awaitCalls(model, 2)
        check(VoiceTests.waitUntil(5_000) { front() == his }) { "His app is not in front" }
        screen.shell("input tap 540 1200")
        Thread.sleep(SETTLE_MILLIS)
        assertEquals("his touch interrupts nothing", GoalPhase.ACTING, conversations.view.value.goal)
        repeat(2) { model.release() }

        assertEquals(EndReason.FINISHED, AgentTests.ended(command, 15_000).report.end)
        assertEquals("Kestrel left him his app", his, front())
        val read = AgentTests.read(scripted)
        assertTrue("Ana: late" in read)
        assertFalse("Mila: hello" in read || "Ana: hi" in read)
    }

    @Test
    fun aDownloadEndsTheWaitOnlyOnceItIsFinished() {
        val model = free(waitFor("app" to "Kestrel fixtures"), tell)
        val command = AgentTests.run("wait until the download is finished, then tell me", model)
        awaitWaiting()

        for (percent in listOf(0, 40, 90)) post("--ei progress $percent")
        Thread.sleep(SETTLE_MILLIS)
        assertEquals(GoalPhase.WAITING, conversations.view.value.goal)

        post("--ei progress 100")
        assertEquals(EndReason.FINISHED, AgentTests.ended(command, 15_000).report.end)
        assertTrue("Download complete" in AgentTests.read(scripted))
    }

    @Test
    fun aMessageThatComesWhileTheScreenIsOffIsToldAfterTheUnlock() {
        val model = free(waitFor("from" to "Ana"), tell)
        val command = AgentTests.run("when Ana writes, tell me", model)
        awaitWaiting()
        screen.shell("input keyevent KEYCODE_SLEEP")
        Thread.sleep(SETTLE_MILLIS)

        post("--es chat Ana:late", wait = false)
        Thread.sleep(SETTLE_MILLIS)
        assertEquals(GoalPhase.WAITING, conversations.view.value.goal)
        assertEquals("the model is not asked on a locked phone", 1, model.calls)

        wake()
        assertEquals(EndReason.FINISHED, AgentTests.ended(command, 15_000).report.end)
    }

    @Test
    fun accessThatIsTurnedOffEndsTheWait() {
        val model = free(waitFor("from" to "Ana"), call("fail", null, null, null, "reason" to "I can't see it any more."))
        val command = AgentTests.run("when Ana writes, tell me", model)
        awaitWaiting()

        screen.shell("cmd notification disallow_listener $component")

        assertEquals(EndReason.FAILED_BY_MODEL, AgentTests.ended(command, 15_000).report.end)
        assertTrue("can no longer see the notifications" in AgentTests.read(scripted))
    }

    private fun waitFor(vararg arguments: Pair<String, Any?>) = call("wait_for_notification", null, null, null, *arguments)

    // The model whose replies wait for the test, and the one that answers at once; the check of a finish is a request too.
    private fun held(vararg replies: JsonObject) = HeldModel(ScriptedModel(replies.toList()).also { scripted = it })

    private fun free(vararg replies: JsonObject) = held(*replies).also { model -> repeat(replies.size + 1) { model.release() } }

    // No shell reads the command, so the extras hold no quotes and no spaces of their own.
    private fun post(extras: String, wait: Boolean = true) {
        screen.shell("am start ${if (wait) "-W " else ""}-n $FIXTURES/.NotificationActivity $extras")
    }

    private fun access(on: Boolean) {
        screen.shell("cmd notification ${if (on) "allow_listener" else "disallow_listener"} $component")
        check(VoiceTests.waitUntil(10_000) { KestrelNotificationListener.connected.value == on }) { "The listener did not ${if (on) "connect" else "disconnect"}" }
    }

    private fun awaitWaiting() {
        check(VoiceTests.waitUntil(30_000) { conversations.view.value.goal == GoalPhase.WAITING }) { "The task does not wait: ${conversations.view.value}" }
    }

    private fun awaitCalls(model: HeldModel, calls: Int) {
        check(VoiceTests.waitUntil(15_000) { model.calls == calls }) { "The model did not get request $calls: ${conversations.view.value}" }
    }

    private fun front(): String? = ScreenTree.frontWindow(runBlocking { screen.session.snapshots.current() }.snapshot)?.packageName

    private fun wake() {
        screen.shell("input keyevent KEYCODE_WAKEUP")
        screen.shell("wm dismiss-keyguard")
    }

    private companion object {
        const val SETTLE_MILLIS = 3_000L
    }
}
