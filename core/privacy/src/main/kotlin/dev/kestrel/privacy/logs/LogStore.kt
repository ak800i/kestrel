package dev.kestrel.privacy.logs

import dev.kestrel.privacy.crypto.FieldCipher
import dev.kestrel.privacy.db.LogDao
import dev.kestrel.privacy.db.LogEntryRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.Writer
import java.time.Instant
import javax.crypto.AEADBadTagException

data class LogEntry<T>(val id: Long, val timestampMillis: Long, val event: T)

/**
 * The encrypted activity log and network log, which keep entries for 7 days (design spec, section 13.5). Its functions
 * are safe to call from the main thread, because they encrypt, decrypt and query on [dispatcher].
 *
 * Every append and every deletion of the history take their turns under [order], in the order in which they asked
 * (design 9.7 of sub-project 7): an entry whose append asked before "delete history" is deleted with the history, and
 * one that asked after it stays. [order] is the database's ([dev.kestrel.privacy.db.KestrelDatabase.historyOrder]), so
 * every store of the logs on it shares it.
 *
 * A request's network entry is written when the request starts ([startNetwork]), marked open, and completed when it
 * ends ([finishNetwork]); [closeUnfinished] marks the entries that an earlier process left open as unfinished (design D14
 * of sub-project 6; plan 6D). All three take their turns under [order] too. Only [dev.kestrel.privacy.network.NetworkLogWriter]
 * starts and finishes entries, because a start's ID must reach its end even when the request's caller is cancelled.
 *
 * [changes] counts the changes of the logs, so that a page that shows them can read them again.
 */
class LogStore(
    private val dao: LogDao,
    private val cipher: FieldCipher,
    private val clock: () -> Long,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val order: Mutex = Mutex(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var lastPurgeMillis: Long? = null

    // The network entries that this store started and has not finished, which closeUnfinished leaves open. Only code
    // that holds [order] reads or changes it, so that a start's insert and its ID are one step for closeUnfinished.
    private val startedHere = mutableSetOf<Long>()

    private val changeCount = MutableStateFlow(0L)

    /** Grows after each write or deletion of the logs through this store, "delete history" included. */
    val changes: StateFlow<Long> = changeCount.asStateFlow()

    suspend fun append(event: ActivityEvent) {
        order.withLock { withContext(dispatcher) { insert(ACTIVITY, ActivityEvent.serializer(), event) } }
    }

    /**
     * Appends [event] in [scope], for a caller that cannot wait: it takes its turn under [order] before this returns,
     * so that it is written in the order of the calls, before a deletion of the history that is asked for later.
     */
    fun post(event: ActivityEvent, scope: CoroutineScope): Job = scope.launch(TURN_ON_CALLER, CoroutineStart.UNDISPATCHED) { append(event) }

    /**
     * Runs [block] in its turn under [order], as "delete history" does (design 9.7 of sub-project 7): after every
     * append that asked before it, and before every append that asks while it runs. [changes] grows after it, because
     * the block may change the logs.
     */
    suspend fun <T> inOrder(block: suspend () -> T): T = order.withLock { block() }.also { changed() }

    /**
     * Writes a request's network entry when the request starts, at the start's time and marked open, in its turn under
     * [order], and returns its ID for [finishNetwork].
     */
    internal suspend fun startNetwork(event: NetworkEvent): Long =
        order.withLock {
            withContext(dispatcher) { insert(NETWORK, NetworkEvent.serializer(), event, open = true).also { startedHere += it } }
        }

    /**
     * Completes the network entry [id] with the request's end, which keeps the start's time. An entry that is gone, because
     * "delete history" or the purge removed it while the request ran, stays gone.
     */
    internal suspend fun finishNetwork(id: Long, event: NetworkEvent): Unit =
        order.withLock {
            withContext(dispatcher) {
                if (dao.replace(id, seal(NETWORK, NetworkEvent.serializer(), event), open = false) > 0) changed()
                startedHere -= id
            }
        }

    /**
     * Marks every open network entry that this store did not start as [NetworkOutcome.UNFINISHED], because its request was
     * still running when Android ended Kestrel's process, and returns how many it marked (design spec, section 13.5). An
     * entry that can never be read is deleted, and the activity log says how many were, after the turn under [order],
     * because that note is an append, which takes its own turn.
     */
    suspend fun closeUnfinished(): Int {
        val (closed, unreadable) = order.withLock {
            withContext(dispatcher) {
                var closed = 0
                var unreadable = 0
                for (row in dao.openEntries(NETWORK)) {
                    if (row.id in startedHere) continue
                    val event = decodeOrNull(NETWORK, NetworkEvent.serializer(), row)
                    if (event == null) {
                        dao.delete(row.id)
                        unreadable++
                    } else {
                        val unfinished = event.copy(outcome = NetworkOutcome.UNFINISHED)
                        dao.replace(row.id, seal(NETWORK, NetworkEvent.serializer(), unfinished), open = false)
                        closed++
                    }
                }
                closed to unreadable
            }
        }
        if (closed + unreadable > 0) changed()
        withContext(dispatcher) { noteUnreadable(NETWORK, unreadable) }
        return closed
    }

    suspend fun activity(limit: Int = DEFAULT_LIMIT): List<LogEntry<ActivityEvent>> =
        withContext(dispatcher) { read(ACTIVITY, ActivityEvent.serializer(), limit) }

    suspend fun network(limit: Int = DEFAULT_LIMIT): List<LogEntry<NetworkEvent>> =
        withContext(dispatcher) { read(NETWORK, NetworkEvent.serializer(), limit) }

    /** The ID of the network log's newest entry, or 0 without one: a mark for [networkAfter]. */
    suspend fun networkMark(): Long = withContext(dispatcher) { dao.newestId(NETWORK) ?: 0 }

    /**
     * Gives [page] the network entries written after [mark], a page of [PAGE] at a time. It goes by the entries' IDs and not
     * by their times, because an evaluation may set the device's clock; the debug hook of the egress check reads the web
     * hosts so (web research plan, decision 8). An entry that cannot be read is left out, so that the check misses its host.
     */
    suspend fun networkAfter(mark: Long, page: suspend (List<NetworkEvent>) -> Unit): Unit = withContext(dispatcher) {
        var after = mark
        while (true) {
            val rows = dao.writtenAfter(NETWORK, after, PAGE)
            page(rows.mapNotNull { decodeOrNull(NETWORK, NetworkEvent.serializer(), it) })
            if (rows.size < PAGE) return@withContext
            after = rows.last().id
        }
    }

    /**
     * Reads the activity log from [fromMillis] on (every entry with [Long.MIN_VALUE]), oldest first, and gives it to [page]
     * one page of [PAGE] entries at a time, so that a reader that keeps only what it needs never holds the whole log, which
     * can be tens of megabytes (design D32 item 47 of sub-project 5). The debug hook of the "Ask Kestrel?" offer's counts
     * reads it so (plan 8I, Task 6). An entry that can never be read is left out and deleted, and the log says how many were.
     */
    suspend fun activityFrom(fromMillis: Long, page: suspend (List<LogEntry<ActivityEvent>>) -> Unit): Unit = withContext(dispatcher) {
        purgeExpired()
        noteUnreadable(ACTIVITY, pages(ACTIVITY, ActivityEvent.serializer(), fromMillis, page))
    }

    /**
     * Gives [visit] the activity log's entries from [atMillis] back, newest first, until it answers false, for a reader
     * that looks for one entry near a known time, such as the request of the task that made a network request. It reads a few
     * entries at a time and leaves out one that cannot be read.
     */
    suspend fun activityBack(atMillis: Long, visit: (LogEntry<ActivityEvent>) -> Boolean): Unit = withContext(dispatcher) {
        var beforeMillis = atMillis
        var beforeId = Long.MAX_VALUE
        while (true) {
            val rows = dao.newestBefore(ACTIVITY, beforeMillis, beforeId, BACK_PAGE)
            for (row in rows) {
                val event = decodeOrNull(ACTIVITY, ActivityEvent.serializer(), row) ?: continue
                if (!visit(LogEntry(row.id, row.timestampMillis, event))) return@withContext
            }
            if (rows.size < BACK_PAGE) return@withContext
            beforeMillis = rows.last().timestampMillis
            beforeId = rows.last().id
        }
    }

    /**
     * Deletes the entries of both logs that are older than 7 days. It also deletes entries dated more than a
     * day ahead, which were written while the clock was wrong and would otherwise outlive the 7 days.
     */
    suspend fun purgeExpired(): Int = withContext(dispatcher) {
        val now = clock()
        lastPurgeMillis = now
        dao.deleteOutside(oldestMillis = now - RETENTION_MILLIS, newestMillis = now + FUTURE_TOLERANCE_MILLIS)
            .also { if (it > 0) changed() }
    }

    /**
     * Purges the logs once a day for as long as it runs, for a service that runs for days (design spec, section 13.5).
     * It checks every hour against [clock], because a coroutine's delay stops counting while the phone sleeps. A
     * failed purge goes to [onFailure], and the next check tries again.
     */
    suspend fun keepPurging(onFailure: (Throwable) -> Unit): Nothing {
        var lastPurge: Long? = null
        while (true) {
            val now = clock()
            val last = lastPurge
            // After the clock went back, the interval check alone would wait until the clock caught up again.
            if (last == null || now < last || now - last >= DAILY_PURGE_MILLIS) {
                try {
                    purgeExpired()
                    lastPurge = now
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onFailure(e)
                }
            }
            delay(PURGE_CHECK_MILLIS)
        }
    }

    /**
     * Writes both logs to [output] as a [LogExport] in JSON, with every entry, not only the newest. The logs leave the
     * phone only this way, when the owner exports them to a file of their choice (design spec, section 13.5). It reads and
     * writes [PAGE] entries at a time, so that a log of tens of megabytes never has to fit into memory (design D32
     * item 47 of sub-project 5). An entry that can never be read is left out and deleted, as when the log is read. It
     * flushes [output] and leaves it open. When the export fails, it truncates a file's stream ([FileOutputStream], which
     * a document provider's file gives) to nothing before it throws, so that no cut-off JSON stays in the file; any other
     * stream keeps what was written.
     */
    suspend fun export(output: OutputStream) = withContext(dispatcher) {
        purgeExpired()
        val writer = output.bufferedWriter(Charsets.UTF_8)
        val unreadable = try {
            writer.write("{\"exportedAt\":")
            writer.write(json.encodeToString(String.serializer(), isoTime(clock())))
            writer.write(",\"activity\":[")
            val activity = exportLog(writer, ACTIVITY, ActivityEvent.serializer())
            writer.write("],\"network\":[")
            val network = exportLog(writer, NETWORK, NetworkEvent.serializer())
            writer.write("]}")
            writer.flush()
            activity to network
        } catch (e: Throwable) {
            emptied(output, e)
            throw e
        }
        noteUnreadable(ACTIVITY, unreadable.first)
        noteUnreadable(NETWORK, unreadable.second)
    }

    private fun emptied(output: OutputStream, failure: Throwable) {
        val file = output as? FileOutputStream ?: return
        try {
            file.channel.truncate(0)
        } catch (e: IOException) {
            failure.addSuppressed(e)
        }
    }

    /** Writes the entries of [log], oldest first and separated by commas, page by page; returns how many were unreadable. */
    private suspend fun <T : Any> exportLog(writer: Writer, log: String, serializer: KSerializer<T>): Int {
        val entry = LogExport.Entry.serializer(serializer)
        var first = true
        return pages(log, serializer, fromMillis = Long.MIN_VALUE) { page ->
            for (read in page) {
                if (!first) writer.write(",")
                first = false
                writer.write(json.encodeToString(entry, LogExport.Entry(isoTime(read.timestampMillis), read.event)))
            }
        }
    }

    /**
     * The one paged read of the logs, which [export] and [activityFrom] share: the entries of [log] from [fromMillis] on,
     * oldest first, [PAGE] at a time, each page's readable entries given to [page] before the next page is read, so that no
     * more than one page is ever held (design D32 item 47 of sub-project 5). The query starts at [fromMillis], and its cursor
     * is the last row's time and ID, because several entries can have the same time. An entry that can never be read is
     * left out and deleted, as [read] does; returns how many were, for [noteUnreadable].
     */
    private suspend fun <T : Any> pages(log: String, serializer: KSerializer<T>, fromMillis: Long, page: suspend (List<LogEntry<T>>) -> Unit): Int {
        var afterMillis = fromMillis
        var afterId = Long.MIN_VALUE
        var unreadable = 0
        while (true) {
            val rows = dao.oldestAfter(log, afterMillis, afterId, PAGE)
            val entries = rows.mapNotNull { row ->
                val event = decodeOrNull(log, serializer, row)
                if (event == null) {
                    dao.delete(row.id)
                    unreadable++
                }
                event?.let { LogEntry(row.id, row.timestampMillis, it) }
            }
            if (entries.isNotEmpty()) page(entries)
            if (rows.size < PAGE) return unreadable
            afterMillis = rows.last().timestampMillis
            afterId = rows.last().id
        }
    }

    private fun isoTime(millis: Long) = Instant.ofEpochMilli(millis).toString()

    /** "Delete history" wipes both logs (design spec, section 13.5), in its turn under [order]. */
    suspend fun deleteHistory(): Int = order.withLock { withContext(dispatcher) { dao.deleteAll() } }.also { changed() }

    /** Writes [event] at the clock's time, purging first once an hour, and returns the entry's ID. */
    private suspend fun <T> insert(log: String, serializer: KSerializer<T>, event: T, open: Boolean = false): Long {
        val now = clock()
        val lastPurge = lastPurgeMillis
        // After the clock went back, the interval check alone would wait until the clock caught up again.
        if (lastPurge == null || now < lastPurge || now - lastPurge >= PURGE_INTERVAL_MILLIS) purgeExpired()
        return dao.insert(LogEntryRow(log = log, timestampMillis = now, payload = seal(log, serializer, event), open = open))
            .also { changed() }
    }

    private fun changed() {
        changeCount.update { it + 1 }
    }

    private fun <T> seal(log: String, serializer: KSerializer<T>, event: T): ByteArray =
        cipher.encrypt(json.encodeToString(serializer, event).encodeToByteArray(), associatedData(log))

    /**
     * Returns the newest entries. An entry that can never be read is deleted, so that it cannot block the
     * whole log, and the activity log says how many were deleted.
     */
    private suspend fun <T> read(log: String, serializer: KSerializer<T>, limit: Int): List<LogEntry<T>> {
        purgeExpired()
        val entries = mutableListOf<LogEntry<T>>()
        var unreadable = 0
        for (row in dao.newest(log, limit)) {
            val event = decodeOrNull(log, serializer, row)
            if (event == null) {
                dao.delete(row.id)
                unreadable++
            } else {
                entries += LogEntry(row.id, row.timestampMillis, event)
            }
        }
        noteUnreadable(log, unreadable)
        return entries
    }

    /** The activity log says how many unreadable entries of [log] were deleted. */
    private suspend fun noteUnreadable(log: String, unreadable: Int) {
        if (unreadable > 0) {
            order.withLock { insert(ACTIVITY, ActivityEvent.serializer(), ActivityEvent(ActivityKind.ERROR, "Deleted $unreadable unreadable $log log entries")) }
        }
    }

    /** Returns null for a payload that is damaged, was encrypted for another place or with a lost key, or has an old format. */
    private fun <T> decodeOrNull(log: String, serializer: KSerializer<T>, row: LogEntryRow): T? =
        try {
            json.decodeFromString(serializer, cipher.decrypt(row.payload, associatedData(log)).decodeToString())
        } catch (e: AEADBadTagException) {
            null
        } catch (e: IllegalArgumentException) {
            // Also covers kotlinx.serialization's SerializationException, which extends IllegalArgumentException.
            null
        }

    private fun associatedData(log: String) = "log_entries/$log".encodeToByteArray()

    companion object {
        const val RETENTION_MILLIS = 7L * 24 * 60 * 60 * 1000

        /** An entry dated further ahead than this was written while the clock was wrong. */
        const val FUTURE_TOLERANCE_MILLIS = 24L * 60 * 60 * 1000

        const val PURGE_INTERVAL_MILLIS = 60L * 60 * 1000
        const val DAILY_PURGE_MILLIS = 24L * 60 * 60 * 1000
        const val PURGE_CHECK_MILLIS = 60L * 60 * 1000
        const val DEFAULT_LIMIT = 500

        /** How many entries each paged read of the logs, the export's too, reads at a time (design D32 item 47 of sub-project 5). */
        const val PAGE = 100
        internal const val BACK_PAGE = 10
        private const val ACTIVITY = "activity"
        private const val NETWORK = "network"

        /**
         * The dispatcher of a write that takes its turn on its caller's thread ([post], and the network log's writer):
         * it is never the store's, so that the write's work always moves to the store's dispatcher, also from a scope
         * that has the same dispatcher, where a coroutine's [withContext] would stay on the caller's thread.
         */
        internal val TURN_ON_CALLER: CoroutineDispatcher = Dispatchers.Unconfined
    }
}
