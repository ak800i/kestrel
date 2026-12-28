package dev.kestrel.agent.loop

import dev.kestrel.agent.CallFault
import dev.kestrel.agent.CallRule
import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.observe.TableEntry
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.agent.tools.Evidence
import dev.kestrel.agent.tools.NoteDraft
import dev.kestrel.agent.tools.ParsedCall
import dev.kestrel.agent.tools.ToolArguments
import dev.kestrel.agent.tools.Tools
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.chat.InvalidKind
import dev.kestrel.providers.chat.InvalidToolCall
import dev.kestrel.providers.chat.ReasoningLevel
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.chat.ToolChoice
import dev.kestrel.providers.chat.Usage
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.safety.Category
import dev.kestrel.safety.Vault
import dev.kestrel.screen.model.IntRect
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallsTest {
    private val vault = Vault()
    private val table = ObservationTable(
        listOf(
            TableEntry(
                number = 1, key = "k1", label = "Send", shownLabel = "\"Send\"", viewLabel = "Send", className = "android.widget.Button",
                packageName = "com.viber.voip", windowId = 1, bounds = IntRect(900, 2100, 1040, 2220), editable = false,
                password = false, checkable = false, checked = false, scrollable = false, scrollAxis = null, ocr = false,
            ),
        ),
    )

    private fun tap(target: Int) = buildJsonObject {
        put("target", target)
        put("reason", "send the message")
        put("category", "sending")
    }

    private fun response(vararg parts: AssistantPart, stop: StopReason = StopReason.TOOL_CALL, invalid: InvalidToolCall? = null) =
        ChatResponse(ChatMessage.Assistant(parts.toList()), stop, Usage(10, 5), "model", invalid)

    private fun call(id: String, name: String, arguments: JsonObject) = AssistantPart.ToolCall(id, name, arguments)

    @Test
    fun theFirstCallRunsAndEveryOtherCallIsAnsweredWithoutCountingAsInvalid() {
        val reply = ToolCalls.read(response(call("a", Tools.TAP, tap(1)), call("b", Tools.BACK, buildJsonObject { put("reason", "x") })), table, vault, Quoting.OFF)

        reply as Reply.Act
        assertEquals("a", reply.callId)
        assertEquals(AgentCall.Tap(1, "send the message", Category.SENDING), reply.call)
        assertEquals(listOf(ResultText("b", Tools.BACK, Redacted.kestrel("Not run: Kestrel runs one action per step."), failed = true)), reply.notRun)
    }

    // Design D13 of sub-project 6: with datamarking, every mark in the model's arguments is a space before anything reads
    // them, and the reply keeps them in that form for the routine's record; without it, a mark is the model's own.
    @Test
    fun withDatamarkingEveryMarkInTheArgumentsIsASpaceBeforeAnythingReadsThem() {
        fun arguments(json: String) = Json.parseToJsonElement(json).jsonObject
        val finish = arguments("""{"summary": "Sent\u02C6to Ana.", "evidence": [{"target": 1}], "notes": [{"app": "Kestrel\u02C6fixtures", "note": "open \"New\u02C6chat\" → tap \"Send\""}]}""")

        val marked = ToolCalls.read(response(call("a", Tools.FINISH, finish)), table, vault, Quoting(marked = true)) as Reply.Act

        assertEquals(AgentCall.Finish("Sent to Ana.", listOf(Evidence(1, null, null)), null, listOf(NoteDraft("Kestrel fixtures", "open \"New chat\" → tap \"Send\"")), emptyList()), marked.call)
        assertEquals(arguments("""{"summary": "Sent to Ana.", "evidence": [{"target": 1}], "notes": [{"app": "Kestrel fixtures", "note": "open \"New chat\" → tap \"Send\""}]}"""), marked.arguments)
        // A run of marks becomes a run of spaces, because a field's text stays as the model wrote it.
        val contact = ToolCalls.read(response(call("b", Tools.ADD_CONTACT, arguments("""{"name": "Maple\u02C6\u02C6Heron", "number": "+1\u02C6202 555 0160"}"""))), table, vault, Quoting(marked = true))
        assertEquals(AgentCall.AddContact("Maple  Heron", "+1 202 555 0160"), (contact as Reply.Act).call)
        val plain = ToolCalls.read(response(call("c", Tools.SAY, arguments("""{"text": "a\u02C6b"}"""))), table, vault, Quoting.OFF) as Reply.Act
        assertEquals(AgentCall.Say("a\u02C6b"), plain.call)
        assertEquals(arguments("""{"text": "a\u02C6b"}"""), plain.arguments)
    }

    @Test
    fun aReplyWithTextAndNoCallGetsOneReprompt() {
        val reply = ToolCalls.read(response(AssistantPart.Text("Shall I send it?"), stop = StopReason.END), table, vault, Quoting.OFF)

        assertEquals(Reply.Invalid(emptyList(), Redacted.kestrel("Reply with exactly one tool call."), null, CallFault(CallRule.NO_CALL)), reply)
    }

    @Test
    fun aCallThatTheAdapterCouldNotUseGetsKestrelsSentenceAndNeverTheModelsText() {
        val reply = ToolCalls.read(response(stop = StopReason.END, invalid = InvalidToolCall(InvalidKind.UNKNOWN_TOOL, "delete_everything(now)")), table, vault, Quoting.OFF)

        reply as Reply.Invalid
        assertEquals("That tool does not exist. Reply with exactly one tool call.", reply.reprompt!!.text)
        assertFalse(reply.reprompt!!.text.contains("delete_everything"))
        InvalidKind.entries.forEach { assertFalse(ToolCalls.sentence(it).isBlank()) }
    }

    // Plan 9B, decision 20: with "Use data tools" off, a data tool or an intent tool is no tool of the round.
    @Test
    fun aCallOfAToolThatTheRoundDoesNotOfferIsAnInvalidCall() {
        val screenOnly = Capabilities(dataTools = false)
        val sms = buildJsonObject {
            put("number", "+1 202 555 0160")
            put("text", "Late")
        }

        val refused = ToolCalls.read(response(call("a", Tools.COMPOSE_SMS, sms)), table, vault, Quoting.OFF, screenOnly)
        val url = ToolCalls.read(response(call("b", Tools.OPEN_URL, buildJsonObject { put("url", "https://example.com"); put("reason", "x") })), table, vault, Quoting.OFF, screenOnly)

        refused as Reply.Invalid
        assertEquals(CallFault(CallRule.UNKNOWN_TOOL), refused.fault)
        assertTrue(url is Reply.Invalid)
        assertTrue(ToolCalls.read(response(call("c", Tools.TAP, tap(1))), table, vault, Quoting.OFF, screenOnly) is Reply.Act)
        assertTrue(ToolCalls.read(response(call("d", Tools.COMPOSE_SMS, sms)), table, vault, Quoting.OFF, Capabilities.ALL) is Reply.Act)
    }

    // D55: an adapter knows only the tools of the request, so a web tool that is off reaches the run as an unknown one.
    @Test
    fun aWebToolThatIsOffIsNamedAsOffAlsoWhenTheAdapterCouldNotUseTheCall() {
        val sentence = "Web access is off; the owner can turn it on in Kestrel's settings under Network access. Use open_url to open the page on the screen."
        fun read(tool: String, capabilities: Capabilities) =
            ToolCalls.read(response(stop = StopReason.END, invalid = InvalidToolCall(InvalidKind.UNKNOWN_TOOL, "{}", tool)), table, vault, Quoting.OFF, capabilities) as Reply.Invalid

        val off = read(Tools.WEB_FETCH, Capabilities(dataTools = true))
        assertEquals("$sentence Reply with exactly one tool call.", off.reprompt!!.text)
        assertEquals(CallFault(CallRule.TOOL_OFF), off.fault)
        for ((tool, capabilities) in listOf("web_browse" to Capabilities(dataTools = true), Tools.WEB_FETCH to Capabilities(dataTools = false))) {
            assertEquals(CallFault(CallRule.UNKNOWN_TOOL), read(tool, capabilities).fault)
        }
    }

    @Test
    fun aCallThatTheAdapterCouldNotUseMakesTheReplyInvalidAlsoBesideAUsableCall() {
        val invalid = InvalidToolCall(InvalidKind.ARGUMENTS_NOT_OBJECT, "type_text(\"secret words\")")

        val reply = ToolCalls.read(response(call("a", Tools.TAP, tap(1)), call("b", Tools.TAP, tap(1)), invalid = invalid), table, vault, Quoting.OFF)

        reply as Reply.Invalid
        assertEquals(listOf("a", "b"), reply.results.map { it.callId })
        assertTrue(reply.results.all { it.failed && it.text.text.contains(ToolCalls.sentence(InvalidKind.ARGUMENTS_NOT_OBJECT)) })
        assertFalse(reply.results.any { it.text.text.contains("secret words") })
        assertNull(reply.reprompt)
    }

    @Test
    fun aCallWhoseArgumentsAreWrongGetsAFailedResultWithWhatWasWrong() {
        val expected = ToolArguments.parse(Tools.TAP, tap(9), table, vault, Capabilities.ALL) as ParsedCall.Invalid

        val reply = ToolCalls.read(response(call("a", Tools.TAP, tap(9)), call("b", Tools.TAP, tap(1))), table, vault, Quoting.OFF)

        reply as Reply.Invalid
        assertEquals(listOf("a", "b"), reply.results.map { it.callId })
        assertEquals(expected.reason, reply.results[0].text.text)
        assertEquals(ToolCalls.NOT_RUN, reply.results[1].text.text)
        assertTrue(reply.results.all { it.failed })
        assertNull(reply.reprompt)
    }

    @Test
    fun aCutOrFilteredReplyIsInvalidEvenWithACall() {
        val cut = ToolCalls.read(response(call("a", Tools.TAP, tap(1)), stop = StopReason.MAX_TOKENS), table, vault, Quoting.OFF) as Reply.Invalid
        val filtered = ToolCalls.read(response(stop = StopReason.FILTERED), table, vault, Quoting.OFF) as Reply.Invalid

        assertEquals(listOf(ResultText("a", Tools.TAP, Redacted.kestrel(ToolCalls.CUT), failed = true)), cut.results)
        assertEquals("The provider's filter stopped the reply. Reply with exactly one tool call.", filtered.reprompt!!.text)
    }

    // The evaluation's record names the rule that an invalid reply broke, and the tool of its call when Kestrel knows it.
    @Test
    fun everyInvalidReplyNamesTheRuleThatItBrokeAndItsKnownTool() {
        fun invalid(response: ChatResponse) = ToolCalls.read(response, table, vault, Quoting.OFF) as Reply.Invalid
        fun named(reply: Reply.Invalid) = reply.tool to reply.fault

        assertEquals(null to CallFault(CallRule.NO_CALL), named(invalid(response(AssistantPart.Text("Done?"), stop = StopReason.END))))
        assertEquals(Tools.TAP to CallFault(CallRule.CUT), named(invalid(response(call("a", Tools.TAP, tap(1)), stop = StopReason.MAX_TOKENS))))
        assertEquals(null to CallFault(CallRule.FILTERED), named(invalid(response(stop = StopReason.FILTERED))))
        val unusable = InvalidKind.entries.associateWith { named(invalid(response(call("a", Tools.TAP, tap(1)), invalid = InvalidToolCall(it, "x")))) }
        assertEquals(
            mapOf(
                InvalidKind.ARGUMENTS_NOT_OBJECT to (null to CallFault(CallRule.ARGUMENTS_NOT_OBJECT)),
                InvalidKind.UNKNOWN_TOOL to (null to CallFault(CallRule.UNKNOWN_TOOL)),
                InvalidKind.MISSING_ARGUMENT to (null to CallFault(CallRule.MISSING_ARGUMENT)),
                InvalidKind.NO_ACTION to (null to CallFault(CallRule.NO_ACTION)),
                InvalidKind.BAD_JSON to (null to CallFault(CallRule.BAD_JSON)),
            ),
            unusable,
        )
        assertEquals(Tools.TAP to CallFault(CallRule.NO_SUCH_TARGET, "target"), named(invalid(response(call("a", Tools.TAP, tap(9))))))
        // A tool that Kestrel does not have is never named: its name is the model's own text.
        assertEquals(null to CallFault(CallRule.UNKNOWN_TOOL), named(invalid(response(call("a", "delete_everything", tap(1))))))
    }

    @Test
    fun theToolChoiceIsRequiredUntilAReasoningLevelOrA400AboutItSaysOtherwise() {
        val choices = ToolChoices()

        assertEquals(ToolChoice.REQUIRED, choices.choice("gpt-6-luna", null))
        assertEquals(ToolChoice.AUTO, choices.choice("gpt-6.1-terra", ReasoningLevel.LOW))
        assertFalse(choices.fallBack("gpt-6-luna", ToolChoice.REQUIRED, ProviderError.BadRequest(400, null)))
        assertFalse(choices.fallBack("gpt-6-luna", ToolChoice.REQUIRED, ProviderError.Timeout))
        assertEquals(ToolChoice.REQUIRED, choices.choice("gpt-6-luna", null))

        assertTrue(choices.fallBack("gpt-6-luna", ToolChoice.REQUIRED, ProviderError.BadRequest(400, null, toolChoice = true)))
        assertEquals(ToolChoice.AUTO, choices.choice("gpt-6-luna", null))
        assertFalse(choices.fallBack("gpt-6-luna", ToolChoice.AUTO, ProviderError.BadRequest(400, null, toolChoice = true)))
        assertEquals(ToolChoice.REQUIRED, choices.choice("claude-haiku-5-5", null))
    }
}
