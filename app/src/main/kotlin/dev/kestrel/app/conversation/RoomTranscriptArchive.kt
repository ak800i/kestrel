package dev.kestrel.app.conversation

import dev.kestrel.conversation.transcript.TranscriptArchive
import dev.kestrel.conversation.transcript.TranscriptDetailsRead
import dev.kestrel.conversation.transcript.TranscriptRow
import dev.kestrel.conversation.transcript.TranscriptSummaryRead
import dev.kestrel.privacy.conversations.PlainTurnEvent
import dev.kestrel.privacy.conversations.StoredTurnDetails
import dev.kestrel.privacy.conversations.StoredTurnSummary
import dev.kestrel.privacy.conversations.TurnEventArchiveStore

/**
 * :core:conversation's transcript on :core:privacy's encrypted table (spec 22.2.3; plan 8A). The summary's JSON and the
 * compressed details travel as the bytes that the transcript's store gives, and the table encrypts them under the key
 * kestrel.conversations; the plain columns stay plain. A summary that fails its check reads as none, and details that fail
 * theirs as unreadable. The table's foreign key deletes an event with its conversation, so the port deletes nothing.
 */
internal class RoomTranscriptArchive(private val table: TurnEventArchiveStore) : TranscriptArchive {
    override suspend fun append(conversation: String, rows: List<TranscriptRow>, detailsLimit: Long): List<Long>? =
        table.append(conversation, rows.map { PlainTurnEvent(it.id, it.conversation, it.command, it.runId, it.kind, it.atWall, it.summary, it.details) }, detailsLimit)

    override suspend fun page(conversation: String, afterSeq: Long, limit: Int): List<TranscriptSummaryRead> =
        table.page(conversation, afterSeq, limit).map(::read)

    override suspend fun before(conversation: String, beforeSeq: Long, limit: Int): List<TranscriptSummaryRead> =
        table.before(conversation, beforeSeq, limit).map(::read)

    override suspend fun ofKinds(conversation: String, kinds: Set<String>): List<TranscriptSummaryRead> =
        table.ofKinds(conversation, kinds).map(::read)

    override suspend fun ofRun(conversation: String, run: String): List<TranscriptSummaryRead> =
        table.ofRun(conversation, run).map(::read)

    private fun read(it: StoredTurnSummary) = TranscriptSummaryRead(it.id, it.seq, it.command, it.runId, it.kind, it.atMillis, it.summary, it.removed)

    override suspend fun details(conversation: String, seq: Long): TranscriptDetailsRead =
        when (val read = table.details(conversation, seq)) {
            is StoredTurnDetails.Readable -> TranscriptDetailsRead.Readable(read.details)
            StoredTurnDetails.Removed -> TranscriptDetailsRead.Removed
            StoredTurnDetails.FailedCheck -> TranscriptDetailsRead.Unreadable
            StoredTurnDetails.Gone -> TranscriptDetailsRead.Gone
        }
}
