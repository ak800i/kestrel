package dev.kestrel.conversation.testing

import dev.kestrel.conversation.transcript.TranscriptArchive
import dev.kestrel.conversation.transcript.TranscriptDetailsRead
import dev.kestrel.conversation.transcript.TranscriptRow
import dev.kestrel.conversation.transcript.TranscriptSummaryRead
import java.io.IOException

/**
 * The transcript's table in memory, for the JVM tests (plan 8A), as plan 8A's `TurnEventDao` keeps it: its rows with their
 * numbers, one sequence per conversation, the bound of each conversation's details, and the foreign key, which refuses a
 * batch with an event of a conversation that [conversations] does not hold and which [MemoryArchive] applies when it
 * deletes a conversation. [unreadable] names the events whose columns fail their check; [limits] keeps each append's bound.
 */
class MemoryTranscript(private val conversations: () -> Set<String>) : TranscriptArchive {
    class Row(
        val id: String,
        val conversation: String,
        val seq: Long,
        val command: Int,
        val runId: String?,
        val kind: String,
        val atMillis: Long,
        val summary: ByteArray,
        var details: ByteArray?,
    ) {
        override fun toString(): String = "Row(seq=$seq, kind=$kind, details=${details?.size})"
    }

    val rows = mutableListOf<Row>()
    val unreadable = mutableSetOf<String>()
    val limits = mutableListOf<Long>()

    /** The next [failingAppends] appends throw before they change anything, as a full disk does. */
    var failingAppends = 0

    override suspend fun append(rows: List<TranscriptRow>, detailsLimit: Long): List<Long> {
        if (failingAppends > 0) {
            failingAppends--
            throw IOException("the disk is full")
        }
        val known = conversations()
        check(rows.all { it.conversation in known }) { "FOREIGN KEY constraint failed" }
        limits += detailsLimit
        val numbers = rows.map { row ->
            val seq = (of(row.conversation).lastOrNull()?.seq ?: 0) + 1
            this.rows += Row(row.id, row.conversation, seq, row.command, row.runId, row.kind, row.atMillis, row.summary.copyOf(), row.details.copyOf())
            seq
        }
        for (conversation in rows.map { it.conversation }.toSet()) keepWithin(conversation, detailsLimit)
        return numbers
    }

    override suspend fun page(conversation: String, afterSeq: Long, limit: Int): List<TranscriptSummaryRead> =
        of(conversation).filter { it.seq > afterSeq }.take(limit).map { row ->
            TranscriptSummaryRead(row.id, row.seq, row.command, row.runId, row.kind, row.atMillis, if (row.id in unreadable) null else row.summary.copyOf(), row.details == null)
        }

    override suspend fun details(conversation: String, seq: Long): TranscriptDetailsRead {
        val row = of(conversation).firstOrNull { it.seq == seq } ?: return TranscriptDetailsRead.Gone
        val details = row.details ?: return TranscriptDetailsRead.Removed
        return if (row.id in unreadable) TranscriptDetailsRead.Unreadable else TranscriptDetailsRead.Readable(details.copyOf())
    }

    /** The events of [conversation] in their order. */
    fun of(conversation: String): List<Row> = rows.filter { it.conversation == conversation }.sortedBy { it.seq }

    /** What the table's foreign key does when [conversation]'s row is deleted. */
    fun removeConversation(conversation: String) {
        rows.removeAll { it.conversation == conversation }
    }

    /** What "delete history" leaves. */
    fun clear() {
        rows.clear()
        unreadable.clear()
    }

    private fun keepWithin(conversation: String, limit: Long) {
        var over = of(conversation).sumOf { it.details?.size?.toLong() ?: 0 } - limit
        for (row in of(conversation).filter { it.details != null }) {
            if (over <= 0) return
            over -= row.details!!.size
            row.details = null
        }
    }

    override fun toString(): String = "MemoryTranscript(rows=${rows.size})"
}
