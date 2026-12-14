package dev.kestrel.agent

import dev.kestrel.agent.tools.Tools
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The transition to the last model, after [afterStep] completed replies (also zero for a provider retry). */
@Serializable
data class ModelSwitch(val trigger: SwitchTrigger, val streak: List<String>, val afterStep: Int) {
    init {
        require(afterStep >= 0)
        require(streak.all { it == StepNote.NO_TOOL || Tools.spec(it) != null })
    }

    fun fields(): String = "switch=${trigger.wire} streak=${streak.joinToString(",").ifEmpty { StepNote.NO_TOOL }} switchAt=$afterStep"
}

@Serializable
enum class SwitchTrigger(val wire: String) {
    @SerialName("invalidCalls")
    INVALID_CALLS("invalidCalls"),

    @SerialName("noProgress")
    NO_PROGRESS("noProgress"),

    @SerialName("providerError")
    PROVIDER_ERROR("providerError"),
}
