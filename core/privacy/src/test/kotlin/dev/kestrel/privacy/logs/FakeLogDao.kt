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

    // The largest number of rows that one export query asked for.
    var largestExportRead = 0

    // How many export reads work before the next one fails, as a damaged database's would.
    var exportReadsBeforeFailure = Int.MAX_VALUE

    override suspend fun oldestAfter(log: String, afterMillis: Long, afterId: Long, limit: Int): List<LogEntryRow> {
        if (exportReadsBeforeFailure-- <= 0) throw IllegalStateException("the disk is full")
        largestExportRead = maxOf(largestExportRead, limit)
        return rows.filter { it.log == log && (it.timestampMillis > afterMillis || (it.timestampMillis == afterMillis && it.id > afterId)) }
            .sortedWith(compareBy<LogEntryRow> { it.timestampMillis }.thenBy { it.id })
            .take(limit)
    }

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
