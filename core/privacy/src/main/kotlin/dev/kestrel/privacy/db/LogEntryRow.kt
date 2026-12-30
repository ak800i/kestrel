package dev.kestrel.privacy.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * One entry of the activity log or the network log. Only the payload is sensitive, and it is encrypted. [open] marks a
 * network entry whose request has not ended yet, so that Kestrel finds such entries without decrypting the log (design
 * D14 of sub-project 6; version 4 of the database, plan 6D). It is the last column, after the payload, as SQLite's
 * `ALTER TABLE … ADD COLUMN` of the migration from version 3 puts it.
 */
@Entity(
    tableName = "log_entries",
    indices = [Index(value = ["log", "timestamp_millis"]), Index(value = ["timestamp_millis"])],
)
class LogEntryRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val log: String,
    @ColumnInfo(name = "timestamp_millis") val timestampMillis: Long,
    val payload: ByteArray,
    @ColumnInfo(name = "open", defaultValue = "0") val open: Boolean = false,
)

@Dao
interface LogDao {
    @Insert
    suspend fun insert(row: LogEntryRow): Long

    @Query("SELECT * FROM log_entries WHERE log = :log ORDER BY timestamp_millis DESC, id DESC LIMIT :limit")
    suspend fun newest(log: String, limit: Int): List<LogEntryRow>

    /** Up to [limit] entries of [log] that come before the entry at ([beforeMillis], [beforeId]), newest first. */
    @Query(
        "SELECT * FROM log_entries WHERE log = :log AND (timestamp_millis < :beforeMillis OR " +
            "(timestamp_millis = :beforeMillis AND id < :beforeId)) ORDER BY timestamp_millis DESC, id DESC LIMIT :limit",
    )
    suspend fun newestBefore(log: String, beforeMillis: Long, beforeId: Long, limit: Int): List<LogEntryRow>

    /** Up to [limit] entries of [log] that come after the entry at ([afterMillis], [afterId]), oldest first, for the paged reads of the logs. */
    @Query(
        "SELECT * FROM log_entries WHERE log = :log AND (timestamp_millis > :afterMillis OR " +
            "(timestamp_millis = :afterMillis AND id > :afterId)) ORDER BY timestamp_millis ASC, id ASC LIMIT :limit",
    )
    suspend fun oldestAfter(log: String, afterMillis: Long, afterId: Long, limit: Int): List<LogEntryRow>

    /** Up to [limit] entries of [log] written after the entry [id], in the order of their IDs, which only grow. */
    @Query("SELECT * FROM log_entries WHERE log = :log AND id > :id ORDER BY id ASC LIMIT :limit")
    suspend fun writtenAfter(log: String, id: Long, limit: Int): List<LogEntryRow>

    @Query("SELECT MAX(id) FROM log_entries WHERE log = :log")
    suspend fun newestId(log: String): Long?

    /** Deletes the entries dated before [oldestMillis] or after [newestMillis]. */
    @Query("DELETE FROM log_entries WHERE timestamp_millis < :oldestMillis OR timestamp_millis > :newestMillis")
    suspend fun deleteOutside(oldestMillis: Long, newestMillis: Long): Int

    /** Replaces the payload of the entry [id] and its [LogEntryRow.open] mark; returns 0 when the entry no longer exists. */
    @Query("UPDATE log_entries SET payload = :payload, open = :open WHERE id = :id")
    suspend fun replace(id: Long, payload: ByteArray, open: Boolean): Int

    /** The entries of [log] that are marked open: the network entries whose request has not ended. */
    @Query("SELECT * FROM log_entries WHERE log = :log AND open = 1")
    suspend fun openEntries(log: String): List<LogEntryRow>

    @Query("DELETE FROM log_entries WHERE id = :id")
    suspend fun delete(id: Long): Int

    @Query("DELETE FROM log_entries")
    suspend fun deleteAll(): Int

    /**
     * Deletes both logs on the calling thread, in the caller's transaction: what "delete history" deletes with the
     * conversations.
     */
    @Query("DELETE FROM log_entries")
    fun deleteEveryEntry(): Int
}
