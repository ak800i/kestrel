package dev.kestrel.conversation.transcript

import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.model.ConversationId
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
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

/** The summaries of [events], which one append of [conversation] has just stored (plan 8B). toString prints only a count. */
class StoredEvents(val conversation: ConversationId, val events: List<EventSummary>) {
    override fun toString(): String = "StoredEvents(events=${events.size})"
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
 * The transcript of every conversation (spec 22.2; plans 8A and 8B) over [archive]: [append] encodes one conversation's
 * events ([TranscriptCodec]) and stores them in one transaction with its next numbers, within [CONVERSATION_DETAILS_BYTES]
 * of details, and gives their summaries from memory to [appended]; [page] and [before] read the summaries in pages by
 * `seq`, [runs] the runs' starts and ends alone, [outline] them with the lines between the steps, and [details] one event whole; [closeUnfinished] ends the runs that the
 * end of an earlier process cut. Each event gets a random 128-bit id from [random]. The conversation's engine is its only
 * writer, through its [TranscriptQueue] and its restore and switch; the conversation screen reads it.
 */
class TranscriptStore(private val archive: TranscriptArchive, private val random: SecureRandom = SecureRandom()) {
    private val stored = MutableSharedFlow<StoredEvents>(extraBufferCapacity = APPENDED_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * The summaries of each append that stored its events, as it encoded them, for the open screen (spec 22.2.4: "the open
     * command's newest events come from memory as they arrive"). A listener that falls behind loses the oldest; it reads the
     * numbers that it missed from [page], because every number of a conversation is one sequence.
     */
    val appended: SharedFlow<StoredEvents> = stored.asSharedFlow()

    /**
     * Stores [events], all of [conversation], in one transaction, and returns their numbers; or null, storing nothing, when
     * the conversation does not exist: a deletion took it, and its events with it. It throws, and stores nothing, when the
     * transaction failed.
     */
    suspend fun append(conversation: ConversationId, events: List<PendingEvent>): List<Long>? {
        require(events.all { it.conversation == conversation }) { "One append stores the events of one conversation" }
        if (events.isEmpty()) return emptyList()
        val encoded = events.map { TranscriptCodec.encode(it.event) }
        val rows = events.zip(encoded) { pending, form ->
            TranscriptRow(newId(), conversation.value, pending.command, pending.event.runId, pending.event.kind.wire, pending.atWall, form.summary, form.details)
        }
        val numbers = archive.append(conversation.value, rows, CONVERSATION_DETAILS_BYTES) ?: return null
        val summaries = rows.indices.map { i ->
            EventSummary(rows[i].id, numbers[i], rows[i].command, rows[i].runId, events[i].event.kind, rows[i].atWall, encoded[i].shown, removed = false)
        }
        stored.tryEmit(StoredEvents(conversation, summaries))
        return numbers
    }

    suspend fun page(conversation: ConversationId, afterSeq: Long = 0, limit: Int = PAGE): List<EventSummary> =
        archive.page(conversation.value, afterSeq, limit).map(::summaryOf)

    /** The newest [limit] summaries of [conversation]'s events before [beforeSeq], in their order (spec 22.2.4; plan 8B). */
    suspend fun before(conversation: ConversationId, beforeSeq: Long, limit: Int = PAGE): List<EventSummary> =
        archive.before(conversation.value, beforeSeq, limit).map(::summaryOf)

    /**
     * What stands between [conversation]'s steps, in its order ([OUTLINE]): the runs' starts and ends, which the turns'
     * footers and the total read, and every line and suggestion, so that a reader of one page knows where in its task the
     * page's steps stand (spec 22.2.4).
     */
    suspend fun outline(conversation: ConversationId): List<EventSummary> =
        archive.ofKinds(conversation.value, OUTLINE.mapTo(HashSet()) { it.wire }).map(::summaryOf)

    /** The starts and ends of [conversation]'s runs, in their order (plan 8B). */
    suspend fun runs(conversation: ConversationId): List<EventSummary> =
        archive.ofKinds(conversation.value, RUN_KINDS).map(::summaryOf)

    /**
     * Closes every run of [conversation] that has no end and is not one of the runs that this process still [running]: the
     * end of an earlier process cut it, so it never got its own (plan 8B). Each gets a [TurnEvent.RunEnded] with the end
     * `interrupted` and the totals that its stored events know ([InterruptedRun]), under its command, after the
     * conversation's newest event, at [atWall]; a resumed goal's new run stays a run of its own. Returns how many it closed.
     * It throws, and stores nothing, when a read or the append failed.
     */
    suspend fun closeUnfinished(conversation: ConversationId, running: Set<String>, atWall: Long): Int {
        val runs = runs(conversation)
        val ended = runs.filter { it.kind == EventKind.RUN_ENDED }.mapNotNullTo(HashSet()) { it.runId }
        val cut = runs.filter { it.kind == EventKind.RUN_STARTED }.mapNotNull { start -> start.runId?.takeIf { it !in ended && it !in running }?.let { start to it } }
        if (cut.isEmpty()) return 0
        val closing = cut.map { (start, run) ->
            val events = archive.ofRun(conversation.value, run).map(::summaryOf)
            PendingEvent(conversation, start.command, TranscriptEvent.Run(InterruptedRun.end(run, events)), atWall)
        }
        return append(conversation, closing)?.size ?: 0
    }

    private fun summaryOf(read: TranscriptSummaryRead) =
        EventSummary(read.id, read.seq, read.command, read.runId, EventKind.ofWire(read.kind), read.atWall, read.summary?.let(TranscriptCodec::summary), read.removed)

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

        // The appends that a listener of [appended] may fall behind by before it loses the oldest.
        private const val APPENDED_BUFFER = 64

        /** The kinds of the events that [outline] reads. */
        val OUTLINE: Set<EventKind> = setOf(EventKind.RUN_STARTED, EventKind.RUN_ENDED, EventKind.OWNER_LINE, EventKind.KESTREL_LINE, EventKind.SUGGESTED)

        private val RUN_KINDS = setOf(EventKind.RUN_STARTED.wire, EventKind.RUN_ENDED.wire)
    }
}
