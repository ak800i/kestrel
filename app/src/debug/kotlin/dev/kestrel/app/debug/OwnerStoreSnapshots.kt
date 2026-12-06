package dev.kestrel.app.debug

import android.content.Context
import dev.kestrel.privacy.db.CustomizationCandidateRow
import dev.kestrel.privacy.db.CustomizationItemRow
import dev.kestrel.privacy.db.CustomizationRevisionRow
import dev.kestrel.privacy.db.CustomizationUsageRow
import dev.kestrel.privacy.db.KestrelDatabase
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.concurrent.Callable

/**
 * Every row of the owner's four customization tables as stored (plan 8H, "Changes to the design" 19): the plain columns
 * and the encrypted payloads, in Base64, never decrypted. The same key encrypts the rows and each row's id is its
 * associated data, so rows written back byte for byte read as before. Each table is a set of rows, each with its own
 * primary key: the order in which SQLite returns them (their rowids, which a row deleted and written back changes) means
 * nothing, so no comparison of two readings depends on it. toString prints counts only.
 */
@Serializable
internal data class OwnerStoreRows(val items: Set<Item>, val revisions: Set<Revision>, val candidates: Set<Candidate>, val usage: Set<Usage>) {
    @Serializable
    data class Item(val id: String, val kind: String, val state: String, val changedMillis: Long, val payload: String) {
        override fun toString(): String = "Item(kind=$kind, state=$state)"
    }

    @Serializable
    data class Revision(val id: String, val item: String, val createdMillis: Long, val payload: String) {
        override fun toString(): String = "Revision"
    }

    @Serializable
    data class Candidate(val id: String, val item: String?, val importId: String?, val createdMillis: Long, val payload: String) {
        override fun toString(): String = "Candidate(new=${item == null})"
    }

    @Serializable
    data class Usage(val id: String, val payload: String) {
        override fun toString(): String = "Usage"
    }

    val size: Int get() = items.size + revisions.size + candidates.size + usage.size

    override fun toString(): String = "OwnerStoreRows(items=${items.size}, revisions=${revisions.size}, candidates=${candidates.size}, usage=${usage.size})"
}

/**
 * What a put back changes to make the tables hold exactly the wanted rows: an item's and a usage row's put updates it in
 * place, while a revision and a candidate are immutable, so a changed one is deleted and inserted again. Deleting an item
 * deletes its revisions and candidates with it (the tables' foreign keys).
 */
internal class RestoreSteps(
    val putItems: List<OwnerStoreRows.Item>,
    val deleteItems: List<String>,
    val deleteRevisions: List<String>,
    val insertRevisions: List<OwnerStoreRows.Revision>,
    val deleteCandidates: List<String>,
    val insertCandidates: List<OwnerStoreRows.Candidate>,
    val putUsage: List<OwnerStoreRows.Usage>,
    val deleteUsage: List<String>,
) {
    /** How many rows the put back changes. */
    val count: Int get() = putItems.size + deleteItems.size + insertRevisions.size + (deleteRevisions - insertRevisions.map { it.id }.toSet()).size +
        insertCandidates.size + (deleteCandidates - insertCandidates.map { it.id }.toSet()).size + putUsage.size + deleteUsage.size

    companion object {
        fun of(current: OwnerStoreRows, wanted: OwnerStoreRows): RestoreSteps = RestoreSteps(
            putItems = (wanted.items - current.items).toList(),
            deleteItems = ids(current.items, wanted.items, OwnerStoreRows.Item::id),
            deleteRevisions = (current.revisions - wanted.revisions).map { it.id },
            insertRevisions = (wanted.revisions - current.revisions).toList(),
            deleteCandidates = (current.candidates - wanted.candidates).map { it.id },
            insertCandidates = (wanted.candidates - current.candidates).toList(),
            putUsage = (wanted.usage - current.usage).toList(),
            deleteUsage = ids(current.usage, wanted.usage, OwnerStoreRows.Usage::id),
        )

        // The ids of the rows of [current] that [wanted] has no row of.
        private fun <T> ids(current: Set<T>, wanted: Set<T>, id: (T) -> String): List<String> = current.map(id) - wanted.map(id).toSet()
    }
}

/** The owner's four customization tables as stored, each call one transaction. */
internal interface StoredCustomizations {
    /** Every row as stored. */
    fun read(): OwnerStoreRows

    /** Makes the tables hold exactly [rows], in one transaction; returns how many rows that changed. */
    fun putBack(rows: OwnerStoreRows): Int
}

/**
 * The owner's tables in [database], the process's one [KestrelDatabase] for the owner (so that Room's invalidation
 * reaches the graph's flows), through its customization DAO, never decrypted.
 */
internal class RoomStoredCustomizations(private val database: KestrelDatabase) : StoredCustomizations {
    private val dao get() = database.customizationDao()

    override fun read(): OwnerStoreRows = database.runInTransaction(Callable { rows() })

    override fun putBack(rows: OwnerStoreRows): Int = database.runInTransaction(
        Callable {
            val steps = RestoreSteps.of(rows(), rows)
            // Items first, so that every revision and candidate written back has its item.
            steps.putItems.forEach { dao.putItem(CustomizationItemRow(it.id, it.kind, it.state, it.changedMillis, bytes(it.payload))) }
            steps.deleteItems.forEach(dao::deleteItem)
            steps.deleteRevisions.forEach(dao::deleteRevision)
            steps.insertRevisions.forEach { dao.insertRevision(CustomizationRevisionRow(it.id, it.item, it.createdMillis, bytes(it.payload))) }
            steps.deleteCandidates.forEach(dao::deleteCandidate)
            steps.insertCandidates.forEach { dao.insertCandidate(CustomizationCandidateRow(it.id, it.item, it.importId, it.createdMillis, bytes(it.payload))) }
            steps.deleteUsage.forEach(dao::deleteUsage)
            steps.putUsage.forEach { dao.putUsage(CustomizationUsageRow(it.id, bytes(it.payload))) }
            steps.count
        },
    )

    // Inside a transaction: a revision exists only with its item.
    private fun rows(): OwnerStoreRows {
        val items = dao.items()
        return OwnerStoreRows(
            items = items.mapTo(LinkedHashSet()) { OwnerStoreRows.Item(it.id, it.kind, it.state, it.changedMillis, text(it.payload)) },
            revisions = items.flatMap { dao.revisions(it.id) }.mapTo(LinkedHashSet()) { OwnerStoreRows.Revision(it.id, it.itemId, it.createdMillis, text(it.payload)) },
            candidates = dao.candidates().mapTo(LinkedHashSet()) { OwnerStoreRows.Candidate(it.id, it.itemId, it.importId, it.createdMillis, text(it.payload)) },
            usage = dao.usages().mapTo(LinkedHashSet()) { OwnerStoreRows.Usage(it.id, text(it.payload)) },
        )
    }

    private fun text(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun bytes(text: String): ByteArray = Base64.getDecoder().decode(text)
}

/**
 * The snapshot of the owner's store that the device tests' `OwnerStoreGuard` keeps around each test (plan 8H, "Changes to
 * the design" 19; spec 22.9.1): [file], in Kestrel's no-backup storage, holds every row of [tables] as stored, with the id
 * of the run of `scripts\connected-test.ps1` that took it. It is the file's one reader and writer, which the guard and the
 * hooks `owner-store-state` and `owner-store-restore` share. A snapshot is put back only by its own run's id, because a
 * snapshot put back after other writes would overwrite the owner's newer data; another run's stays as it is.
 */
internal class OwnerStoreSnapshots(private val file: File, private val tables: StoredCustomizations) {
    /** Whether a snapshot is there, and its run's id ([UNREADABLE] for a file that cannot be read). */
    sealed interface State {
        data object None : State

        data class Present(val run: String) : State
    }

    /** How a put back ended. */
    sealed interface Restore {
        /** The rows are back, as read again, and the file is gone; [rows] is how many rows it changed. */
        data class Restored(val rows: Int) : Restore

        data object None : Restore

        /** The snapshot is [run]'s, another run's: nothing changed. */
        data class Stale(val run: String) : Restore

        /** The put back failed by [reason], the failure's class; the file stays. */
        data class Failed(val reason: String) : Restore
    }

    /** A snapshot that a run left, which no later run takes or puts back. */
    class Leftover(val run: String) : IllegalStateException(leftover(run))

    fun state(): State = if (!file.exists()) State.None else State.Present(runCatching { read().run }.getOrDefault(UNREADABLE))

    /** Writes every row of the tables, as stored, with [run]'s id; throws [Leftover] when a snapshot is there already. */
    fun take(run: String) {
        require(RUN.matches(run)) { "A run id is 32 hexadecimal digits" }
        (state() as? State.Present)?.let { throw Leftover(it.run) }
        val bytes = JSON.encodeToString(Snapshot.serializer(), Snapshot(FORMAT, run, tables.read())).encodeToByteArray()
        val written = File(file.parentFile, "${file.name}.new")
        FileOutputStream(written).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        Files.move(written.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    /**
     * Puts back the snapshot of [run] only, in one transaction, reads the rows again and deletes the file only when they
     * are the snapshot's, byte for byte.
     */
    fun restore(run: String): Restore = try {
        if (!file.exists()) {
            Restore.None
        } else {
            val snapshot = read()
            if (snapshot.run != run) {
                Restore.Stale(snapshot.run)
            } else {
                val changed = tables.putBack(snapshot.rows)
                if (tables.read() != snapshot.rows) throw NotPutBack()
                Files.delete(file.toPath())
                Restore.Restored(changed)
            }
        }
    } catch (e: Exception) {
        Restore.Failed(e.javaClass.simpleName)
    }

    private fun read(): Snapshot = JSON.decodeFromString(Snapshot.serializer(), file.readText()).also { check(it.format == FORMAT) { "Another format" } }

    @Serializable
    private class Snapshot(val format: Int, val run: String, val rows: OwnerStoreRows)

    // The rows read back after a put back are not the snapshot's.
    private class NotPutBack : IllegalStateException()

    companion object {
        const val FILE = "owner-store-snapshot.json"
        const val UNREADABLE = "unreadable"
        private const val FORMAT = 1

        /** A run's id, which `scripts\connected-test.ps1` makes for each run: 32 lower-case hexadecimal digits. */
        val RUN = Regex("^[0-9a-f]{32}$")

        private val JSON = Json

        /** The owner's snapshot, in Kestrel's no-backup storage, over the process's one database. */
        fun of(context: Context): OwnerStoreSnapshots =
            OwnerStoreSnapshots(File(context.noBackupFilesDir, FILE), RoomStoredCustomizations(KestrelDatabase.get(context)))

        /**
         * What a run's left snapshot asks of the controller (decision 19): to put back [run]'s, or, for one that cannot be
         * read ([UNREADABLE]), which no run's id puts back, to keep a copy, check the owner's store and remove the file.
         * `scripts\lib\DeviceGuard.ps1` holds the same words, and [RUN]'s pattern (OwnerStoreScriptWordsTest).
         */
        fun leftover(run: String): String = if (run == UNREADABLE) {
            "A test run left an owner's store snapshot that cannot be read, so no run can put it back. Keep a copy of it " +
                "(adb -s <serial> exec-out run-as dev.kestrel cat no_backup/$FILE), check that the owner's memory, skills and " +
                "routines in Kestrel's Customizations are as he left them, then remove it (adb -s <serial> shell run-as dev.kestrel rm no_backup/$FILE)."
        } else {
            "A test run left the owner's store snapshot of run $run; check it, then run scripts\\connected-test.ps1 -RestoreOwnerStore $run."
        }
    }
}
