package dev.kestrel.agent.transcript

import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.chat.InvalidKind
import dev.kestrel.providers.chat.InvalidToolCall
import dev.kestrel.providers.chat.ReasoningState
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.chat.Usage
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelOutputTest {
    private val redactor = Redactor(Vault())

    private fun response(vararg parts: AssistantPart, summary: String? = null, invalid: InvalidToolCall? = null, reasoningTokens: Long = 0) =
        ChatResponse(ChatMessage.Assistant(parts.toList()), StopReason.TOOL_CALL, Usage(input = 10, output = 5, reasoning = reasoningTokens), "light", invalid, summary)

    // Spec 22.2.2: the model's text and its plain reasoning summary are redacted before Kestrel keeps them.
    @Test
    fun theModelsTextAndReasoningSummaryAreRedactedAndHiddenSaysSo() {
        val output = ModelOutput.of(response(AssistantPart.Text("Paying with 4111 1111 1111 1111."), summary = "The card is 4111 1111 1111 1111."), redactor)

        assertFalse(output.text!!.contains("4111"))
        assertTrue(output.text!!.contains("[CARD_1]"))
        assertEquals("The card is [CARD_1].", output.summary)
        assertEquals(ThinkingKind.SUMMARY, output.thinking)
        assertTrue(output.hidden)
    }

    // Spec 22.2.2: a model may write a value as an object's key; each key is redacted as a value is, at any depth, and
    // counts as hidden.
    @Test
    fun eachKeyOfTheArgumentsIsRedactedAtAnyDepth() {
        val arguments = Json.parseToJsonElement("""{"4111 1111 1111 1111":"card","items":[{"5500 0000 0000 0004":1}],"text":"plain"}""").jsonObject
        val output = ModelOutput.of(response(AssistantPart.ToolCall("call-1", "say", arguments)), redactor)

        val kept = output.calls.single().arguments
        assertFalse(kept.toString(), kept.toString().contains("4111") || kept.toString().contains("5500"))
        assertEquals(JsonPrimitive("card"), kept["[CARD_1]"])
        assertEquals(JsonPrimitive("plain"), kept["text"])
        assertTrue(output.hidden)
        assertEquals(kept, ModelOutput.arguments(arguments, redactor))
    }

    // Spec 22.2.2: each string value and each number of the arguments, at any depth, after the adapter decoded the JSON;
    // the response, which the provider's history keeps, is not changed.
    @Test
    fun eachStringAndNumberOfTheArgumentsIsRedactedAtAnyDepthAndTheResponseIsUnchanged() {
        val arguments = Json.parseToJsonElement(
            """{"text":"Pay with 4111 1111 1111 1111","items":[{"note":"card 5500 0000 0000 0004"}],"amount":4111111111111111,"ok":true,"count":3}""",
        ).jsonObject
        val call = AssistantPart.ToolCall("call-1", "type_text", arguments)
        val response = response(call)

        val kept = ModelOutput.of(response, redactor).calls.single()

        assertEquals("call-1", kept.id)
        assertEquals("type_text", kept.name)
        assertFalse(kept.arguments.toString(), kept.arguments.toString().contains("4111") || kept.arguments.toString().contains("5500"))
        assertTrue(kept.arguments.getValue("amount").jsonPrimitive.isString)
        assertEquals(JsonPrimitive(true), kept.arguments["ok"])
        assertEquals(JsonPrimitive(3), kept.arguments["count"])
        assertEquals(1, kept.arguments.getValue("items").jsonArray.size)
        assertEquals(arguments, (response.message.parts.single() as AssistantPart.ToolCall).arguments)
    }

    // Spec 22.2.2: an escaped value such as \u0034\u0031… is read as the model meant it, in JSON and in plain text.
    @Test
    fun anUnusableCallsRawTextIsDecodedBeforeItIsRedactedAlsoWhenItIsNoJson() {
        val escaped = "\\u0034\\u0031\\u0031\\u0031 1111 1111 1111"
        val json = ModelOutput.of(response(invalid = InvalidToolCall(InvalidKind.BAD_JSON, """{"text":"$escaped"}""")), redactor).unusable!!
        val text = ModelOutput.of(response(invalid = InvalidToolCall(InvalidKind.UNKNOWN_TOOL, "pay $escaped now")), redactor).unusable!!

        assertEquals(InvalidKind.BAD_JSON, json.kind)
        assertEquals("""{"text":"[CARD_1]"}""", json.text)
        assertEquals("pay [CARD_1] now", text.text)
    }

    // Spec 22.2.2: "hidden" means that the redaction replaced a value; reading a raw call's JSON or its escapes hides nothing.
    @Test
    fun anUnusableCallThatOnlyNeededDecodingHidesNothing() {
        val spaced = ModelOutput.of(response(invalid = InvalidToolCall(InvalidKind.BAD_JSON, """{"text": "On it", "n": 2}""")), redactor)
        val escaped = ModelOutput.of(response(invalid = InvalidToolCall(InvalidKind.UNKNOWN_TOOL, "say \\u0041gain")), redactor)

        assertEquals("""{"text":"On it","n":2}""", spaced.unusable!!.text)
        assertFalse(spaced.hidden)
        assertEquals("say Again", escaped.unusable!!.text)
        assertFalse(escaped.hidden)
        assertTrue(ModelOutput.of(response(invalid = InvalidToolCall(InvalidKind.BAD_JSON, """{"card": "4111 1111 1111 1111"}""")), redactor).hidden)
    }

    // Spec 22.2.1: signed or encrypted thinking is never kept, only that it existed.
    @Test
    fun opaqueThinkingIsOnlyNamedAsUnreadable() {
        val signed = AssistantPart.Reasoning(ReasoningState(RequestStyle.ANTHROPIC, "anthropic", "claude", JsonPrimitive("signed")))

        val withState = ModelOutput.of(response(signed, AssistantPart.Text("Done.")), redactor)
        val counted = ModelOutput.of(response(AssistantPart.Text("Done."), reasoningTokens = 20), redactor)

        assertEquals(ThinkingKind.UNREADABLE, withState.thinking)
        assertNull(withState.summary)
        assertEquals(ThinkingKind.UNREADABLE, counted.thinking)
    }

    @Test
    fun aResponseWithoutValuesIsKeptAsItCameAndHidesNothing() {
        val arguments = Json.parseToJsonElement("""{"text":"On it.","reason":"tell the owner"}""").jsonObject

        val output = ModelOutput.of(response(AssistantPart.Text("Let me look."), AssistantPart.ToolCall("call-1", "say", arguments)), redactor)

        assertEquals("Let me look.", output.text)
        assertEquals(arguments, output.calls.single().arguments)
        assertEquals(ThinkingKind.NONE, output.thinking)
        assertNull(output.unusable)
        assertFalse(output.hidden)
    }
}
