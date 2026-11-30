package dev.kestrel.agent.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.InvalidKind
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.profiles.ModelRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class TurnEventTest {
    private val run = "0123456789abcdef0123456789abcdef"
    private val words = "Ana Petrović 4111"
    private val usage = TokenUsage(input = 1_000, output = 50, cacheRead = 500, cacheWrite = 0, reasoning = 0, estimated = false)

    // One of each kind, every text holding the owner's words.
    private val events: List<TurnEvent> = listOf(
        TurnEvent.RunStarted(run, RunKind.ROUTINE, RunCause.COMMAND, "Copilot", "light", "versatile", routine = words),
        TurnEvent.RunInput(run, listOf(InputPart(InputPartKind.RECORDS, words), InputPart(InputPartKind.TASK, words), InputPart(InputPartKind.FIRST_OBSERVATION, words))),
        TurnEvent.RequestSent(run, 1, 1, ModelRole.LIGHTWEIGHT, "light", shrunk = listOf(0), leftOut = 1),
        TurnEvent.ResponseReceived(
            run, 1, 900, words, ThinkingKind.SUMMARY, words, listOf(ModelCall("call-1", "say", Json.parseToJsonElement("""{"text":"$words"}""").jsonObject)),
            UnusableCall(InvalidKind.BAD_JSON, words), StopReason.TOOL_CALL, usage, 0.1, 0.001, costEstimated = false, hidden = true,
        ),
        TurnEvent.RequestFailed(run, 2, RequestFailures.of(ProviderError.Timeout)),
        TurnEvent.CallDecided(run, "call-1", 1, "tap", "sending", DecisionKind.CONFIRM, words, DecisionAnswer.YES),
        TurnEvent.ResultSent(run, "call-1", 1, 1, "tap", CallStatus.DONE, words, words, screenshot = false, actionMillis = 120),
        TurnEvent.MessageSent(run, 1, MessageKind.STEERING, words),
        TurnEvent.RunEnded(run, EndReason.FINISHED, handedToAgent = false, requests = 1, steps = 1, millis = 2_000, credits = 0.1, usage = usage),
    )

    // Spec 22.2.2 and 13.5: an event's text form names kinds, ids and counts, never a word of the owner's or the screen's.
    @Test
    fun everyEventPrintsOnlyKindsIdsAndCounts() {
        for (event in events) {
            val printed = event.toString()
            assertFalse(printed, printed.contains("Ana") || printed.contains("4111"))
        }
    }

    // The conversation stores each event as JSON that names its type, and reads it back as it was.
    @Test
    fun everyEventReadsBackFromItsJsonWhichNamesItsType() {
        val types = events.map { Json.encodeToJsonElement(TurnEvent.serializer(), it).jsonObject.getValue("type").jsonPrimitive.content }

        assertEquals(
            listOf("run-started", "run-input", "request-sent", "response-received", "request-failed", "call-decided", "result-sent", "message-sent", "run-ended"),
            types,
        )
        for (event in events) assertEquals(event, Json.decodeFromString(TurnEvent.serializer(), Json.encodeToString(TurnEvent.serializer(), event)))
    }

    // Spec 22.2.2: the first request after the system prompt follows from the run's input alone.
    @Test
    fun aRunInputGivesItsFirstRequestsContextAndMessages() {
        val input = TurnEvent.RunInput(
            run,
            listOf(
                InputPart(InputPartKind.TEST_MODE, "Test mode is on."),
                InputPart(InputPartKind.RECORDS, "This conversation so far:"),
                InputPart(InputPartKind.TASK, "The owner's task: \"Read my SMS\""),
                InputPart(InputPartKind.FIRST_OBSERVATION, "Observation 1 · App: Messages"),
            ),
        )

        assertEquals("Test mode is on.\n\nThis conversation so far:", input.context)
        assertEquals(
            listOf(
                ChatMessage.User(listOf(Part.Text("The owner's task: \"Read my SMS\""))),
                ChatMessage.User(listOf(Part.Text("Observation 1 · App: Messages"))),
            ),
            input.messages,
        )
        assertNull(TurnEvent.RunInput(run, input.parts.filterNot { it.kind.inContext }).context)
    }
}
