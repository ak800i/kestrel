package dev.kestrel.providers.http

/**
 * Whether a provider's error says that it has no such model (spec 10.6), read from its machine code alone: OpenAI's and
 * Copilot's codes name the model; Anthropic's, Google's and Bedrock's say that what the request's address or body names
 * does not exist, which for a model's request is the model. A bare 404 can mean a missing route, and a bare 403 exhausted
 * credits, so neither says so.
 */
object ModelRefusal {
    private val NAMED = setOf("model_not_supported", "model_not_found")
    private val NOT_FOUND = setOf("not_found_error", "NOT_FOUND", "ResourceNotFoundException")

    fun isOne(error: ProviderError): Boolean = when (error) {
        is ProviderError.BadRequest -> (error.code in NAMED && (error.status == 400 || error.status == 404)) || (error.code in NOT_FOUND && error.status == 404)
        is ProviderError.QuotaOrPolicy -> error.code in NAMED && error.status == 403
        else -> false
    }
}
