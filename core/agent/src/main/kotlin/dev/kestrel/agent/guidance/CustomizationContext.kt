package dev.kestrel.agent.guidance

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Where a customization operation reads and writes (spec 22.9.1; plan 8C): the owner's store, settings and memory, or an
 * evaluation session's own, in a debug build only. Every operation names one, and nothing reaches state by another path.
 * It is stored with a command's pin, so each kind is a fixed word of its own.
 */
@Serializable
sealed interface CustomizationContext {
    /**
     * Whether a round in this context gets one closing reply after its last step, which may only `finish` or `fail` (spec
     * 11.7): the owner's rounds do, so that a task that is done is reported as done. An evaluation session's do not, because
     * its step budget is part of what it measures, as a benchmark's is.
     */
    val closesRounds: Boolean

    @Serializable
    @SerialName("owner")
    data object Owner : CustomizationContext {
        override val closesRounds: Boolean get() = true
    }

    /** The evaluation session [session], whose database, key and old memory are its own (spec 22.9.1). */
    @Serializable
    @SerialName("evaluation")
    data class Evaluation(val session: String) : CustomizationContext {
        override val closesRounds: Boolean get() = false

        init {
            require(SESSION.matches(session)) { "A session's id is 16 to 32 lower-case letters and digits" }
        }
    }

    companion object {
        /** A session's id: it names its database file and its key, so it holds no path's characters. */
        val SESSION = Regex("[a-z0-9]{16,32}")
    }
}

/**
 * The revisions that one command reads (spec 22.5.2): its [context] and the ids of the approved revisions at the
 * command's start, which every load of the command reads, also across its rounds, a restart and a routine's hand-over.
 * The store keeps them until the command ends. toString prints only counts.
 */
@Serializable
data class GuidancePin(val context: CustomizationContext, val revisions: List<String>) {
    override fun toString(): String = "GuidancePin(context=${context::class.simpleName}, revisions=${revisions.size})"
}
