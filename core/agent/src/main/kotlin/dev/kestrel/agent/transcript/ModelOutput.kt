package dev.kestrel.agent.transcript

import dev.kestrel.agent.tools.Tools
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.safety.Redactor
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * The model's own fields of one response as Kestrel keeps them (spec 22.2.2; plan 8A): its text, its plain reasoning
 * summary, its calls with their arguments, and the raw text of a call that the adapter could not use, each redacted with
 * the run's [Redactor], whose vault gives a value its one placeholder. The adapter decoded the arguments' JSON already, so
 * an escaped value such as `\u0034\u0031…` is redacted as the model meant it; each object's key, each string value and
 * each number is redacted, and a number that held a value becomes its placeholder's text. A raw call's text is decoded as JSON first, or
 * else its `\uXXXX` escapes are read before it is redacted. [hidden] says that the redaction replaced a value, judged on
 * the decoded form, so that reading a call's JSON or its escapes alone hides nothing; then the transcript says "Kestrel hid
 * values like codes in what the model wrote". The response, which the provider's history keeps, is never changed.
 * toString prints only counts.
 */
class ModelOutput private constructor(
    val text: String?,
    val thinking: ThinkingKind,
    val summary: String?,
    val calls: List<ModelCall>,
    val unusable: UnusableCall?,
    val hidden: Boolean,
) {
    override fun toString(): String =
        "ModelOutput(text=${text?.length}, thinking=$thinking, calls=${calls.size}, unusable=${unusable != null}, hidden=$hidden)"

    companion object {
        fun of(response: ChatResponse, redactor: Redactor): ModelOutput {
            var hidden = false
            fun <T> kept(original: T, redacted: T): T {
                if (original != redacted) hidden = true
                return redacted
            }
            val parts = response.message.parts
            val text = parts.filterIsInstance<AssistantPart.Text>().takeIf { it.isNotEmpty() }
                ?.joinToString("\n") { it.text }
                ?.let { kept(it, text(it, redactor)) }
            val summary = response.reasoningSummary?.let { kept(it, text(it, redactor)) }
            val thinking = when {
                summary != null -> ThinkingKind.SUMMARY
                parts.any { it is AssistantPart.Reasoning } || response.usage.reasoning > 0 -> ThinkingKind.UNREADABLE
                else -> ThinkingKind.NONE
            }
            val calls = parts.filterIsInstance<AssistantPart.ToolCall>().map { ModelCall(it.id, it.name, kept(it.arguments, arguments(it, redactor))) }
            val unusable = response.invalidToolCall?.let { call ->
                if (call.tool == Tools.WAIT_FOR_SCREEN) {
                    UnusableCall(call.kind, kept(call.text, "{}"))
                } else {
                    decodedRaw(call.text, redactor).let { (decoded, redacted) -> UnusableCall(call.kind, kept(decoded, redacted)) }
                }
            }
            return ModelOutput(text, thinking, summary, calls, unusable, hidden)
        }

        /** The model's [text], redacted. */
        fun text(text: String, redactor: Redactor): String = redactor.redact(text)

        /**
         * A call's [arguments] with each key, each string value and each number redacted, at any depth: the one rule for
         * the transcript and the activity log.
         */
        fun arguments(arguments: JsonObject, redactor: Redactor): JsonObject = redacted(arguments, redactor) as JsonObject

        /** A watch can name a private label even when it is not a secret that the redactor recognises. */
        fun arguments(call: AssistantPart.ToolCall, redactor: Redactor): JsonObject =
            if (call.name == Tools.WAIT_FOR_SCREEN) JsonObject(emptyMap()) else arguments(call.arguments, redactor)

        /** A raw call's [text], decoded as JSON and redacted as arguments are, or else read with its escapes and redacted. */
        fun raw(text: String, redactor: Redactor): String = decodedRaw(text, redactor).second

        // A raw call's text as the model meant it, and that text redacted: its JSON, or else the text with its escapes read.
        private fun decodedRaw(text: String, redactor: Redactor): Pair<String, String> = try {
            val element = Json.parseToJsonElement(text)
            element.toString() to redacted(element, redactor).toString()
        } catch (e: SerializationException) {
            val unescaped = ESCAPE.replace(text) { it.groupValues[1].toInt(16).toChar().toString() }
            unescaped to redactor.redact(unescaped)
        }

        private fun redacted(element: JsonElement, redactor: Redactor): JsonElement = when (element) {
            is JsonObject -> JsonObject(element.entries.associate { (key, value) -> redactor.redact(key) to redacted(value, redactor) })
            is JsonArray -> JsonArray(element.map { redacted(it, redactor) })
            is JsonNull -> element
            is JsonPrimitive -> when {
                element.isString -> JsonPrimitive(redactor.redact(element.content))
                element.booleanOrNull != null -> element
                else -> redactor.redact(element.content).let { if (it == element.content) element else JsonPrimitive(it) }
            }
        }

        private val ESCAPE = Regex("""\\u([0-9a-fA-F]{4})""")
    }
}
