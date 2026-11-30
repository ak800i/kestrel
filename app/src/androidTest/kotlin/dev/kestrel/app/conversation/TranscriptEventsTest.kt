package dev.kestrel.app.conversation

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.InputPartKind
import dev.kestrel.agent.transcript.MessageKind
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.app.R
import dev.kestrel.app.agent.AgentTests
import dev.kestrel.app.agent.HeldModel
import dev.kestrel.app.conversation.screen.ConversationActivity
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.app.screen.ScreenServiceRule.Companion.FIXTURES
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.TranscriptEvent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The transcript's events on kestrel-api37 (spec 22.2 and 22.9.4; plan 8A), stored in Kestrel's own encrypted database
 * with the device's Keystore, through the same path as the owner's typed goals, with plan 5A's scripted model: a goal
 * whose first reply holds two calls and whose second has no usable call; and a goal that a touch interrupts while it
 * waits for its model, which the screen's Continue resumes in a run of its own. Each test reads only its own
 * conversation's transcript and prints no event's text; `TypedTests.finish` deletes the tests' conversations, and their
 * events with them.
 */
@RunWith(AndroidJUnit4::class)
class TranscriptEventsTest {
    @get:Rule(order = 0)
    val screen = ScreenServiceRule()

    @get:Rule(order = 1)
    val keyboard = ScreenKeyboard.rule

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<ConversationActivity>()

    private val graph get() = TypedTests.graph
    private val conversations get() = graph.conversations
    private val onIt = call("say", null, null, null, "text" to "On it.")
    private val fail = call("fail", null, null, null, "reason" to "I stop here.")

    @After
    fun stop() {
        try {
            TypedTests.finish()
        } finally {
            screen.shell("am force-stop $FIXTURES")
        }
    }

    private fun transcript(id: ConversationId): List<EventSummary> = runBlocking { graph.conversationTranscript.page(id) }

    // A run's closing events are queued without waiting for the store (plan 8A, GoalPort.lastEvents), so the transcript is
    // read once the store holds the end of each of its [ended] runs.
    private fun stored(id: ConversationId, ended: Int): List<EventSummary> {
        check(VoiceTests.waitUntil(15_000) { transcript(id).count { it.kind == EventKind.RUN_ENDED } == ended }) { "The runs' ends were not stored" }
        return transcript(id)
    }

    private fun event(id: ConversationId, seq: Long): TranscriptEvent =
        (runBlocking { graph.conversationTranscript.details(id, seq) } as EventDetails.Readable).event

    @Test
    fun aTypedGoalStoresEveryEventInOrderEncryptedWithEachResponsesUsageOnce() {
        val twice = buildJsonObject { put("calls", JsonArray(listOf(onIt, call("say", null, null, null, "text" to "Again.")))) }
        val model = ScriptedModel(listOf(twice, buildJsonObject { put("text", "Let me look.") }, fail))
        screen.open("ViewsActivity", "Views fixture")
        TypedTests.bringScreen(screen, compose)
        TypedTests.prepare(model)

        val ended = AgentTests.ended(TypedTests.send(compose, "Look at the fixture"))

        assertEquals(EndReason.FAILED_BY_MODEL, ended.report.end)
        val id = checkNotNull(conversations.view.value.id)
        val events = stored(id, ended = 1)
        assertEquals((1L..events.size).toList(), events.map { it.seq })
        assertEquals(EventKind.OWNER_LINE, events.first().kind)
        val run = events.filter { it.runId != null }
        assertEquals(listOf(EventKind.RUN_STARTED, EventKind.RUN_INPUT), run.take(2).map { it.kind })
        assertEquals(EventKind.RUN_ENDED, run.last().kind)
        assertEquals(1, run.map { it.runId }.distinct().size)
        val responses = run.filter { it.kind == EventKind.RESPONSE_RECEIVED }
        assertEquals(model.requests.size, responses.size)
        assertEquals(ended.report.credits, responses.sumOf { it.summary!!.credits!! }, 1e-9)
        val statuses = run.filter { it.kind == EventKind.RESULT_SENT }.map { it.summary!!.status }
        assertEquals(1, statuses.count { it == CallStatus.NOT_RUN })
        assertTrue(statuses.count { it == CallStatus.DONE } >= 2)
        assertEquals(listOf(MessageKind.REPROMPT), run.filter { it.kind == EventKind.MESSAGE_SENT }.map { it.summary!!.message })
        // Every event reads back whole through the device's Keystore.
        events.forEach { event(id, it.seq) }
    }

    @Test
    fun aTouchEndsTheRunWhileItWaitsAndContinueStartsARunOfItsOwnWithItsOwnInput() {
        screen.open("ViewsActivity", "Views fixture")
        TypedTests.bringScreen(screen, compose)
        val model = HeldModel(ScriptedModel(listOf(onIt, fail)))
        TypedTests.prepare(model)
        TypedTests.send(compose, "Look at the fixture")
        check(VoiceTests.waitUntil(30_000) { model.calls == 1 && !TypedTests.screenInFront(screen) }) { "The goal did not start on the fixture" }
        conversations.touched()
        check(VoiceTests.waitUntil(15_000) { conversations.view.value.goal == GoalPhase.INTERRUPTED }) { "The touch did not interrupt the goal" }
        model.release()

        TypedTests.bringScreen(screen, compose)
        compose.onNodeWithText(TypedTests.text(R.string.conversation_continue)).performClick()
        check(VoiceTests.waitUntil(30_000) { model.calls == 2 }) { "The goal did not go on" }
        model.release()
        check(VoiceTests.waitUntil(30_000) { conversations.view.value.goal == null }) { "The goal did not end" }

        val id = checkNotNull(conversations.view.value.id)
        val events = stored(id, ended = 2)
        val starts = events.filter { it.kind == EventKind.RUN_STARTED }
        assertEquals(listOf(RunCause.COMMAND, RunCause.RESUME_INTERRUPTION), starts.map { it.summary!!.cause })
        val first = events.filter { it.runId == starts[0].runId }
        assertEquals(EndReason.INTERRUPTED, first.last().summary!!.end)
        // Every request of the interrupted run got its response or failed: no step waits for ever.
        assertEquals(
            first.count { it.kind == EventKind.REQUEST_SENT },
            first.count { it.kind == EventKind.RESPONSE_RECEIVED } + first.count { it.kind == EventKind.REQUEST_FAILED },
        )
        val second = events.filter { it.runId == starts[1].runId }
        val input = (event(id, second.single { it.kind == EventKind.RUN_INPUT }.seq) as TranscriptEvent.Run).event as TurnEvent.RunInput
        assertTrue(input.parts.single { it.kind == InputPartKind.TASK }.text.startsWith("The owner's goal:"))
        assertTrue(events.indexOfFirst { it.runId == starts[1].runId } > events.indexOfLast { it.runId == starts[0].runId })
        assertEquals(EndReason.FAILED_BY_MODEL, second.last().summary!!.end)
    }
}
