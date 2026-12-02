package dev.kestrel.app.agent

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.agent.transcript.RunChoice

/**
 * How a round's model is chosen (design D28 of sub-project 5; spec 22.2.6): a release build ([debuggable] false) always uses
 * the conversation's choice as [profile] resolves it: its pinned model, or the default profile's models. In a debuggable
 * build a round runs only with a model that a debug hook or a device test installed ([modelOverride]), or, with the hook's
 * extra `live`, while a live sitting is open ([liveSession]), with the extra `model` as its lightweight model; otherwise
 * it is refused, so that no plan step, device test or script can call a provider. An installed model keeps its transport
 * and takes the choice as [resolve] resolves it now, so that its run keeps the choice's rules (plan 8B).
 */
internal class RoundModels(
    private val debuggable: Boolean,
    private val liveSession: suspend () -> Boolean,
    private val profile: suspend (lightweight: String?, choice: ModelChoice) -> ModelPort?,
    private val resolve: suspend (ModelChoice) -> RunChoice,
) {
    /** What [choose] gives: the round's model, or why it cannot have one. */
    sealed interface Choice {
        data class Model(val port: ModelPort) : Choice

        data class Refused(val sentence: String, val end: EndReason) : Choice {
            override fun toString(): String = "Refused(${sentence.length} characters, end=$end)"
        }
    }

    /** Debug builds only: the model that the hook `agent-script` or a device test installed (design D28). */
    @Volatile
    internal var modelOverride: ModelPort? = null

    /**
     * Debug builds only: the view of every model that [choose] gives, goal rounds' and "save that as"'s alike, which the
     * debug build's request scan installs (main spec 22.9.3; plan 8C). Null in a release build, whose rounds get the model itself.
     */
    @Volatile
    internal var requestWatch: ((ModelPort) -> ModelPort)? = null

    /** The model of a round whose input carried the debug hook's [options], for the conversation's [choice]. */
    suspend fun choose(options: Map<String, String>, choice: ModelChoice): Choice {
        val override = modelOverride
        val port = when {
            !debuggable -> profile(null, choice)
            options[LIVE] == "true" && liveSession() -> profile(options[MODEL], choice)
            override != null -> Installed(override, resolve(choice))
            else -> return Choice.Refused(AgentTexts.couldNotStart(AgentTexts.TEST_BUILD), EndReason.NO_PROFILE)
        }
        val watch = requestWatch
        return port?.let { Choice.Model(watch?.invoke(it) ?: it) } ?: Choice.Refused(AgentTexts.NO_PROFILE, EndReason.NO_PROFILE)
    }

    override fun toString(): String = "RoundModels(debuggable=$debuggable, override=${modelOverride != null})"

    // An installed model with the round's resolved choice; its calls go to it unchanged.
    private class Installed(private val port: ModelPort, choice: RunChoice) : ModelPort by port {
        override val model: ModelInfo = port.model.copy(choice = choice)

        override fun toString(): String = "Installed($port, choice=${model.choice})"
    }

    companion object {
        /** The debug hook's extras (plan 4D's options). */
        const val MODEL = "model"
        const val LIVE = "live"
    }
}
