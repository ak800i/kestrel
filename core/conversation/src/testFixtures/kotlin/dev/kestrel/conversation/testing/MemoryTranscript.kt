package dev.kestrel.conversation.testing

import dev.kestrel.conversation.transcript.TranscriptArchive
import dev.kestrel.conversation.transcript.TranscriptDetailsRead
import dev.kestrel.conversation.transcript.TranscriptRow
import dev.kestrel.conversation.transcript.TranscriptSummaryRead
import java.io.IOException

/**
 * The transcript's table in memory, for the JVM tests (plan 8A), as plan 8A's `TurnEventDao` keeps it: its rows with their
 * numbers, one sequence per conversation, the bound of each conversation's details, and the check of the append's
 * conversation, which leaves out the events of a conversation that [conversations] does not hold, and the foreign key,
 * which [MemoryArchive] applies when it deletes a conversation. [unreadable] names the events whose columns fail their
 * check; [limits] keeps each append's bound; [appends] names each append's conversation, also of those that failed or found
 * it gone.
 */
class MemoryTranscript(private val conversations: () -> Set<String>) : TranscriptArchive {
    class Row(
        val id: String,
        val conversation: String,
        val seq: Long,
        val command: Int,
        val runId: String?,
        val kind: String,
        val atWall: Long,
        val summary: ByteArray,
        var details: ByteArray?,
    ) {
        override fun toString(): String = "Row(seq=$seq, kind=$kind, details=${details?.size})"
    }

    val rows = mutableListOf<Row>()
    val unreadable = mutableSetOf<String>()
    val limits = mutableListOf<Long>()

    val appends = mutableListOf<String>()

    /** The next [failingAppends] appends of a conversation that exists throw before they change anything, as a full disk does. */
    var failingAppends = 0

    /** Every append of these conversations throws before it changes anything, as a damaged table would make it. */
    val failingConversations = mutableSetOf<String>()

    override suspend fun append(conversation: String, rows: List<TranscriptRow>, detailsLimit: Long): List<Long>? {
        appends += conversation
        require(rows.all { it.conversation == conversation }) { "One append stores the events of one conversation" }
        if (conversation !in conversations()) return null
        if (failingAppends > 0) {
            failingAppends--
            throw IOException("the disk is full")
        }
        if (conversation in failingConversations) throw IOException("the disk is full")
        limits += detailsLimit
        val numbers = rows.map { row ->
            val seq = (of(row.conversation).lastOrNull()?.seq ?: 0) + 1
            this.rows += Row(row.id, row.conversation, seq, row.command, row.runId, row.kind, row.atWall, row.summary.copyOf(), row.details.copyOf())
            seq
        }
        keepWithin(conversation, detailsLimit)
        return numbers
    }

    override suspend fun page(conversation: String, afterSeq: Long, limit: Int): List<TranscriptSummaryRead> =
        of(conversation).filter { it.seq > afterSeq }.take(limit).map(::read)

    override suspend fun before(conversation: String, beforeSeq: Long, limit: Int): List<TranscriptSummaryRead> =
        of(conversation).filter { it.seq < beforeSeq }.takeLast(limit).map(::read)

    override suspend fun ofKinds(conversation: String, kinds: Set<String>): List<TranscriptSummaryRead> =
        of(conversation).filter { it.kind in kinds }.map(::read)

    override suspend fun ofRun(conversation: String, run: String): List<TranscriptSummaryRead> =
        of(conversation).filter { it.runId == run }.map(::read)

    private fun read(row: Row) =
        TranscriptSummaryRead(row.id, row.seq, row.command, row.runId, row.kind, row.atWall, if (row.id in unreadable) null else row.summary.copyOf(), row.details == null)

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
