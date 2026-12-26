package dev.kestrel.providers.styles

/**
 * Whether a model reasons when a request asks for no reasoning level (plan 9B, A77), so that a request that wants the least
 * reasoning asks for the lowest level only where that lowers the model's reasoning, never where it turns reasoning on. A
 * Claude model, on any wire, reasons unasked only when it thinks by default ([AnthropicModels.thinksByDefault]): asking an
 * adaptive Claude 4.6 model for a level turns its thinking on, with a forced tool choice sent as `auto`. Any other model
 * reasons unasked when the catalog says that it reasons, at the effort that its provider gives it.
 */
object DefaultReasoning {
    fun reasonsUnasked(modelId: String, reasoning: Boolean): Boolean =
        if (AnthropicModels.identity(modelId) != null) AnthropicModels.thinksByDefault(modelId) else reasoning
}
