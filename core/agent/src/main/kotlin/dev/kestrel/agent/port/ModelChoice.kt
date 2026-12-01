package dev.kestrel.agent.port

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The model of a conversation (spec 22.2.6; plan 8B): [Auto], the default profile's lightweight model with the switch to
 * its versatile model when the agent is stuck, or one model of one of the owner's profiles ([Pinned]), which never
 * switches. The conversation stores it with its state, and `:app` resolves it for each round into the run's `RunChoice`.
 * toString prints the profile's id and only the length of the model's id, because a local server's model names may be the
 * owner's own.
 */
@Serializable
sealed interface ModelChoice {
    @Serializable
    @SerialName("auto")
    data object Auto : ModelChoice

    @Serializable
    @SerialName("pinned")
    data class Pinned(val profileId: String, val modelId: String) : ModelChoice {
        override fun toString(): String = "Pinned(profileId=$profileId, modelIdLength=${modelId.length})"
    }
}
