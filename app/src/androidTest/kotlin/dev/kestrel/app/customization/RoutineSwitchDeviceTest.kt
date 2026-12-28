package dev.kestrel.app.customization

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.memory.RoutineMaker
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.app.agent.AgentTests
import dev.kestrel.app.conversation.TypedTests
import dev.kestrel.app.debug.ConversationHooks
import dev.kestrel.app.debug.EvaluationSessions
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.app.screen.ScreenServiceRule.Companion.FIXTURES
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.devicetest.TestAvdRole
import dev.kestrel.screen.act.GlobalAction
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.testavds.AvdRole
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * A saved routine and a real switch (main spec 11.9, 1.4.1): Android's dark theme in Settings, a check box of the fixture
 * app and a Quick Settings tile. The scripted model does each task once, "save that as" saves it, and the same words then
 * replay it, once with the switch off and once with it already on, without a request to the model. Everything is typed in
 * an evaluation session with a store of its own, and each test puts back what it switched.
 */
@RunWith(AndroidJUnit4::class)
class RoutineSwitchDeviceTest {
    @get:Rule
    val screen = ScreenServiceRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph get() = TypedTests.graph
    private val sessions get() = EvaluationSessions.of(graph)
    private lateinit var session: String
    private val restores = mutableListOf<() -> Unit>()

    @Before
    fun open() {
        TestAvdRole.assumeServes(AvdRole.CLEAN)
        session = runBlocking { sessions.create(RoundOverrides.NONE) }
    }

    @After
    fun cleanUp() {
        val steps = listOf<() -> Unit>({ TypedTests.finish() }) + restores.reversed() +
            listOf({ if (::session.isInitialized) runBlocking { sessions.close(session) } }, { screen.shell("am force-stop $FIXTURES") })
        val failures = steps.mapNotNull { runCatching(it).exceptionOrNull() }
        failures.firstOrNull()?.let { throw it }
    }

    @Test
    fun turnOnDarkModeTurnsItOnAndLeavesItOn() {
        val before = night()
        assumeTrue("the night mode follows a schedule, which the test could not put back", before == "yes" || before == "no")
        restores += { screen.shell("cmd uimode night $before") }
        restores += { screen.shell("am force-stop com.android.settings") }
        check(
            request = "Turn on dark mode",
            steps = listOf(call("open_settings", null, null, null, "page" to "display", "reason" to "find the dark theme")),
            label = "Dark theme",
            turn = { on -> screen.shell("cmd uimode night ${if (on) "yes" else "no"}") },
            isOn = { night() == "yes" },
        )
    }

    @Test
    fun aCheckBoxIsCheckedAndLeftChecked() {
        check(
            request = "Check remember me",
            label = "Remember me",
            turn = { on ->
                screen.open("ViewsActivity", "Views fixture")
                if (on) press { it.label == "Remember me" && it.checkable }
            },
            isOn = { element { it.label == "Remember me" && it.checkable }.checked },
        )
    }

    @Test
    fun theFlashlightsTileIsTurnedOnAndLeftOn() {
        val before = flashlight().checked
        restores += {
            if (flashlight().checked != before) press(::isFlashlight)
            runBlocking { screen.session.actions.global(GlobalAction.DISMISS_SHADE) }
        }
        check(
            request = "Turn on the flashlight",
            label = "Flashlight",
            turn = { on -> if (flashlight().checked != on) press(::isFlashlight) },
            isOn = { flashlight().checked },
        )
    }

    // Does [request] with the model, whose taps follow [steps] with one on the switch named [label], saves it, and replays it
    // from either state. [turn] brings the switch to a state and its screen to the front.
    private fun check(request: String, steps: List<JsonObject> = emptyList(), label: String, turn: (Boolean) -> Unit, isOn: () -> Boolean) {
        val model = ScriptedModel(
            steps + listOf(
                call("tap", label, null, null, "reason" to "turn it on", "category" to "ordinary_settings"),
                call("finish", null, null, null, "summary" to "It is on.", "evidence" to listOf(mapOf("target" to mapOf("label" to label), "checked" to true))),
                call(RoutineMaker.TOOL_NAME, null, null, null, "slots" to emptyList<Any>(), "uses" to emptyList<Any>(), "phrasings" to listOf(request, "$request now", "please ${request.lowercase()}")),
            ),
        )
        turn(false)
        await("the switch is off") { !isOn() }
        TypedTests.prepare(model, requireNotNull(runBlocking { sessions.open(session) }))

        val recorded = AgentTests.ended(type(request))
        assertEquals("${recorded.report}", EndReason.FINISHED, recorded.report.end)
        await("the task turned it on") { isOn() }
        type("Save that as Switch", starts = false)
        await("Kestrel asks whether to save the routine") { graph.conversations.view.value.asking != null }
        type("yes", starts = false)
        val store = requireNotNull(runBlocking { sessions.open(session) }).store
        await("the routine is saved") { runBlocking { store.view() }.items.any { it.path.endsWith("/routine.json") } }
        assertEquals("the script is used up, so a request would fail", 0, model.left)
        val requests = model.requests.size

        for (on in listOf(false, true)) {
            turn(on)
            await("the switch is ${if (on) "on" else "off"} before the replay") { isOn() == on }
            val replayed = AgentTests.ended(type(request))
            // What a replay that stopped told the agent.
            val stopped = Regex("""failed at step [^\n]*""").find(AgentTests.read(model))?.value
            assertEquals("already on: $on, the replay stopped", null, stopped)
            assertEquals("already on: $on, ${replayed.report}", EndReason.FINISHED, replayed.report.end)
            assertEquals("already on: $on", "I ran the routine 'Switch'.", replayed.report.summary)
            assertEquals("already on: $on, requests to the model", requests, model.requests.size)
            assertEquals("already on: $on, the switch after the replay", true, isOn())
        }
    }

    // Types [words] in the session, as the conversation screen reads them, and returns the number of the command that they start.
    private fun type(words: String, starts: Boolean = true): Int {
        val before = graph.conversations.view.value.command
        val extras = Bundle().apply {
            putString("text", words)
            putString("tag", "141-" + UUID.randomUUID().toString().take(8))
            putString("session", session)
        }
        runBlocking { ConversationHooks(graph, context).run("CONVERSATION_TYPE", extras) }
        if (starts) await("the typed words start a command") { graph.conversations.view.value.command > before }
        return graph.conversations.view.value.command
    }

    private fun night(): String = screen.shell("cmd uimode night").trim().substringAfter("Night mode: ")

    private fun isFlashlight(element: ScreenElement) = element.checkable && element.label == "Flashlight"

    // The tile, in Quick Settings, which it opens when they are closed.
    private fun flashlight(): ScreenElement {
        if (runBlocking { screen.session.snapshots.current().snapshot }.elements.none(::isFlashlight)) {
            runBlocking { screen.session.actions.global(GlobalAction.QUICK_SETTINGS) }
        }
        return element(::isFlashlight)
    }

    private fun element(matches: (ScreenElement) -> Boolean): ScreenElement = runBlocking { screen.awaitElement(15_000, matches) }

    private fun press(matches: (ScreenElement) -> Boolean) {
        val before = element(matches)
        val pressed = runBlocking { screen.session.actions.tap(before.key) }
        await("the press ($pressed) changes the switch") { element(matches).checked != before.checked }
    }

    private fun await(what: String, holds: () -> Boolean) {
        val held = runBlocking { withTimeoutOrNull(20_000) { while (!holds()) delay(100) } }
        checkNotNull(held) { "Not within 20 s: $what" }
    }
}
