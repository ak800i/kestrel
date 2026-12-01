package dev.kestrel.conversation.transcript

/**
 * The transcript's table, as the store keeps it (spec 22.2.3; plan 8A): plain columns for order and retention, and a
 * summary and compressed details per event, which only [TranscriptStore] reads. `:app`'s `RoomTranscriptArchive`
 * implements it with `:core:privacy`'s `TurnEventArchiveStore`, which encrypts both under the key `kestrel.conversations`;
 * the JVM tests use the fixtures' `MemoryTranscript`. An event lives as long as its conversation's row: the table deletes
 * it with that row, so the port has no deletion of its own.
 */
interface TranscriptArchive {
    /**
     * Stores [rows], all of [conversation], in one transaction, in their order, with the conversation's next numbers, and
     * keeps its details within [detailsLimit] bytes by clearing its oldest events' details; returns the numbers. When the
     * conversation does not exist, a deletion took it, and the append returns null and stores nothing, checked in the
     * same transaction, so that no deletion can come between. It throws, and stores nothing, when the transaction fails.
     */
    suspend fun append(conversation: String, rows: List<TranscriptRow>, detailsLimit: Long): List<Long>?

    /** The summaries of [conversation]'s events after [afterSeq], in their order, at most [limit]. */
    suspend fun page(conversation: String, afterSeq: Long, limit: Int): List<TranscriptSummaryRead>

    /** The summaries of the newest [limit] of [conversation]'s events before [beforeSeq], in their order (plan 8B). */
    suspend fun before(conversation: String, beforeSeq: Long, limit: Int): List<TranscriptSummaryRead>

    /** The summaries of [conversation]'s events whose kind is one of [kinds], in their order (plan 8B). */
    suspend fun ofKinds(conversation: String, kinds: Set<String>): List<TranscriptSummaryRead>

    /** The summaries of [conversation]'s events of run [run], in their order (plan 8B). */
    suspend fun ofRun(conversation: String, run: String): List<TranscriptSummaryRead>

    /** The details of [conversation]'s event [seq]. */
    suspend fun details(conversation: String, seq: Long): TranscriptDetailsRead
}

/** An event to store: its plain columns, its summary and its compressed details. toString prints only sizes. */
class TranscriptRow(
    val id: String,
    val conversation: String,
    val command: Int,
    val runId: String?,
    val kind: String,
    val atWall: Long,
    val summary: ByteArray,
    val details: ByteArray,
) {
    override fun toString(): String = "TranscriptRow(kind=$kind, command=$command, summary=${summary.size} bytes, details=${details.size} bytes)"
}

/** An event as a page reads it: [summary] is null when it cannot be read; [removed] says that the bound cleared its details. */
class TranscriptSummaryRead(
    val id: String,
    val seq: Long,
    val command: Int,
    val runId: String?,
    val kind: String,
    val atWall: Long,
    val summary: ByteArray?,
    val removed: Boolean,
) {
    override fun toString(): String = "TranscriptSummaryRead(seq=$seq, kind=$kind, summary=${summary?.size}, removed=$removed)"
}

/** An event's details as one read gives them. */
sealed interface TranscriptDetailsRead {
    class Readable(val details: ByteArray) : TranscriptDetailsRead {
        override fun toString(): String = "Readable(${details.size} bytes)"
    }

    data object Removed : TranscriptDetailsRead

    data object Unreadable : TranscriptDetailsRead

    data object Gone : TranscriptDetailsRead
}
