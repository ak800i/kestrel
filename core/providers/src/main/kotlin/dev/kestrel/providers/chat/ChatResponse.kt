package dev.kestrel.providers.chat

/** One complete answer of a model (design D3), whichever transport the adapter used (spec 10.3). */
data class ChatResponse(
    val message: ChatMessage.Assistant,
    val stop: StopReason,
    val usage: Usage,
    /** The model that the provider reports, which may be a Bedrock ARN with an account ID, so only its length is printed. */
    val modelId: String,
    /** Set when the model asked for a tool in a form that Kestrel cannot use (design D3 and D7). */
    val invalidToolCall: InvalidToolCall? = null,
    /**
     * The model's reasoning in plain text, when the provider returned it readable (spec 10.3 and 22.2.1; plan 8A): Chat
     * Completions' reasoning field, the Responses API's reasoning summary or text, Gemini's thought summaries and
     * Ollama's thinking. Signed or encrypted thinking (Anthropic, Bedrock, an encrypted reasoning item) is never put here;
     * its parts stay opaque in [message]. It is the model's text, so only its length is printed.
     */
    val reasoningSummary: String? = null,
) {
    override fun toString(): String =
        "ChatResponse(stop=$stop, message=$message, usage=$usage, modelIdLength=${modelId.length}, invalidToolCall=$invalidToolCall, " +
            "reasoningSummaryLength=${reasoningSummary?.length})"
}

enum class StopReason { END, TOOL_CALL, MAX_TOKENS, FILTERED, OTHER }

/**
 * A tool call that Kestrel cannot use. Its text is the model's reply, so only its length is printed. [tool] is the name
 * that an [InvalidKind.UNKNOWN_TOOL] call gave, the model's own text too, by which the agent tells a tool that a setting
 * turned off from one that does not exist.
 */
data class InvalidToolCall(val kind: InvalidKind, val text: String, val tool: String? = null) {
    override fun toString(): String = "InvalidToolCall(kind=$kind, textLength=${text.length})"
}

enum class InvalidKind { ARGUMENTS_NOT_OBJECT, UNKNOWN_TOOL, MISSING_ARGUMENT, NO_ACTION, BAD_JSON }
