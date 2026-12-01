package dev.kestrel.conversation.transcript

import dev.kestrel.conversation.model.ConversationId
import java.security.SecureRandom

/** An event to store (plan 8A): its conversation, the number of its command's record, the event, and when it came on the wall clock. */
data class PendingEvent(val conversation: ConversationId, val command: Int, val event: TranscriptEvent, val atWall: Long)

/**
 * An event as a page gives it (spec 22.2.4): its id, its number, its record, its run, its [kind] (null for a kind of a
 * later version), its time, its [summary] (null when it cannot be read) and whether the bound [removed] its details.
 * toString prints only kinds and numbers.
 */
class EventSummary(
    val id: String,
    val seq: Long,
    val command: Int,
    val runId: String?,
    val kind: EventKind?,
    val atWall: Long,
    val summary: TurnSummary?,
    val removed: Boolean,
) {
    override fun toString(): String = "EventSummary(seq=$seq, kind=$kind, command=$command, summary=$summary, removed=$removed)"
}

/** An event read whole (spec 22.2.4). */
sealed interface EventDetails {
    /** The event, and how many characters its own bound left out of it ([cut]). */
    class Readable(val event: TranscriptEvent, val cut: Int) : EventDetails {
        override fun toString(): String = "Readable($event, cut=$cut)"
    }

    /** The bound of its conversation removed its details ([TranscriptTexts.REMOVED]). */
    data object Removed : EventDetails

    /**
     * The event was too large to keep even after its texts were cut ([TranscriptTexts.TOO_LARGE]); its summary is whole,
     * and [cut] counts the characters that were cut before.
     */
    data class TooLarge(val cut: Int) : EventDetails

    /** Its details fail their check, are damaged, or pass their bound. */
    data object Unreadable : EventDetails

    /** There is no such event, or its conversation was deleted. */
    data object Gone : EventDetails
}

/**
 * The transcript of every conversation (spec 22.2; plan 8A) over [archive]: [append] encodes one conversation's events
 * ([TranscriptCodec]) and stores them in one transaction with its next numbers, within [CONVERSATION_DETAILS_BYTES] of
 * details; [page] reads the summaries in pages by `seq`; [details] reads one event whole. Each event gets a random 128-bit
 * id from [random]. The conversation's engine is its only writer, through its [TranscriptQueue].
 */
class TranscriptStore(private val archive: TranscriptArchive, private val random: SecureRandom = SecureRandom()) {
    /**
     * Stores [events], all of [conversation], in one transaction, and returns their numbers; or null, storing nothing, when
     * the conversation does not exist: a deletion took it, and its events with it. It throws, and stores nothing, when the
     * transaction failed.
     */
    suspend fun append(conversation: ConversationId, events: List<PendingEvent>): List<Long>? {
        require(events.all { it.conversation == conversation }) { "One append stores the events of one conversation" }
        if (events.isEmpty()) return emptyList()
        val rows = events.map { pending ->
            val encoded = TranscriptCodec.encode(pending.event)
            TranscriptRow(newId(), conversation.value, pending.command, pending.event.runId, pending.event.kind.wire, pending.atWall, encoded.summary, encoded.details)
        }
        return archive.append(conversation.value, rows, CONVERSATION_DETAILS_BYTES)
    }

    suspend fun page(conversation: ConversationId, afterSeq: Long = 0, limit: Int = PAGE): List<EventSummary> =
        archive.page(conversation.value, afterSeq, limit).map { read ->
            EventSummary(read.id, read.seq, read.command, read.runId, EventKind.ofWire(read.kind), read.atWall, read.summary?.let(TranscriptCodec::summary), read.removed)
        }

    suspend fun details(conversation: ConversationId, seq: Long): EventDetails = when (val read = archive.details(conversation.value, seq)) {
        is TranscriptDetailsRead.Readable -> TranscriptCodec.details(read.details)?.let { decoded ->
            decoded.event?.let { EventDetails.Readable(it, decoded.cut) } ?: EventDetails.TooLarge(decoded.cut)
        } ?: EventDetails.Unreadable
        TranscriptDetailsRead.Removed -> EventDetails.Removed
        TranscriptDetailsRead.Unreadable -> EventDetails.Unreadable
        TranscriptDetailsRead.Gone -> EventDetails.Gone
    }

    private fun newId(): String = ByteArray(ID_BYTES).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    override fun toString(): String = "TranscriptStore"

    companion object {
        /** The summaries that one page reads (spec 22.2.4). */
        const val PAGE = 100

        /** The compressed details that one conversation keeps at most (spec 22.2.3). */
        const val CONVERSATION_DETAILS_BYTES = 32L * 1024 * 1024

        private const val ID_BYTES = 16
    }
}
