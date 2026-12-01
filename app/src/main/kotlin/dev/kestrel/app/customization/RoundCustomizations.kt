package dev.kestrel.app.customization

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.guidance.GuidancePort
import dev.kestrel.agent.port.MemoryStore
import dev.kestrel.customization.guidance.StoreGuidance
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Mode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/**
 * What an evaluation session changes of the owner's safety settings, for its own rounds only (spec 22.9.3; plan 8C):
 * the safety mode, by its fixed word in [MODES], and the apps that it adds to the agent-free apps. The owner's rounds
 * use [NONE]. A session stores it in its own settings (Task 12), so its words are fixed.
 */
@Serializable
internal data class RoundOverrides(val mode: String? = null, val agentFreeAdded: List<String> = emptyList()) {
    init {
        require(mode == null || mode in MODES) { "A mode is one of ${MODES.keys}" }
    }

    fun applied(settings: AgentSettings): AgentSettings = settings.copy(
        safety = mode?.let { settings.safety.copy(mode = MODES.getValue(it)) } ?: settings.safety,
        agentFree = AgentFreeApps(settings.agentFree.added + agentFreeAdded, settings.agentFree.removed - agentFreeAdded.toSet()),
    )

    override fun toString(): String = "RoundOverrides(mode=$mode, agentFreeAdded=${agentFreeAdded.size})"

    companion object {
        val NONE = RoundOverrides()
        val MODES = mapOf("standard" to Mode.STANDARD, "relaxed" to Mode.RELAXED, "full-auto" to Mode.FULL_AUTO)

        /** [mode]'s fixed word in [MODES]. */
        fun word(mode: Mode): String = MODES.entries.first { it.value == mode }.key
    }
}

/**
 * The storage of one customization context (spec 22.9.1; plan 8C): its store, its memory, and what it changes of the
 * owner's safety settings for its rounds. The owner's space holds the owner's store and memory; a session's holds its own.
 */
internal class CustomizationSpace(
    val context: CustomizationContext,
    val store: CustomizationStore,
    val memory: MemoryStore,
    val overrides: suspend () -> RoundOverrides,
) {
    init {
        require(store.context == context) { "A space's store is of its own context" }
    }

    override fun toString(): String = "CustomizationSpace(${context::class.simpleName})"
}

/** The evaluation sessions' spaces, which a debug build installs (Task 12): null for a session that is not open. */
internal fun interface EvaluationSpaces {
    suspend fun open(session: String): CustomizationSpace?
}

/**
 * Which customizations a round reads (spec 22.5.2 and 22.9.1; plan 8C). A later round of a command reads its pin's
 * context and revisions. A command's first round reads the context that its input names ([OPTION], set only by a debug
 * build's hooks) or else the owner's, and pins the approved revisions of that store now. "Save that as" reads no
 * customizations, only the [space] of the saved goal's context. A session that is not open refuses the round: nothing of
 * it ever falls back to the owner's store. A command's end prunes the store of its pin's context in [scope], and [report]
 * names a failure by its class.
 */
internal class RoundCustomizations(
    val owner: CustomizationSpace,
    private val scope: CoroutineScope,
    private val report: (String, Throwable) -> Unit,
) {
    /** The evaluation sessions' spaces: null in a release build, whose rounds read only the owner's. */
    @Volatile
    internal var evaluations: EvaluationSpaces? = null

    sealed interface Opened {
        class Ready(val space: CustomizationSpace, val pin: GuidancePin) : Opened {
            val guidance: GuidancePort = StoreGuidance(space.store, pin)

            override fun toString(): String = "Ready($space, $pin)"
        }

        data object SessionEnded : Opened
    }

    /** A goal's round: [pin] is its record's for a later round, and null for a command's first round, which pins now. */
    suspend fun open(pin: GuidancePin?, options: Map<String, String>): Opened {
        val context = pin?.context ?: contextOf(options) ?: return Opened.SessionEnded
        val space = space(context) ?: return Opened.SessionEnded
        return Opened.Ready(space, pin ?: space.store.pin())
    }

    /** The memory of the context that [options] name, for Kestrel's own requests (spec 22.9.1); null for a session that is not open. */
    suspend fun memory(options: Map<String, String>): MemoryStore? = contextOf(options)?.let { space(it) }?.memory

    /** The space of [context]; null for a session that is not open. */
    suspend fun space(context: CustomizationContext): CustomizationSpace? = when (context) {
        CustomizationContext.Owner -> owner
        is CustomizationContext.Evaluation -> evaluations?.open(context.session)
    }

    fun ended(pin: GuidancePin) {
        scope.launch {
            try {
                space(pin.context)?.store?.commandEnded(pin)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("The end of a command's customizations", e)
            }
        }
    }

    override fun toString(): String = "RoundCustomizations(evaluations=${evaluations != null})"

    companion object {
        /** The round's option that names an evaluation session (spec 22.9.1), which only the debug hooks set. */
        const val OPTION = "customizations"

        // An option whose value is no session's id names no context, so the round is refused.
        private fun contextOf(options: Map<String, String>): CustomizationContext? = when (val session = options[OPTION]) {
            null -> CustomizationContext.Owner
            else -> if (CustomizationContext.SESSION.matches(session)) CustomizationContext.Evaluation(session) else null
        }
    }
}
