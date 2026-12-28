package dev.kestrel.providers.search

import dev.kestrel.providers.chat.ModelTarget
import dev.kestrel.providers.chat.Usage
import dev.kestrel.providers.cost.Cost
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.http.RequestMeta
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel

/**
 * A page that a web search found. [title] and [address] come from the search's own citation of the page. [summary] is
 * what the searching model wrote about the page: a summary, never a quote of it, and empty when the model wrote none. All
 * three are untrusted data, so toString prints only lengths.
 */
data class WebSearchResult(val title: String, val address: String, val summary: String) {
    override fun toString(): String =
        "WebSearchResult(titleLength=${title.length}, addressLength=${address.length}, summaryLength=${summary.length})"
}

/** Why a search gave no results. */
enum class WebSearchFailure {
    /** The profile has no search, or none that can be used now. */
    NOT_AVAILABLE,

    /** The provider refused the request: the sign-in, a policy, a limit, or the request itself. */
    REFUSED,

    TIMED_OUT,

    /** No network, or the provider's server failed. */
    UNREACHABLE,

    /** The model answered without a completed search, so its answer is only its memory. */
    NOT_SEARCHED,

    UNREADABLE,
    ;

    companion object {
        fun of(error: ProviderError): WebSearchFailure = when (error) {
            ProviderError.ModelUnavailable, ProviderError.NotAllowed, ProviderError.LocalNetworkNotAllowed,
            ProviderError.CredentialUnavailable, is ProviderError.SignInSwitchedOff,
            -> NOT_AVAILABLE
            ProviderError.Unauthorized, ProviderError.BadCredential, is ProviderError.SignInExpired,
            is ProviderError.QuotaOrPolicy, is ProviderError.RateLimited, is ProviderError.BadRequest,
            -> REFUSED
            ProviderError.Timeout -> TIMED_OUT
            ProviderError.Unreachable, is ProviderError.ServerError -> UNREACHABLE
            ProviderError.Malformed -> UNREADABLE
        }
    }
}

sealed interface WebSearchOutcome {
    /** The results in the model's order; empty when the search ran and found nothing. */
    data class Found(val results: List<WebSearchResult>) : WebSearchOutcome

    /** [error] is the provider's error, when one caused the failure. */
    data class Failed(val failure: WebSearchFailure, val error: ProviderError? = null) : WebSearchOutcome
}

/** What a provider's search answered, with the tokens that it used, also when it gave no results. */
data class WebSearchAnswer(val outcome: WebSearchOutcome, val usage: Usage)

/** A search's outcome, with the [modelId] that searched and its [usage] and [cost], which are null when the provider did not answer. */
data class WebSearchReply(val outcome: WebSearchOutcome, val modelId: String? = null, val usage: Usage? = null, val cost: Cost? = null)

/** A provider's own web search, which runs inside a request to one of its models. */
interface WebSearch {
    /** The model that searches for [profile], or null when the profile has no search. */
    suspend fun model(profile: Profile): ProfileModel?

    /** One search with the model of [target]. Throws ProviderException when the provider gives no complete answer. */
    suspend fun search(query: String, target: ModelTarget, meta: RequestMeta): WebSearchAnswer
}
