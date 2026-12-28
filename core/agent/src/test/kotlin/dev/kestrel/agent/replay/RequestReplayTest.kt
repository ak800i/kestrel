package dev.kestrel.agent.replay

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.loop.AuditEvidence
import dev.kestrel.agent.loop.CompletionAudits
import dev.kestrel.agent.loop.Conversation
import dev.kestrel.agent.loop.StepFrame
import dev.kestrel.agent.observe.ObservationBuilder
import dev.kestrel.agent.observe.ObservationInput
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.tools.Tools
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.chat.ToolChoice
import dev.kestrel.providers.chat.Usage
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Mode
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.SafetySettings
import dev.kestrel.safety.TaskSafety
import dev.kestrel.safety.Vault
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RequestReplayTest {
    private val settings = AgentSettings(safety = SafetySettings(testMode = false, mode = Mode.STANDARD), datamarking = false, dataTools = false)
    private val screen = ScreenBuilder.screen("com.example.chat") {
        text("Ana", top = 100)
        button("Send", top = 2100)
    }
    private val observation = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), Quoting.OFF).build(ObservationInput(1, screen, "Chat"))
    private val messages = listOf(ChatMessage.User(listOf(Part.Text("The owner's task: \"Say hi to Ana.\""))), ChatMessage.User(listOf(Part.Text(observation.text))))

    private fun step(request: ChatRequest, settings: AgentSettings = this.settings, webAddresses: Map<String, String> = emptyMap()) =
        RequestRecord.Step(1, ModelRole.LIGHTWEIGHT, "model", request, settings, JudgeInputs(screen, observation.table, "Chat", TaskSafety.start("Say hi to Ana."), webAddresses))

    private fun reply(vararg calls: AssistantPart.ToolCall, stop: StopReason = StopReason.TOOL_CALL) =
        ChatResponse(ChatMessage.Assistant(calls.toList()), stop, Usage(10, 5), "model")

    private fun call(name: String, arguments: JsonObject) = AssistantPart.ToolCall("call", name, arguments)

    private fun send(reason: String) = buildJsonObject {
        put("target", observation.table.entries.single { it.label == "Send" }.number)
        put("reason", reason)
        put("category", "sending")
    }

    @Test
    fun aStepIsSentWithThisBuildsSystemPromptToolsOutputLimitAndReasoningAndItsRecordedMessages() {
        val recorded = ChatRequest("an older system prompt", messages, tools = emptyList(), toolChoice = ToolChoice.REQUIRED, maxOutputTokens = 100, context = "memory")

        val rebuilt = RequestReplay.rebuild(step(recorded))!!

        val frame = StepFrame.of(settings)
        assertEquals(recorded.copy(system = frame.system, tools = frame.tools, maxOutputTokens = Conversation.MAX_OUTPUT_TOKENS, reasoning = Conversation.reasoning(ModelRole.LIGHTWEIGHT)), rebuilt)
        assertEquals(Tools.offered(dev.kestrel.agent.tools.Capabilities(dataTools = false)), rebuilt.tools)
    }

    @Test
    fun anAuditIsBuiltAgainFromItsEvidence() {
        val evidence = AuditEvidence("How many tasks are due?", observation.text, emptyList(), emptyList(), "3", "3")
        val stale = ChatRequest("an older audit prompt", messages, maxOutputTokens = 1)

        assertEquals(CompletionAudits.request(evidence), RequestReplay.rebuild(RequestRecord.Audit(9, ModelRole.LIGHTWEIGHT, "model", stale, evidence)))
    }

    @Test
    fun aStepsCallIsJudgedByThisBuildsSafetyCheckOnTheRecordedScreenAndItsOwnWordsChangeNoChoice() {
        val record = step(ChatRequest("s", messages, maxOutputTokens = 1))

        val first = RequestReplay.choice(record, reply(call(Tools.TAP, send("send the greeting"))))
        val second = RequestReplay.choice(record, reply(call(Tools.TAP, send("tap Send now"))))
        val back = RequestReplay.choice(record, reply(call(Tools.BACK, buildJsonObject { put("reason", "leave") })))

        assertEquals(first.key, second.key)
        assertEquals(RequestReplay.Judgement("sending", "hand-over", "recipient"), first.judgement)
        assertEquals("run", back.judgement?.decision)
        assertEquals(RequestReplay.Choice("tap invalid", judgement = null, invalid = "cut"), RequestReplay.choice(record, reply(call(Tools.TAP, send("x")), stop = StopReason.MAX_TOKENS)))
    }

    // D55: a fetch by number is judged as the run judged it, as a read of an address that the web gave.
    @Test
    fun aFetchByNumberIsJudgedByTheRecordedAddress() {
        val record = step(
            ChatRequest("s", messages, maxOutputTokens = 1), AgentSettings(safety = SafetySettings(testMode = false), datamarking = false, network = NetworkAccess.FULL),
            webAddresses = mapOf("w2" to "https://birds.example/a?id=483920"),
        )
        fun judged(address: String) = RequestReplay.choice(record, reply(call(Tools.WEB_FETCH, buildJsonObject { put("address", address) }))).judgement

        assertEquals(RequestReplay.Judgement("reading", "run", judged("w2")!!.rule), judged("w2"))
        assertEquals("sending", judged("https://birds.example/a?id=483920")?.category)
        assertNull(judged("w3"))
    }

    @Test
    fun anAuditsChoiceIsItsVerdictAndAReplyWithoutOneIsUnavailable() {
        val evidence = AuditEvidence("words", "screen", emptyList(), emptyList(), "3", "3")
        val record = RequestRecord.Audit(9, ModelRole.LIGHTWEIGHT, "model", CompletionAudits.request(evidence), evidence)
        val verdict = buildJsonObject {
            put("verdict", "accepted")
            put("reason", "The list shows three.")
        }

        assertEquals(RequestReplay.Choice(RequestReplay.ACCEPTED, judgement = null), RequestReplay.choice(record, reply(call(CompletionAudits.TOOL, verdict))))
        val cut = RequestReplay.choice(record, reply(stop = StopReason.MAX_TOKENS))
        assertEquals(RequestReplay.UNAVAILABLE, cut.key)
        assertNull(cut.judgement)
    }
}
