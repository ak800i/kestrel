package dev.kestrel.app.providers

import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.signin.SignInFailure

/**
 * The sentences about providers that Kestrel says or shows (design D9, D17 and D18). Sub-project 5 speaks [spoken] for a
 * failed call; the Providers page shows [signIn] and [check]. They name the provider by its label and hold no data of
 * the owner's.
 */
internal object ProviderTexts {
    const val PLAN_LIMIT = "Your ChatGPT plan's usage limit is reached."
    const val NOT_ELIGIBLE = "This ChatGPT account has no plan that Kestrel can use (Plus or Pro)."
    const val KEY_CHARACTERS = "The key has a character that keys do not have. Paste it again."
    const val KEY_REFUSED = "The key was refused."
    const val SIGN_OUT_UNCONFIRMED = "OpenAI did not confirm the sign-out. You can disconnect Kestrel in ChatGPT's settings."

    /** A failure that no other sentence names, such as an error of Android's Keystore; its class is logged elsewhere. */
    const val FAILED = "Kestrel could not do this. Try again."

    /** Where the owner manages Kestrel's use of the ChatGPT plan, and disconnects it (OpenAI's "Accounts and sessions"). */
    const val CHATGPT_USAGE_URL = "https://chatgpt.com/settings/usage"

    /** The sentence that sub-project 5 speaks when a call to [provider] fails with [error] (spec 14.2). */
    fun spoken(error: ProviderError, provider: String): String = when (error) {
        ProviderError.Unauthorized -> "$provider refused the key. Open Kestrel to change it."
        is ProviderError.SignInExpired -> "Your sign-in to $provider expired. Open Kestrel to sign in again."
        is ProviderError.SignInSwitchedOff -> "The sign-in to $provider is switched off in Kestrel's settings."
        ProviderError.CredentialUnavailable -> "Kestrel could not read or store the sign-in or key for $provider just now. Try again."
        ProviderError.ModelUnavailable -> "$provider has no working connection for the selected model. Refresh models or choose another model."
        is ProviderError.RateLimited -> "$provider is busy. Try again in a moment."
        is ProviderError.ServerError -> "$provider has a problem. Try again later."
        ProviderError.Timeout -> "$provider did not answer in time."
        ProviderError.Unreachable -> "I can't reach $provider. Check the network."
        ProviderError.NotAllowed -> "Kestrel's settings do not allow $provider's address."
        ProviderError.LocalNetworkNotAllowed -> "Kestrel may not reach servers on the local network. Open Kestrel to allow it."
        is ProviderError.QuotaOrPolicy -> when (error.code) {
            "subscription_sharing_usage_limit_exceeded" -> PLAN_LIMIT
            "subscription_sharing_user_not_eligible" -> NOT_ELIGIBLE
            else -> if (error.status == 429) PLAN_LIMIT else "$provider refused the request: the credits are used up, or a policy blocks the model."
        }
        is ProviderError.BadRequest -> if (provider == "Copilot" && error.status == 404) {
            "$provider could not find the requested endpoint or model. Refresh models or choose another model."
        } else {
            "$provider could not use the request."
        }
        ProviderError.BadCredential -> "The key for $provider has a character that keys do not have. Open Kestrel to change it."
        ProviderError.Malformed -> "$provider gave an answer that Kestrel cannot read."
    }

    /** What Kestrel says when a task ended because the provider does not have its model any more (spec 10.6). */
    fun gone(gone: GoneModel): String {
        val what = "${gone.provider} doesn't offer ${gone.name} any more."
        val instead = gone.replacement ?: return "$what Open Kestrel to choose another model."
        return "$what Open Kestrel to use ${instead.name} instead, or choose another model."
    }

    /** What Kestrel says when the conversation's own model is gone, for which its next task takes Auto (spec 22.2.6). */
    fun goneFromConversation(gone: GoneModel): String =
        "${gone.provider} doesn't offer ${gone.name} any more. From the next task on, this conversation uses Auto, unless you choose another model."

    /** What the sign-in page says when a sign-in ended without a credential (design D9 and D18). */
    fun signIn(failure: SignInFailure, provider: String): String = when (failure) {
        SignInFailure.CANCELLED -> "You cancelled the sign-in."
        SignInFailure.REFUSED -> "$provider refused the sign-in."
        SignInFailure.EXPIRED -> "The code expired before the sign-in was approved. Start again."
        SignInFailure.NO_CALLBACK -> "The browser did not come back to Kestrel within 5 minutes."
        SignInFailure.UNTRUSTED_ADDRESS -> if (provider == "Copilot") {
            "Copilot returned an address that Kestrel does not trust."
        } else {
            "$provider's sign-in returned an address that Kestrel does not trust."
        }
        SignInFailure.REGISTRATION_INCOMPLETE -> "OpenAI did not finish Kestrel's registration. Try again."
        SignInFailure.REGISTRATION_REFUSED -> "OpenAI did not accept Kestrel's registration."
        SignInFailure.PLAN_USE_NOT_ALLOWED -> "ChatGPT plan use was not allowed."
        SignInFailure.OTHER_ACCOUNT -> "This is another ChatGPT account than the one Kestrel is registered with."
        SignInFailure.EXCHANGE_FAILED -> "The sign-in did not finish."
        SignInFailure.TIMED_OUT -> "Android ended the sign-in, because it ran for too long. Start it again."
        SignInFailure.NOT_STORED -> "The sign-in worked, but Kestrel could not store it. Try again."
    }

    /**
     * What the add flow and the profile page say when a check or a request failed with [error]. A refusal names the key,
     * or, when [signIn] is true for a profile that signs in instead of taking a key (Copilot, the ChatGPT plan), the
     * account that the owner signed in with.
     */
    fun check(error: ProviderError, provider: String, signIn: Boolean = false): String {
        val refused = error == ProviderError.Unauthorized ||
            (error is ProviderError.QuotaOrPolicy && error.status == 403 && error.code != "subscription_sharing_user_not_eligible")
        return when {
            !refused -> spoken(error, provider)
            signIn -> "$provider refused the account that you signed in with. Check its subscription, or sign in with another account."
            else -> KEY_REFUSED
        }
    }
}
