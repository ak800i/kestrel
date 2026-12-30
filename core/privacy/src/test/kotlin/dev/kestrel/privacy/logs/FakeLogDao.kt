package dev.kestrel.privacy.logs

import dev.kestrel.privacy.db.LogDao
import dev.kestrel.privacy.db.LogEntryRow

/** Mimics the SQL in [LogDao]; KestrelDatabaseTest checks the real queries on a device. */
internal class FakeLogDao : LogDao {
    val rows = mutableListOf<LogEntryRow>()
    private var nextId = 1L
    var purges = 0
    var failNextPurge = false
    var failNextInsert = false
    override suspend fun insert(row: LogEntryRow): Long {
        if (failNextInsert) {
            failNextInsert = false
            throw IllegalStateException("the disk is full")
        }
        val id = nextId++
        rows += LogEntryRow(id, row.log, row.timestampMillis, row.payload, row.open)
        return id
    }

    override suspend fun replace(id: Long, payload: ByteArray, open: Boolean): Int {
        val index = rows.indexOfFirst { it.id == id }
        if (index < 0) return 0
        val row = rows[index]
        rows[index] = LogEntryRow(row.id, row.log, row.timestampMillis, payload, open)
        return 1
    }

    override suspend fun openEntries(log: String): List<LogEntryRow> = rows.filter { it.log == log && it.open }

    override suspend fun newest(log: String, limit: Int): List<LogEntryRow> =
        rows.filter { it.log == log }
            .sortedWith(compareByDescending<LogEntryRow> { it.timestampMillis }.thenByDescending { it.id })
            .take(limit)

    override suspend fun newestBefore(log: String, beforeMillis: Long, beforeId: Long, limit: Int): List<LogEntryRow> =
        rows.filter { it.log == log && (it.timestampMillis < beforeMillis || (it.timestampMillis == beforeMillis && it.id < beforeId)) }
            .sortedWith(compareByDescending<LogEntryRow> { it.timestampMillis }.thenByDescending { it.id })
            .take(limit)

    // The largest number of rows that one paged query asked for, and that one returned.
    var largestPageAsked = 0
    var largestPageReturned = 0

    // Every row that the paged queries returned, by its ID, so that a test sees which rows a paged read touched.
    val pagedRowIds = mutableListOf<Long>()

    // How many export reads work before the next one fails, as a damaged database's would.
    var pagedReadsBeforeFailure = Int.MAX_VALUE

    override suspend fun oldestAfter(log: String, afterMillis: Long, afterId: Long, limit: Int): List<LogEntryRow> {
        if (pagedReadsBeforeFailure-- <= 0) throw IllegalStateException("the disk is full")
        largestPageAsked = maxOf(largestPageAsked, limit)
        return rows.filter { it.log == log && (it.timestampMillis > afterMillis || (it.timestampMillis == afterMillis && it.id > afterId)) }
            .sortedWith(compareBy<LogEntryRow> { it.timestampMillis }.thenBy { it.id })
            .take(limit)
            .also { page ->
                largestPageReturned = maxOf(largestPageReturned, page.size)
                pagedRowIds += page.map { it.id }
            }
    }

    override suspend fun writtenAfter(log: String, id: Long, limit: Int): List<LogEntryRow> =
        rows.filter { it.log == log && it.id > id }.sortedBy { it.id }.take(limit)

    override suspend fun newestId(log: String): Long? = rows.filter { it.log == log }.maxOfOrNull { it.id }

    override suspend fun deleteOutside(oldestMillis: Long, newestMillis: Long): Int {
        purges++
        if (failNextPurge) {
            failNextPurge = false
            throw IllegalStateException("the disk is full")
        }
        val outside = rows.filter { it.timestampMillis < oldestMillis || it.timestampMillis > newestMillis }
        rows.removeAll(outside)
        return outside.size
    }

    override suspend fun delete(id: Long): Int = if (rows.removeIf { it.id == id }) 1 else 0

    override suspend fun deleteAll(): Int = deleteEveryEntry()

    override fun deleteEveryEntry(): Int {
        val count = rows.size
        rows.clear()
        return count
    }
}
