package dev.kestrel.agent.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.loop.RunContext
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.InvalidKind
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.profiles.ModelRole
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnEventTest {
    private val run = "0123456789abcdef0123456789abcdef"
    private val words = "Ana Petrović 4111"
    private val usage = TokenUsage(input = 1_000, output = 50, cacheRead = 500, cacheWrite = 0, reasoning = 0, estimated = false)

    // One of each kind, every text holding the owner's words.
    private val events: List<TurnEvent> = listOf(
        TurnEvent.RunStarted(run, RunKind.ROUTINE, RunCause.COMMAND, "Copilot", "light", "versatile", routine = words),
        TurnEvent.RunInput(run, listOf(InputPart(InputPartKind.RECORDS, words), InputPart(InputPartKind.TASK, words), InputPart(InputPartKind.FIRST_OBSERVATION, words))),
        TurnEvent.RequestSent(
            run, 1, 4, ModelRole.LIGHTWEIGHT, "light", shrunk = listOf(0, 1), leftOut = 1, leftOutSteps = listOf(2), budget = 272_000, budgetChosen = true,
            compactedAt = 272_000,
        ),
        TurnEvent.ResponseReceived(
            run, 1, 900, words, ThinkingKind.SUMMARY, words, listOf(ModelCall("call-1", "say", Json.parseToJsonElement("""{"text":"$words"}""").jsonObject)),
            UnusableCall(InvalidKind.BAD_JSON, words), StopReason.TOOL_CALL, usage, 0.1, 0.001, costEstimated = false, hidden = true,
        ),
        TurnEvent.RequestFailed(run, 2, RequestFailure.of(ProviderError.Timeout)),
        TurnEvent.CallDecided(run, "call-1", 1, "tap", "sending", DecisionKind.CONFIRM, words, DecisionAnswer.YES),
        TurnEvent.ResultSent(run, "call-1", 1, 1, "tap", CallStatus.DONE, words, words, screenshot = false, actionMillis = 120),
        TurnEvent.MessageSent(run, 1, MessageKind.STEERING, words),
        TurnEvent.RunEnded(run, EndReason.FINISHED, handedToAgent = false, requests = 1, steps = 1, workMillis = 2_000, elapsedMillis = 2_500, credits = 0.1, usage = usage),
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

    // One rule joins a context's parts: the request's context is the text that the run's input gives back, and a run's
    // context holds only the context's parts.
    @Test
    fun aRunsContextIsTheTextThatItsInputGivesBack() {
        val parts = listOf(InputPart(InputPartKind.TEST_MODE, "Test mode is on."), InputPart(InputPartKind.FACTS, "Facts"))
        val input = TurnEvent.RunInput(run, parts + InputPart(InputPartKind.TASK, "Task") + InputPart(InputPartKind.FIRST_OBSERVATION, "Observation 1"))

        assertEquals(input.context, RunContext.of(parts)!!.text.text)
        assertNull(RunContext.of(emptyList()))
        assertThrows(IllegalArgumentException::class.java) { RunContext.of(listOf(InputPart(InputPartKind.TASK, "Task"))) }
    }

    // Plan 8A: events are stored, so their form is fixed words of their own, never a name in the code that a rename would
    // change. These literals are the stored form; each must still read as the same event.
    @Test
    fun everyEventReadsFromItsFixedStoredForm() {
        val usage = """{"input":1000,"output":50,"cacheRead":500,"cacheWrite":0,"reasoning":0,"estimated":false}"""
        val stored = listOf(
            """{"type":"run-started","run":"$run","kind":"routine","cause":"command","provider":"Copilot","lightweight":"light","versatile":"versatile","routine":"$words"}""",
            """{"type":"run-input","run":"$run","parts":[{"kind":"records","text":"$words"},{"kind":"task","text":"$words"},{"kind":"first-observation","text":"$words"}]}""",
            """{"type":"request-sent","run":"$run","request":1,"step":4,"role":"lightweight","model":"light","shrunk":[0,1],"leftOut":1,"leftOutSteps":[2],""" +
                """"budget":272000,"budgetChosen":true,"compactedAt":272000}""",
            """{"type":"response-received","run":"$run","request":1,"latencyMillis":900,"text":"$words","thinking":"summary","summary":"$words",""" +
                """"calls":[{"id":"call-1","name":"say","arguments":{"text":"$words"}}],"unusable":{"kind":"bad-json","text":"$words"},"stop":"tool-call",""" +
                """"usage":$usage,"credits":0.1,"usd":0.001,"costEstimated":false,"hidden":true}""",
            """{"type":"request-failed","run":"$run","request":2,"failure":"timeout"}""",
            """{"type":"call-decided","run":"$run","call":"call-1","request":1,"tool":"tap","category":"sending","decision":"confirm","text":"$words","answer":"yes"}""",
            """{"type":"result-sent","run":"$run","call":"call-1","request":1,"step":1,"tool":"tap","status":"done","line":"$words","body":"$words","screenshot":false,"actionMillis":120}""",
            """{"type":"message-sent","run":"$run","afterStep":1,"kind":"steering","text":"$words"}""",
            """{"type":"run-ended","run":"$run","end":"finished","handedToAgent":false,"requests":1,"steps":1,"workMillis":2000,"elapsedMillis":2500,"credits":0.1,"usage":$usage}""",
        )

        assertEquals(stored, events.map { Json.encodeToString(TurnEvent.serializer(), it) })
        assertEquals(events, stored.map { Json.decodeFromString(TurnEvent.serializer(), it) })
    }

    // Plan 8C: guidance that arrived and the input's references are stored by their fixed words, and an input stored before
    // plan 8C, without references, reads back with none.
    @Test
    fun guidanceThatArrivedAndTheInputsReferencesAreStoredAndReadBack() {
        val reference = GuidanceReference("instructions/apps/org.telegram.messenger.instructions.md", "r1")
        val arrived = TurnEvent.GuidanceArrived(run, 3, "The owner's instructions (x):\n  y", listOf(reference))
        val input = TurnEvent.RunInput(run, listOf(InputPart(InputPartKind.STANDING, "s"), InputPart(InputPartKind.TASK, "t")), listOf(reference))

        val stored = listOf(arrived, input).map { Json.encodeToString(TurnEvent.serializer(), it) }

        assertTrue(stored[0].startsWith("""{"type":"guidance-arrived","run":"$run","afterStep":3,"""))
        assertTrue(stored[1].contains(""""kind":"standing""""))
        assertEquals(listOf(arrived, input), stored.map { Json.decodeFromString(TurnEvent.serializer(), it) })
        val older = """{"type":"run-input","run":"$run","parts":[{"kind":"task","text":"t"}]}"""
        assertEquals(emptyList<GuidanceReference>(), (Json.decodeFromString(TurnEvent.serializer(), older) as TurnEvent.RunInput).references)
        assertEquals("GuidanceArrived(run=$run, afterStep=3, text=${arrived.text.length}, references=1)", arrived.toString())
    }

    // Plan 8A: every kind that an event stores has a fixed word of its own, its own enums' and those of the modules below
    // alike, and a name in the code is not read as one.
    @Test
    fun everyKindThatAnEventStoresHasAFixedWordOfItsOwn() {
        pinned(serializer<RunKind>(), RunKind.entries, RunKind.AGENT to "agent", RunKind.ROUTINE to "routine")
        pinned(
            serializer<RunCause>(), RunCause.entries, RunCause.COMMAND to "command", RunCause.RESUME_LIMIT to "resume-limit",
            RunCause.RESUME_INTERRUPTION to "resume-interruption", RunCause.RESUME_RESTART to "resume-restart", RunCause.ROUTINE_FAILED to "routine-failed",
        )
        pinned(
            serializer<InputPartKind>(), InputPartKind.entries, InputPartKind.STANDING to "standing", InputPartKind.TEST_MODE to "test-mode",
            InputPartKind.RECORDS to "records", InputPartKind.FACTS to "facts", InputPartKind.ROUTE_NOTES to "route-notes",
            InputPartKind.GUIDANCE to "guidance", InputPartKind.TASK to "task", InputPartKind.FIRST_OBSERVATION to "first-observation",
        )
        pinned(serializer<ThinkingKind>(), ThinkingKind.entries, ThinkingKind.NONE to "none", ThinkingKind.SUMMARY to "summary", ThinkingKind.UNREADABLE to "unreadable")
        pinned(
            serializer<DecisionKind>(), DecisionKind.entries,
            DecisionKind.RUN to "run", DecisionKind.CONFIRM to "confirm", DecisionKind.HAND_OVER to "hand-over", DecisionKind.BLOCK to "block",
        )
        pinned(
            serializer<DecisionAnswer>(), DecisionAnswer.entries, DecisionAnswer.YES to "yes", DecisionAnswer.NO to "no",
            DecisionAnswer.TIMEOUT to "timeout", DecisionAnswer.INTERRUPTED to "interrupted", DecisionAnswer.COVERED to "covered",
            DecisionAnswer.CANCELLED to "cancelled",
        )
        pinned(
            serializer<CallStatus>(), CallStatus.entries, CallStatus.DONE to "done", CallStatus.FAILED to "failed", CallStatus.REFUSED to "refused",
            CallStatus.NOT_RUN to "not-run", CallStatus.INVALID to "invalid", CallStatus.CANCELLED to "cancelled",
        )
        pinned(
            serializer<MessageKind>(), MessageKind.entries, MessageKind.STEERING to "steering", MessageKind.RESUMED to "resumed",
            MessageKind.REPROMPT to "reprompt", MessageKind.STUCK_SWITCH to "stuck-switch", MessageKind.STEPS_LEFT to "steps-left",
        )
        pinned(
            serializer<RequestFailure>(), RequestFailure.entries,
            RequestFailure.UNAUTHORIZED to "unauthorized", RequestFailure.SIGN_IN_EXPIRED to "sign-in-expired",
            RequestFailure.SIGN_IN_SWITCHED_OFF to "sign-in-switched-off", RequestFailure.CREDENTIAL_UNAVAILABLE to "credential-unavailable",
            RequestFailure.RATE_LIMITED to "rate-limited", RequestFailure.SERVER_ERROR to "server-error", RequestFailure.TIMEOUT to "timeout",
            RequestFailure.UNREACHABLE to "unreachable", RequestFailure.NOT_ALLOWED to "not-allowed",
            RequestFailure.LOCAL_NETWORK_NOT_ALLOWED to "local-network-not-allowed", RequestFailure.QUOTA_OR_POLICY to "quota-or-policy",
            RequestFailure.BAD_REQUEST to "bad-request", RequestFailure.BAD_CREDENTIAL to "bad-credential", RequestFailure.MALFORMED to "malformed",
            RequestFailure.of(ProviderError.ModelUnavailable) to "model-unavailable", RequestFailure.CANCELLED to "cancelled",
        )
        pinned(
            EndReasonWords, EndReason.entries, EndReason.FINISHED to "finished", EndReason.UNVERIFIED to "unverified",
            EndReason.FAILED_BY_MODEL to "failed-by-model", EndReason.CANCELLED to "cancelled", EndReason.DECLINED to "declined",
            EndReason.HAND_OVER_EXPIRED to "hand-over-expired", EndReason.STOPPED_AT_LIMIT to "stopped-at-limit",
            EndReason.PAUSED_AT_LIMIT to "paused-at-limit", EndReason.INTERRUPTED to "interrupted", EndReason.STUCK to "stuck",
            EndReason.INVALID_CALLS to "invalid-calls", EndReason.PROVIDER to "provider", EndReason.NO_PROFILE to "no-profile",
            EndReason.NO_SCREEN to "no-screen", EndReason.AGENT_FREE to "agent-free", EndReason.PAUSED_TOO_LONG to "paused-too-long",
            EndReason.TEST_MODE to "test-mode", EndReason.CONTEXT_TOO_SMALL to "context-too-small", EndReason.MODEL_UNUSABLE to "model-unusable",
            EndReason.KESTREL_ERROR to "kestrel-error", EndReason.NOT_RESPONDING to "not-responding",
        )
        pinned(
            StopReasonWords, StopReason.entries, StopReason.END to "end", StopReason.TOOL_CALL to "tool-call",
            StopReason.MAX_TOKENS to "max-tokens", StopReason.FILTERED to "filtered", StopReason.OTHER to "other",
        )
        pinned(
            InvalidKindWords, InvalidKind.entries, InvalidKind.ARGUMENTS_NOT_OBJECT to "arguments-not-object",
            InvalidKind.UNKNOWN_TOOL to "unknown-tool", InvalidKind.MISSING_ARGUMENT to "missing-argument",
            InvalidKind.NO_ACTION to "no-action", InvalidKind.BAD_JSON to "bad-json",
        )
        pinned(ModelRoleWords, ModelRole.entries, ModelRole.LIGHTWEIGHT to "lightweight", ModelRole.VERSATILE to "versatile")
    }

    // Plan 8B: the run's choice and its cost's unit have fixed words of their own, and the events that plan 8A's builds
    // stored without them, without a request's model name or without a run's models, read with their defaults.
    @Test
    fun theChoiceAndTheCostUnitHaveFixedWordsAndEarlierEventsReadWithoutThem() {
        pinned(serializer<RunChoice>(), RunChoice.entries, RunChoice.AUTO to "auto", RunChoice.PINNED to "pinned", RunChoice.FELL_BACK to "fell-back")
        pinned(serializer<CostUnit>(), CostUnit.entries, CostUnit.CREDITS to "credits", CostUnit.DOLLARS to "dollars", CostUnit.TOKENS to "tokens")
        val usage = """{"input":1,"output":1,"cacheRead":0,"cacheWrite":0,"reasoning":0,"estimated":false}"""

        val started = Json.decodeFromString(
            TurnEvent.serializer(),
            """{"type":"run-started","run":"$run","kind":"agent","cause":"command","provider":"Copilot","lightweight":"light","versatile":"versatile"}""",
        ) as TurnEvent.RunStarted
        val sent = Json.decodeFromString(
            TurnEvent.serializer(),
            """{"type":"request-sent","run":"$run","request":1,"step":1,"role":"lightweight","model":"light"}""",
        ) as TurnEvent.RequestSent
        val ended = Json.decodeFromString(
            TurnEvent.serializer(),
            """{"type":"run-ended","run":"$run","end":"finished","handedToAgent":false,"requests":1,"steps":1,"workMillis":2000,"elapsedMillis":2500,"credits":0.1,"usage":$usage}""",
        ) as TurnEvent.RunEnded

        assertEquals(RunChoice.AUTO to CostUnit.CREDITS, started.choice to started.cost)
        assertNull(sent.name)
        assertEquals(emptyList<String>(), ended.models)
    }

    // A call that was open when its task ended takes its status from how the task ended, each end on purpose.
    @Test
    fun anOpenCallTakesItsStatusFromHowItsTaskEnded() {
        assertEquals(CallStatus.DONE, CallStatus.atEnd(EndReason.FINISHED))
        assertEquals(CallStatus.REFUSED, CallStatus.atEnd(EndReason.TEST_MODE))
        assertEquals(CallStatus.REFUSED, CallStatus.atEnd(EndReason.AGENT_FREE))
        assertEquals(CallStatus.CANCELLED, CallStatus.atEnd(EndReason.HAND_OVER_EXPIRED))
        assertEquals(CallStatus.FAILED, CallStatus.atEnd(EndReason.STUCK))
        assertEquals(CallStatus.FAILED, CallStatus.atEnd(null))
    }

    private fun <E : Enum<E>> pinned(serializer: KSerializer<E>, entries: List<E>, vararg words: Pair<E, String>) {
        assertEquals(entries.toSet(), words.map { it.first }.toSet())
        for ((value, word) in words) {
            assertEquals(JsonPrimitive(word), Json.encodeToJsonElement(serializer, value))
            assertEquals(value, Json.decodeFromString(serializer, "\"$word\""))
        }
        val name = entries.first().name
        if (words.none { it.second == name }) assertThrows(SerializationException::class.java) { Json.decodeFromString(serializer, "\"$name\"") }
    }
}
