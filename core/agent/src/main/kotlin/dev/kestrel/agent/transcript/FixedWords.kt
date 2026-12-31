package dev.kestrel.agent.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.providers.chat.InvalidKind
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.SafetyRule
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * The stored form of a kind that an event holds (plan 8A): each constant as a fixed word of its own, never its name in
 * the code, which a rename would change, so that a stored event reads the same after any rename. [word] gives each
 * constant its word by an exhaustive `when` or the enum's own `wire`, so that a new constant cannot compile without one;
 * the words are stored, so they never change. A word that names no constant fails to read, and its message names only the
 * kind.
 */
open class FixedWords<E : Enum<E>>(private val kind: String, entries: List<E>, private val word: (E) -> String) : KSerializer<E> {
    private val byWord: Map<String, E> = entries.associateBy(word)

    init {
        require(byWord.size == entries.size) { "Each $kind has a word of its own." }
    }

    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("dev.kestrel.agent.transcript.$kind", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: E) = encoder.encodeString(word(value))

    override fun deserialize(decoder: Decoder): E = byWord[decoder.decodeString()] ?: throw SerializationException("Not a stored $kind.")
}

/** How a task ended, as an event stores it ([TurnEvent.RunEnded]). */
object EndReasonWords : FixedWords<EndReason>("EndReason", EndReason.entries, { end ->
    when (end) {
        EndReason.FINISHED -> "finished"
        EndReason.UNVERIFIED -> "unverified"
        EndReason.FAILED_BY_MODEL -> "failed-by-model"
        EndReason.CANCELLED -> "cancelled"
        EndReason.DECLINED -> "declined"
        EndReason.HAND_OVER_EXPIRED -> "hand-over-expired"
        EndReason.STOPPED_AT_LIMIT -> "stopped-at-limit"
        EndReason.PAUSED_AT_LIMIT -> "paused-at-limit"
        EndReason.INTERRUPTED -> "interrupted"
        EndReason.STUCK -> "stuck"
        EndReason.NOT_RESPONDING -> "not-responding"
        EndReason.INVALID_CALLS -> "invalid-calls"
        EndReason.PROVIDER -> "provider"
        EndReason.NO_PROFILE -> "no-profile"
        EndReason.NO_SCREEN -> "no-screen"
        EndReason.AGENT_FREE -> "agent-free"
        EndReason.PAUSED_TOO_LONG -> "paused-too-long"
        EndReason.TEST_MODE -> "test-mode"
        EndReason.CONTEXT_TOO_SMALL -> "context-too-small"
        EndReason.MODEL_UNUSABLE -> "model-unusable"
        EndReason.KESTREL_ERROR -> "kestrel-error"
    }
})

/** How a reply stopped, as an event stores it ([TurnEvent.ResponseReceived]). */
object StopReasonWords : FixedWords<StopReason>("StopReason", StopReason.entries, { stop ->
    when (stop) {
        StopReason.END -> "end"
        StopReason.TOOL_CALL -> "tool-call"
        StopReason.MAX_TOKENS -> "max-tokens"
        StopReason.FILTERED -> "filtered"
        StopReason.OTHER -> "other"
    }
})

/** Why the adapter could not use a call, as an event stores it ([UnusableCall]). */
object InvalidKindWords : FixedWords<InvalidKind>("InvalidKind", InvalidKind.entries, { kind ->
    when (kind) {
        InvalidKind.ARGUMENTS_NOT_OBJECT -> "arguments-not-object"
        InvalidKind.UNKNOWN_TOOL -> "unknown-tool"
        InvalidKind.MISSING_ARGUMENT -> "missing-argument"
        InvalidKind.NO_ACTION -> "no-action"
        InvalidKind.BAD_JSON -> "bad-json"
    }
})

/** The model's role in a request, as an event stores it ([TurnEvent.RequestSent]). */
object ModelRoleWords : FixedWords<ModelRole>("ModelRole", ModelRole.entries, { role ->
    when (role) {
        ModelRole.LIGHTWEIGHT -> "lightweight"
        ModelRole.VERSATILE -> "versatile"
    }
})

/** The rule that decided a call, as an event stores it ([TurnEvent.CallDecided]; plan 8C): its own `wire`. */
object SafetyRuleWords : FixedWords<SafetyRule>("SafetyRule", SafetyRule.entries, SafetyRule::wire)
