package dev.kestrel.conversation.transcript

import dev.kestrel.agent.transcript.FixedWords
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.model.InputChannel
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What a conversation's transcript stores (spec 22.2.2; plan 8A): a run's event, or one of the record's lines, which the
 * conversation makes from each change of a record ([RecordEvents]), because their kinds are the record's. Every text is
 * in its form as the run or the record holds it, redacted once. Its JSON names its type in the field `type`, and every
 * kind that it holds by a fixed word of its own (`FixedWords`, as the run's events do), never by its name in the code.
 * toString prints only kinds, ids and lengths.
 */
@Serializable
sealed interface TranscriptEvent {
    /** The event's kind, which the table keeps as a plain column. */
    val kind: EventKind

    /** The run that emitted it; null for a record's line. */
    val runId: String?

    @Serializable
    @SerialName("run")
    data class Run(val event: TurnEvent) : TranscriptEvent {
        override val kind: EventKind get() = EventKind.of(event)
        override val runId: String get() = event.run

        override fun toString(): String = "Run($event)"
    }

    /** One of the owner's lines of a record: his request, an answer, steering, a "continue", or words that came too late. */
    @Serializable
    @SerialName("owner-line")
    data class OwnerLine(
        val line: OwnerLineKind,
        val text: String,
        val channel: @Serializable(with = InputChannelWords::class) InputChannel?,
    ) : TranscriptEvent {
        override val kind: EventKind get() = EventKind.OWNER_LINE
        override val runId: String? get() = null

        override fun toString(): String = "OwnerLine(line=$line, text=${text.length} chars, channel=$channel)"
    }

    /** One of Kestrel's lines of a record: what it said or asked, a note, or the final answer. */
    @Serializable
    @SerialName("kestrel-line")
    data class KestrelLine(val line: KestrelLineKind, val text: String) : TranscriptEvent {
        override val kind: EventKind get() = EventKind.KESTREL_LINE
        override val runId: String? get() = null

        override fun toString(): String = "KestrelLine(line=$line, text=${text.length} chars)"
    }

    /**
     * The suggestions that a verified task's turn made (spec 22.8.1; plan 8E), by their random ids only: their texts and
     * states are the store's, which the transcript's card reads, so that an answer on the Review tab shows on the card too.
     */
    @Serializable
    @SerialName("suggested")
    data class Suggested(val suggestions: List<String>) : TranscriptEvent {
        override val kind: EventKind get() = EventKind.SUGGESTED
        override val runId: String? get() = null

        override fun toString(): String = "Suggested(${suggestions.size})"
    }
}

/** An event's kind, as the table's plain column `kind` names it ([wire]). */
enum class EventKind(val wire: String) {
    RUN_STARTED("run-started"),
    RUN_INPUT("run-input"),
    REQUEST_SENT("request-sent"),
    RESPONSE_RECEIVED("response-received"),
    REQUEST_FAILED("request-failed"),
    CALL_DECIDED("call-decided"),
    RESULT_SENT("result-sent"),
    MESSAGE_SENT("message-sent"),
    GUIDANCE_ARRIVED("guidance-arrived"),
    RUN_ENDED("run-ended"),
    OWNER_LINE("owner-line"),
    KESTREL_LINE("kestrel-line"),
    SUGGESTED("suggested"),
    ;

    companion object {
        fun of(event: TurnEvent): EventKind = when (event) {
            is TurnEvent.RunStarted -> RUN_STARTED
            is TurnEvent.RunInput -> RUN_INPUT
            is TurnEvent.RequestSent -> REQUEST_SENT
            is TurnEvent.ResponseReceived -> RESPONSE_RECEIVED
            is TurnEvent.RequestFailed -> REQUEST_FAILED
            is TurnEvent.CallDecided -> CALL_DECIDED
            is TurnEvent.ResultSent -> RESULT_SENT
            is TurnEvent.MessageSent -> MESSAGE_SENT
            is TurnEvent.GuidanceArrived -> GUIDANCE_ARRIVED
            is TurnEvent.RunEnded -> RUN_ENDED
        }

        /** The kind that [wire] names, or null for a kind of a later version, which a reader leaves out. */
        fun ofWire(wire: String): EventKind? = entries.firstOrNull { it.wire == wire }
    }
}

/** The owner's lines of a record (`LineKind`'s owner's kinds, and the request), stored by [wire]. */
@Serializable(with = OwnerLineKind.Words::class)
enum class OwnerLineKind(val wire: String) {
    REQUEST("request"),
    ANSWERED("answered"),
    STEERED("steered"),
    CONTINUED("continued"),
    TOO_LATE("too-late"),
    ;

    object Words : FixedWords<OwnerLineKind>("OwnerLineKind", OwnerLineKind.entries, OwnerLineKind::wire)
}

/** Kestrel's lines of a record (`LineKind`'s other kinds, and the final answer), stored by [wire]. */
@Serializable(with = KestrelLineKind.Words::class)
enum class KestrelLineKind(val wire: String) {
    SAID("said"),
    ASKED("asked"),
    NOTE("note"),
    ANSWER("answer"),
    ;

    object Words : FixedWords<KestrelLineKind>("KestrelLineKind", KestrelLineKind.entries, KestrelLineKind::wire)
}

/** The channel of an owner's line, as an event stores it ([TranscriptEvent.OwnerLine]). */
object InputChannelWords : FixedWords<InputChannel>("InputChannel", InputChannel.entries, { channel ->
    when (channel) {
        InputChannel.VOICE -> "voice"
        InputChannel.TEXT -> "text"
    }
})
