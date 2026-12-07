package dev.kestrel.privacy.customizations

import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.ErasableKey
import dev.kestrel.privacy.crypto.KeyErasure
import dev.kestrel.privacy.db.CustomizationCandidateRow
import dev.kestrel.privacy.db.CustomizationDao
import dev.kestrel.privacy.db.CustomizationItemHead
import dev.kestrel.privacy.db.CustomizationItemRow
import dev.kestrel.privacy.db.CustomizationRevisionHead
import dev.kestrel.privacy.db.CustomizationRevisionRow
import dev.kestrel.privacy.db.CustomizationUsageRow
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.SettingsTables
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.crypto.AEADBadTagException

/** Runs a block in one transaction of the database (`RoomDatabase.runInTransaction`). */
interface TransactionRunner {
    fun <T> run(block: () -> T): T
}

/** An item's row with its payload in plain bytes, or null when it failed its check. toString prints only sizes. */
class PlainItem(val id: String, val kind: String, val state: String, val changedMillis: Long, val payload: ByteArray?) {
    override fun toString(): String = "PlainItem(kind=$kind, state=$state, payload=${payload?.size})"
}

class PlainRevision(val id: String, val item: String, val createdMillis: Long, val payload: ByteArray?) {
    override fun toString(): String = "PlainRevision(payload=${payload?.size})"
}

class PlainCandidate(val id: String, val item: String?, val importId: String?, val createdMillis: Long, val payload: ByteArray?) {
    override fun toString(): String = "PlainCandidate(payload=${payload?.size})"
}

class PlainUsage(val id: String, val payload: ByteArray?) {
    override fun toString(): String = "PlainUsage(payload=${payload?.size})"
}

/**
 * The customizations' rows in plain bytes (main spec 22.3.2; plan 8C): each call is one transaction. The owner's is a
 * [CustomizationArchiveStore]; an evaluation session's is its store behind the session's guard, which fails every call
 * once the session closed (`SessionStore`, debug builds).
 */
interface CustomizationArchive {
    /**
     * The tables inside one transaction; in [read], the puts and deletions throw. Every payload that a read gives is
     * decrypted; the heads ([itemHeads], [revisionHeads]) are the plain columns alone, which decrypt nothing.
     */
    interface Tables {
        fun items(): List<PlainItem>
        fun items(state: String): List<PlainItem>
        fun itemHeads(): List<CustomizationItemHead>
        fun item(id: String): PlainItem?
        fun putItem(item: PlainItem)
        fun deleteItem(id: String)
        fun revisionHeads(): List<CustomizationRevisionHead>
        fun revision(id: String): PlainRevision?
        fun insertRevision(revision: PlainRevision)
        fun deleteRevision(id: String)
        fun candidates(): List<PlainCandidate>
        fun candidate(id: String): PlainCandidate?
        fun insertCandidate(candidate: PlainCandidate)
        fun deleteCandidate(id: String)
        fun usage(id: String): PlainUsage?
        fun usages(): List<PlainUsage>
        fun putUsage(usage: PlainUsage)
        fun deleteUsage(id: String)
    }

    suspend fun <T> read(block: (Tables) -> T): T

    suspend fun <T> write(block: (Tables) -> T): T

    /**
     * One write of the store's rows and of [SettingsTables] of the same database in one transaction (spec 22.5.6; plan
     * 8E): the conversion of the old memory, whose keys and markers are settings, commits all of it or nothing.
     */
    suspend fun <T> writeWithSettings(block: (Tables, SettingsTables) -> T): T

    /**
     * "Delete all customizations": every row of the four tables and, in the same transaction, [alsoInSettings] over the
     * same database's settings (the old memory's keys, plan 8E), then the key.
     */
    suspend fun deleteAll(alsoInSettings: (SettingsTables) -> Unit): KeyErasure
}

/**
 * The store of customizations' rows in their encrypted tables (main spec 22.3.2; plan 8C), under [key]: the owner's
 * kestrel.customizations, or an evaluation session's own. Each payload is encrypted bound to `<table>/<id>` and the row's plain columns, so that it
 * can be moved to no other row or table. Each call is one transaction ([transactions]): [write] runs under the key's
 * guard, and the first write of a process erases a key that an empty store kept, as "delete history" does with its key
 * (design 9.7 of sub-project 7); [read] decrypts with the key as it is and never makes one. A payload that fails its
 * check reads as null. [deleteAll] is "Delete all customizations": the four tables and its settings' part in one
 * transaction, then the key.
 * [writeWithSettings] holds [settings], those of the same database, in the same transaction (plan 8E).
 */
class CustomizationArchiveStore(
    private val dao: CustomizationDao,
    private val transactions: TransactionRunner,
    private val key: ErasableKey,
    /** The settings of the same database, which [writeWithSettings] holds in the store's transaction (plan 8E). */
    private val settings: SettingsStore,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : CustomizationArchive {
    private val sealing = AesGcmFieldCipher { key.get() }

    override suspend fun <T> read(block: (CustomizationArchive.Tables) -> T): T =
        withContext(dispatcher) { transactions.run { block(Encrypted(writable = false)) } }

    override suspend fun <T> write(block: (CustomizationArchive.Tables) -> T): T =
        key.storing(dispatcher, dao::isEmpty) { transactions.run { block(Encrypted(writable = true)) } }

    override suspend fun <T> writeWithSettings(block: (CustomizationArchive.Tables, SettingsTables) -> T): T =
        key.storing(dispatcher, dao::isEmpty) { transactions.run { block(Encrypted(writable = true), settings.tables()) } }

    override suspend fun deleteAll(alsoInSettings: (SettingsTables) -> Unit): KeyErasure = key.deleting(dispatcher) {
        transactions.run {
            dao.deleteAll()
            alsoInSettings(settings.tables())
        }
    }

    private inner class Encrypted(private val writable: Boolean) : CustomizationArchive.Tables {
        private fun writing() = check(writable) { "A read transaction writes nothing" }

        override fun items() = dao.items().map(::plain)

        override fun items(state: String) = dao.items(state).map(::plain)

        override fun itemHeads() = dao.itemHeads()

        override fun item(id: String) = dao.item(id)?.let(::plain)

        override fun putItem(item: PlainItem) {
            writing()
            dao.putItem(CustomizationItemRow(item.id, item.kind, item.state, item.changedMillis, seal(item.payload, ITEMS, item.id, item.kind, item.state)))
        }

        override fun deleteItem(id: String) {
            writing()
            dao.deleteItem(id)
        }

        override fun revisionHeads() = dao.revisionHeads()

        override fun revision(id: String) = dao.revision(id)?.let(::plain)

        override fun insertRevision(revision: PlainRevision) {
            writing()
            dao.insertRevision(CustomizationRevisionRow(revision.id, revision.item, revision.createdMillis, seal(revision.payload, REVISIONS, revision.id, revision.item)))
        }

        override fun deleteRevision(id: String) {
            writing()
            dao.deleteRevision(id)
        }

        override fun candidates() = dao.candidates().map { PlainCandidate(it.id, it.itemId, it.importId, it.createdMillis, open(it.payload, CANDIDATES, it.id, it.itemId, it.importId)) }

        override fun candidate(id: String) = dao.candidate(id)?.let { PlainCandidate(it.id, it.itemId, it.importId, it.createdMillis, open(it.payload, CANDIDATES, it.id, it.itemId, it.importId)) }

        override fun insertCandidate(candidate: PlainCandidate) {
            writing()
            dao.insertCandidate(
                CustomizationCandidateRow(candidate.id, candidate.item, candidate.importId, candidate.createdMillis, seal(candidate.payload, CANDIDATES, candidate.id, candidate.item, candidate.importId)),
            )
        }

        override fun deleteCandidate(id: String) {
            writing()
            dao.deleteCandidate(id)
        }

        override fun usage(id: String) = dao.usage(id)?.let { PlainUsage(it.id, open(it.payload, USAGE, it.id)) }

        override fun usages() = dao.usages().map { PlainUsage(it.id, open(it.payload, USAGE, it.id)) }

        override fun putUsage(usage: PlainUsage) {
            writing()
            dao.putUsage(CustomizationUsageRow(usage.id, seal(usage.payload, USAGE, usage.id)))
        }

        override fun deleteUsage(id: String) {
            writing()
            dao.deleteUsage(id)
        }

        private fun plain(row: CustomizationItemRow) = PlainItem(row.id, row.kind, row.state, row.changedMillis, open(row.payload, ITEMS, row.id, row.kind, row.state))

        private fun plain(row: CustomizationRevisionRow) = PlainRevision(row.id, row.itemId, row.createdMillis, open(row.payload, REVISIONS, row.id, row.itemId))

        private fun seal(payload: ByteArray?, table: String, vararg columns: String?): ByteArray =
            sealing.encrypt(requireNotNull(payload) { "A row is stored with its payload" }, associatedData(table, columns))
    }

    // Null when the check fails, also when there is no key, which [ErasableKey.decryptWithExisting] never makes.
    private fun open(ciphertext: ByteArray, table: String, vararg columns: String?): ByteArray? = try {
        key.decryptWithExisting(ciphertext, associatedData(table, columns))
    } catch (e: AEADBadTagException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    // Review minor 4: a payload is bound to its table, its id and its plain columns (an item's kind and state, a revision's
    // item, a candidate's item and import), so that a changed column, such as a deleted item made active again or a
    // revision moved to another item, makes the row fail its check. "-" stands for a column without a value.
    private fun associatedData(table: String, columns: Array<out String?>) =
        (listOf(table) + columns.map { it ?: "-" }).joinToString("/").encodeToByteArray()

    private companion object {
        const val ITEMS = "customization_items"
        const val REVISIONS = "customization_revisions"
        const val CANDIDATES = "customization_candidates"
        const val USAGE = "customization_usage"
    }
}
