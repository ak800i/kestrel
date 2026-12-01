package dev.kestrel.privacy.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction

/**
 * One event of a conversation's transcript (spec 22.2.3; plan 8A, version 5 of the database). The plain columns keep and
 * order it: its random 128-bit id, its conversation, its number in the conversation's one sequence ([seq]), the number of
 * the command's record, its run, its kind and its time. [summary] (what a collapsed row shows) and [details] (the whole
 * event, compressed with Deflate) are encrypted under the key kestrel.conversations, each bound to the row's id and its
 * column; [details] is null once the bound of a conversation cleared it. The foreign key deletes a conversation's events
 * in the statement that deletes the conversation, so in its transaction, whichever deletion it is, and refuses an event of
 * a conversation that does not exist, which [TurnEventDao.append] leaves out before it.
 */
@Entity(
    tableName = "turn_events",
    foreignKeys = [ForeignKey(entity = ConversationRow::class, parentColumns = ["id"], childColumns = ["conversation_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["conversation_id", "seq"], unique = true)],
)
class TurnEventRow(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "conversation_id") val conversationId: String,
    val seq: Long,
    val command: Int,
    @ColumnInfo(name = "run_id") val runId: String?,
    val kind: String,
    @ColumnInfo(name = "at_millis") val atMillis: Long,
    val summary: ByteArray,
    val details: ByteArray?,
)

/** An event as a page gives it: its plain columns, its summary, and whether its details were [removed]. */
class TurnEventSummaryRead(
    val id: String,
    val seq: Long,
    val command: Int,
    @ColumnInfo(name = "run_id") val runId: String?,
    val kind: String,
    @ColumnInfo(name = "at_millis") val atMillis: Long,
    val summary: ByteArray,
    val removed: Boolean,
)

/** An event's details as one read gives them: null once the bound cleared them. */
class TurnEventDetailsRead(val id: String, val details: ByteArray?)

/** An event's id and the size of its details as stored. */
class DetailsSize(val id: String, val size: Long)

/**
 * The transcript's table (spec 22.2.3; plan 8A). Its functions block: `TurnEventArchiveStore` calls them on its own
 * dispatcher. [append] is one transaction of one conversation, so that its numbers stay one sequence, its details stay
 * within their bound whatever runs beside it, and no deletion comes between the check that it exists and its events. A summary is small and details hold at most 64 KB compressed, so every row
 * fits Android's cursor window of 2 MB, which is all that a read needs: a page of any length is read one window after
 * another.
 */
@Dao
abstract class TurnEventDao {
    /**
     * Stores [rows], all of [conversation], in one transaction, in their order, with the conversation's next numbers,
     * whatever [rows] holds as `seq`, and returns the numbers. Then the conversation keeps at most [detailsLimit] bytes of
     * details: its oldest events' details are cleared until it fits, and their summaries stay. When the conversation does
     * not exist, a deletion took it and its events with it: the append stores nothing and returns null. The foreign key
     * still refuses an event of another conversation, and a failure stores nothing.
     */
    @Transaction
    open fun append(conversation: String, rows: List<TurnEventRow>, detailsLimit: Long): List<Long>? {
        require(rows.all { it.conversationId == conversation }) { "One append stores the events of one conversation" }
        if (!exists(conversation)) return null
        var seq = lastSeq(conversation)
        val numbers = rows.map { row ->
            seq++
            insert(TurnEventRow(row.id, row.conversationId, seq, row.command, row.runId, row.kind, row.atMillis, row.summary, row.details))
            seq
        }
        keepWithin(conversation, detailsLimit)
        return numbers
    }

    /** The summaries of [conversation]'s events after [afterSeq], in their order, at most [limit]. */
    @Query("SELECT id, seq, command, run_id, kind, at_millis, summary, details IS NULL AS removed FROM turn_events WHERE conversation_id = :conversation AND seq > :afterSeq ORDER BY seq ASC LIMIT :limit")
    abstract fun page(conversation: String, afterSeq: Long, limit: Int): List<TurnEventSummaryRead>

    /** The newest [limit] summaries of [conversation]'s events before [beforeSeq], newest first (plan 8B). */
    @Query("SELECT id, seq, command, run_id, kind, at_millis, summary, details IS NULL AS removed FROM turn_events WHERE conversation_id = :conversation AND seq < :beforeSeq ORDER BY seq DESC LIMIT :limit")
    abstract fun before(conversation: String, beforeSeq: Long, limit: Int): List<TurnEventSummaryRead>

    /** The summaries of [conversation]'s events whose kind is one of [kinds], in their order (plan 8B). */
    @Query("SELECT id, seq, command, run_id, kind, at_millis, summary, details IS NULL AS removed FROM turn_events WHERE conversation_id = :conversation AND kind IN (:kinds) ORDER BY seq ASC")
    abstract fun ofKinds(conversation: String, kinds: List<String>): List<TurnEventSummaryRead>

    /** The summaries of [conversation]'s events of run [run], in their order (plan 8B). */
    @Query("SELECT id, seq, command, run_id, kind, at_millis, summary, details IS NULL AS removed FROM turn_events WHERE conversation_id = :conversation AND run_id = :run ORDER BY seq ASC")
    abstract fun ofRun(conversation: String, run: String): List<TurnEventSummaryRead>

    /** The details of [conversation]'s event [seq], or null when there is no such event. */
    @Query("SELECT id, details FROM turn_events WHERE conversation_id = :conversation AND seq = :seq")
    abstract fun details(conversation: String, seq: Long): TurnEventDetailsRead?

    // The details of the oldest events go first, a batch at a time, until the conversation's details fit [limit].
    private fun keepWithin(conversation: String, limit: Long) {
        var over = detailsBytes(conversation) - limit
        while (over > 0) {
            val oldest = oldestDetails(conversation, CLEAR_BATCH)
            if (oldest.isEmpty()) return
            val cleared = mutableListOf<String>()
            for (event in oldest) {
                if (over <= 0) break
                cleared += event.id
                over -= event.size
            }
            clearDetails(cleared)
        }
    }

    @Query("SELECT EXISTS (SELECT 1 FROM conversations WHERE id = :conversation)")
    protected abstract fun exists(conversation: String): Boolean

    @Query("SELECT COALESCE(MAX(seq), 0) FROM turn_events WHERE conversation_id = :conversation")
    protected abstract fun lastSeq(conversation: String): Long

    @Insert
    protected abstract fun insert(row: TurnEventRow)

    @Query("SELECT COALESCE(SUM(length(details)), 0) FROM turn_events WHERE conversation_id = :conversation")
    protected abstract fun detailsBytes(conversation: String): Long

    @Query("SELECT id, length(details) AS size FROM turn_events WHERE conversation_id = :conversation AND details IS NOT NULL ORDER BY seq ASC LIMIT :limit")
    protected abstract fun oldestDetails(conversation: String, limit: Int): List<DetailsSize>

    @Query("UPDATE turn_events SET details = NULL WHERE id IN (:ids)")
    protected abstract fun clearDetails(ids: List<String>): Int

    private companion object {
        const val CLEAR_BATCH = 64
    }
}
