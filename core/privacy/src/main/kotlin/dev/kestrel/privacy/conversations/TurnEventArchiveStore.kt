package dev.kestrel.privacy.conversations

import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.ErasableKey
import dev.kestrel.privacy.db.TurnEventDao
import dev.kestrel.privacy.db.TurnEventRow
import dev.kestrel.privacy.db.TurnEventSummaryRead
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.crypto.AEADBadTagException

/** An event to store: its plain fields and its two payloads, which the store encrypts. toString prints only sizes. */
class PlainTurnEvent(
    val id: String,
    val conversation: String,
    val command: Int,
    val runId: String?,
    val kind: String,
    val atMillis: Long,
    val summary: ByteArray,
    val details: ByteArray,
) {
    override fun toString(): String = "PlainTurnEvent(kind=$kind, command=$command, summary=${summary.size} bytes, details=${details.size} bytes)"
}

/** An event's summary as a page reads it: [summary] is null when it failed its check; [removed] says that its details went. */
class StoredTurnSummary(
    val id: String,
    val seq: Long,
    val command: Int,
    val runId: String?,
    val kind: String,
    val atMillis: Long,
    val summary: ByteArray?,
    val removed: Boolean,
) {
    override fun toString(): String = "StoredTurnSummary(seq=$seq, kind=$kind, summary=${summary?.size}, removed=$removed)"
}

/** An event's details as one read gives them. */
sealed interface StoredTurnDetails {
    class Readable(val details: ByteArray) : StoredTurnDetails {
        override fun toString(): String = "Readable(${details.size} bytes)"
    }

    /** The bound of the conversation cleared them (spec 22.2.3). */
    data object Removed : StoredTurnDetails

    /** They failed their check: moved, damaged, in a format that this version cannot read, or their key was erased. */
    data object FailedCheck : StoredTurnDetails

    /** There is no such event, or its conversation was deleted. */
    data object Gone : StoredTurnDetails
}

/**
 * The transcript's events in their encrypted table (spec 22.2.3; plan 8A), beside the archive of conversations and under
 * its key, kestrel.conversations: one [ErasableKey] object per process ([dev.kestrel.privacy.crypto.KeystoreErasableKey.of])
 * gives both stores one guard, so that "delete history" never erases the key between an event's encryption and its row.
 * The summary is bound to `turn_events/<id>/summary` and the details to `turn_events/<id>/details`, so that neither can
 * be moved to another row or to the other column. It knows only bytes: `:core:conversation` gives the summary's JSON and
 * the details compressed. An append encrypts on [dispatcher] under the key's guard; the first store of a process erases
 * a key that an empty archive kept, which [nothingStored] (the conversations' tables are empty) tells. A read decrypts
 * with the key as it is and never makes one; it stops between two rows when its caller is cancelled. Deleting events is
 * the conversations' tables' business: the foreign key takes them with their conversation.
 */
class TurnEventArchiveStore(
    private val dao: TurnEventDao,
    private val key: ErasableKey,
    private val nothingStored: () -> Boolean,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val sealing = AesGcmFieldCipher { key.get() }

    /**
     * Stores [events], all of [conversation], in one transaction and returns their numbers, or null when the conversation
     * does not exist; see `TurnEventDao.append` for [detailsLimit].
     */
    suspend fun append(conversation: String, events: List<PlainTurnEvent>, detailsLimit: Long): List<Long>? =
        key.storing(dispatcher, nothingStored) {
            dao.append(
                conversation,
                events.map { event ->
                    TurnEventRow(
                        event.id, event.conversation, 0, event.command, event.runId, event.kind, event.atMillis,
                        sealing.encrypt(event.summary, associatedData(event.id, SUMMARY)),
                        sealing.encrypt(event.details, associatedData(event.id, DETAILS)),
                    )
                },
                detailsLimit,
            )
        }

    /** The summaries of [conversation]'s events after [afterSeq], in their order, at most [limit], each decrypted. */
    suspend fun page(conversation: String, afterSeq: Long, limit: Int): List<StoredTurnSummary> =
        summaries { dao.page(conversation, afterSeq, limit) }

    /** The newest [limit] summaries of [conversation]'s events before [beforeSeq], in their order, each decrypted (plan 8B). */
    suspend fun before(conversation: String, beforeSeq: Long, limit: Int): List<StoredTurnSummary> =
        summaries { dao.before(conversation, beforeSeq, limit).asReversed() }

    /** The summaries of [conversation]'s events whose kind is one of [kinds], in their order, each decrypted (plan 8B). */
    suspend fun ofKinds(conversation: String, kinds: Set<String>): List<StoredTurnSummary> =
        summaries { dao.ofKinds(conversation, kinds.toList()) }

    /** The summaries of [conversation]'s events of run [run], in their order, each decrypted (plan 8B). */
    suspend fun ofRun(conversation: String, run: String): List<StoredTurnSummary> =
        summaries { dao.ofRun(conversation, run) }

    /** The details of [conversation]'s event [seq], decrypted. */
    suspend fun details(conversation: String, seq: Long): StoredTurnDetails =
        withContext(dispatcher) {
            val read = dao.details(conversation, seq) ?: return@withContext StoredTurnDetails.Gone
            val details = read.details ?: return@withContext StoredTurnDetails.Removed
            opened(details, associatedData(read.id, DETAILS))?.let(StoredTurnDetails::Readable) ?: StoredTurnDetails.FailedCheck
        }

    // Every read of summaries: the rows are read and decrypted on [dispatcher], and the read stops between two rows when
    // its caller is cancelled.
    private suspend fun summaries(read: () -> List<TurnEventSummaryRead>): List<StoredTurnSummary> =
        withContext(dispatcher) {
            read().map { row ->
                ensureActive()
                summary(row)
            }
        }

    private fun summary(row: TurnEventSummaryRead) =
        StoredTurnSummary(row.id, row.seq, row.command, row.runId, row.kind, row.atMillis, opened(row.summary, associatedData(row.id, SUMMARY)), row.removed)

    // Null when the check fails, also when there is no key, which [ErasableKey.decryptWithExisting] never makes.
    private fun opened(ciphertext: ByteArray, associatedData: ByteArray): ByteArray? = try {
        key.decryptWithExisting(ciphertext, associatedData)
    } catch (e: AEADBadTagException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun associatedData(id: String, column: String) = "turn_events/$id/$column".encodeToByteArray()

    private companion object {
        const val SUMMARY = "summary"
        const val DETAILS = "details"
    }
}
