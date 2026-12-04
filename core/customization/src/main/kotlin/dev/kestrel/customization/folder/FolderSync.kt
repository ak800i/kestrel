package dev.kestrel.customization.folder

import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.FolderItem
import dev.kestrel.customization.store.WriteState
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/** What one sync did (plan 8D): the folder's state, what it staged and wrote, and whether it only waited for its backoff. */
data class SyncReport(
    val state: FolderState,
    val staged: Int = 0,
    val written: Int = 0,
    val failed: Int = 0,
    val left: Int = 0,
    val waited: Boolean = false,
)

/**
 * One context's folder (spec 22.4; plan 8D): the one order of a sync, and what the screen and the store's deletions read of
 * the folder. A sync reads the record ([FolderSettings]); waits while the backoff holds; checks that the grant is still
 * persisted (else Revoked) and the folder's flags (a missing document is Missing, another failure Unavailable with the
 * backoff); scans; lets the store take the scan's result in one transaction; keeps the cursor; and only then, when the
 * grant allows writing and the folder creating, publishes from a new snapshot. A new or recovered folder is so always
 * scanned before anything is published into it. One sync runs at a time; [exclusive] gives the grant's choice the same lock.
 */
class FolderSync(
    private val store: CustomizationStore,
    private val settings: FolderSettings,
    private val grants: GrantPort,
    private val open: (FolderRecord) -> FolderPort,
    private val clock: () -> Long,
) {
    private val lock = Mutex()

    suspend fun sync(): SyncReport = lock.withLock { syncLocked() }

    /**
     * What a caller of the store calls after an approved change (an approval, an edit, an undo; "Write to the folder…" in
     * plans 8E and 8F): a sync, because a publish needs the scan's view of which file exists.
     */
    suspend fun changed(): SyncReport = sync()

    /** Whether this context has a folder, and in which state the last sync found it. */
    suspend fun state(): FolderState = settings.setting().state

    /**
     * Runs [block] while no sync runs, for a change of the record (Task 7's grant choice and its recovery), after it
     * finished a Delete all that a process's end left ([finishDeleting]) while the record that it belongs to is still
     * current (Task 7's review): a choice that replaces the record drops the old folder's setting, never that work.
     */
    suspend fun <T> exclusive(block: suspend () -> T): T = lock.withLock {
        finishDeleting()
        block()
    }

    suspend fun status(): FolderStatus {
        val setting = settings.setting()
        val record = setting.record ?: return FolderStatus(setting.state, unreachable = false, holdings = emptyMap(), notUsed = emptyList(), left = 0, readmeIncomplete = false)
        val cursor = settings.cursor().of(record.id)
        val holdings = store.folder.snapshot(record.id).items.mapNotNull { item -> holding(item, cursor)?.let { item.id to it } }.toMap()
        // Only a README that a read found incomplete shows the notice; a write under way, or one that a cancellation cut,
        // waits for the read that settles it.
        return FolderStatus(setting.state, setting.health.longFailing(clock()), holdings, cursor.notUsed, cursor.left, setting.readme?.incomplete == true)
    }

    /**
     * Deletes items [items] through [delete], the store's deletion with each item's fingerprints to ignore (spec 22.4.5,
     * "Deletion"; review I3; plan 8F, "Changes to the design" 18: a skill folder's members), inside the sync's lock, so
     * that no scan stages the folder's bytes of an item again between the capture of the fingerprints and the deletion: a
     * scan that starts meanwhile waits for the lock. The fingerprints are every one of the folder's documents that belong
     * to each item: what the last scan read at its path, at any copy of it (also one that the provider named " (1)"), at
     * the document that its record names by id wherever it is now, and every version that Kestrel wrote for it.
     */
    suspend fun deletingItems(items: Set<String>, delete: suspend (Map<String, Set<String>>) -> Boolean): Boolean = lock.withLock {
        val record = settings.setting().record ?: return@withLock delete(emptyMap())
        val snapshot = store.folder.snapshot(record.id)
        val cursor = settings.cursor().of(record.id)
        val documents = items.associateWith { item -> snapshot.item(item)?.let { documentsOf(it, cursor) }.orEmpty() }
        // The documents by their identity first (review round 3, I3), so that a document renamed later is still known as
        // ignored, also when the process ends right after the store's deletion; a deletion that the store refused keeps
        // the items, and the setting goes back to what it was.
        val before = settings.setting().ignored
        settings.setSetting(settings.setting().copy(ignored = merged(before, documents.values.flatten())))
        // The store adds every version that it holds for each item by its own rule (the store's one deletion); the sync
        // gives only the folder's bytes.
        delete(documents.mapValues { (_, owned) -> owned.flatMap { it.fingerprints }.toSet() }).also { deleted ->
            if (!deleted) settings.setSetting(settings.setting().copy(ignored = before))
        }
    }

    /** [deletingItems] of the one item [item], whose store's deletion [delete] takes its fingerprints. */
    suspend fun deleting(item: String, delete: suspend (Set<String>) -> Boolean): Boolean =
        deletingItems(setOf(item)) { fingerprints -> delete(fingerprints[item].orEmpty()) }

    /**
     * "Delete all customizations" (spec 22.3.8; review I3) through [erase], the store's erasure, inside the sync's lock, so
     * that no scan or publish runs between the capture and the ignored versions. In order: the ignore manifest (every
     * fingerprint of the folder's item and copy files by the path that a scan stages them at, read now, joined with every
     * fingerprint of each item's documents, every version that the store holds for each item by the rule of a deletion
     * (`FolderOperations.held`) and its approved one, and every one of those documents by its id) is written into
     * the folder's setting, which lives outside the erased key; then [erase] runs; then the manifest is installed (the paths'
     * fingerprints as ignored versions under the new key, the documents as the setting's ignored documents) and cleared, and
     * the cursor starts again. When the folder cannot be read, the manifest holds what Kestrel knows, and a file that it
     * never read waits for the owner's review after the folder is back. A process that ends after the manifest is written
     * finishes at the next sync or deletion ([finishDeleting]), whether or not the erasure ran: ignored versions of the
     * folder's files hide nothing that the owner did not have. A context without a folder erases only.
     */
    suspend fun deletingAll(erase: suspend () -> Boolean): Boolean = lock.withLock {
        finishDeleting()
        val record = settings.setting().record ?: return@withLock erase()
        settings.setSetting(settings.setting().copy(deleting = manifest(record)))
        try {
            erase()
        } finally {
            withContext(NonCancellable) { finishDeleting() }
        }
    }

    // The manifest of a Delete all: the folder's files read now, when it can be read, and what Kestrel knows of every item.
    internal suspend fun manifest(record: FolderRecord): DeleteManifest {
        val byPath = mutableMapOf<String, MutableSet<String>>()
        val snapshot = store.folder.snapshot(record.id)
        val held = store.folder.held()
        val read = try {
            FolderScan(open(record)).fingerprints(snapshot)
        } catch (e: IOException) {
            emptyMap()
        }
        read.forEach { (path, fingerprints) -> byPath.getOrPut(path) { mutableSetOf() } += fingerprints }
        val cursor = settings.cursor().of(record.id)
        val documents = mutableListOf<IgnoredDocument>()
        for (item in snapshot.items) {
            val owned = documentsOf(item, cursor)
            documents += owned
            byPath.getOrPut(item.path) { mutableSetOf() } += owned.flatMap { it.fingerprints } + held[item.id].orEmpty() + item.known
        }
        return DeleteManifest(byPath.mapValues { it.value.sorted() }, merged(emptyList(), documents))
    }

    // Every document of the folder that belongs to [item], by its id: what the last scan read at its path and at any copy
    // of it (also one that the provider named " (1)"), and the document that its record names by id wherever it is now,
    // each with the fingerprints known of it (what the scan read, and what Kestrel wrote into the recorded document).
    private fun documentsOf(item: FolderItem, cursor: ScanCursor): List<IgnoredDocument> {
        val document = item.record?.document
        val seen = cursor.files.filter { (path, file) -> path == item.path || Layout.copyOf(path) == item.path || (document?.id != null && file.id == document.id) }
            .map { (path, file) -> IgnoredDocument(file.id, path, listOfNotNull(file.fingerprint, document?.fingerprint?.takeIf { file.id == document.id })) }
        val unseen = document?.id?.takeIf { id -> seen.none { it.id == id } }?.let { IgnoredDocument(it, document.name ?: item.path, listOf(document.fingerprint)) }
        return (seen + listOfNotNull(unseen)).filter { it.fingerprints.isNotEmpty() }
    }

    private fun merged(old: List<IgnoredDocument>, new: List<IgnoredDocument>): List<IgnoredDocument> =
        (old + new).groupBy { it.id }.map { (id, all) -> IgnoredDocument(id, all.last().source, all.flatMap { it.fingerprints }.distinct().sorted()) }

    // Installs a Delete all's manifest that the setting holds, clears it, and starts the cursor again.
    private suspend fun finishDeleting() {
        val setting = settings.setting()
        val manifest = setting.deleting ?: return
        store.folder.ignoreFiles(manifest.byPath.mapValues { it.value.toSet() })
        settings.setSetting(settings.setting().let { it.copy(deleting = null, ignored = merged(it.ignored, manifest.documents)) })
        // What the cursor knew of the items' files went with the items: the next scan reads every file again.
        setting.record?.let { settings.setCursor(ScanCursor(it.id)) }
    }

    private suspend fun syncLocked(): SyncReport {
        finishDeleting()
        val setting = settings.setting()
        val record = setting.record ?: return SyncReport(settle(FolderState.NONE, FolderHealth()))
        val now = clock()
        if (setting.health.waits(now)) return SyncReport(setting.state, waited = true)
        val grant = grants.persisted().firstOrNull { it.uri == record.tree.uri }
        if (grant == null || !grant.read) return SyncReport(settle(FolderState.REVOKED, FolderHealth()))
        return try {
            val port = open(record)
            val writable = grant.write && port.flags().canCreate
            val scan = FolderScan(port).scan(record, settings.cursor(), store.folder.snapshot(record.id), setting.ignored, setting.readme)
            val staged = store.folder.apply(record.id, scan.findings, scan.documents, scan.outside)
            settings.setCursor(scan.cursor)
            if (scan.readmeWrite != setting.readme) settings.setSetting(settings.setting().copy(readme = scan.readmeWrite))
            // An ignored document that the folder no longer lists is gone for good: a document id is never given again.
            settings.setting().let { current -> if (current.ignored.any { it.id !in scan.listed }) settings.setSetting(current.copy(ignored = current.ignored.filter { it.id in scan.listed })) }
            val published = if (writable) FolderPublisher(port, store.folder, record.id, settings).publish(store.folder.snapshot(record.id), scan.present, scan.readme) else PublishReport()
            val state = settle(if (writable) FolderState.READY else FolderState.READ_ONLY, FolderHealth())
            SyncReport(state, staged.staged, published.written, published.failed, scan.cursor.left)
        } catch (e: FolderFailure.Revoked) {
            SyncReport(settle(FolderState.REVOKED, FolderHealth()))
        } catch (e: FolderFailure.Missing) {
            SyncReport(settle(FolderState.MISSING, FolderHealth()))
        } catch (e: IOException) {
            SyncReport(settle(FolderState.UNAVAILABLE, setting.health.failed(now)))
        }
    }

    // The state and the backoff written over the setting as it is now, so that what the sync changed in it stays.
    private suspend fun settle(state: FolderState, health: FolderHealth): FolderState {
        val current = settings.setting()
        val next = current.copy(state = state, health = health)
        if (next != current) settings.setSetting(next)
        return state
    }

    private fun holding(item: FolderItem, cursor: ScanCursor): Holding? {
        val file = item.file ?: return null
        if (!file.passes) return Holding.StoreOnly
        // The cursor holds what Kestrel last read of each file: a scan's read, or a write's read-back (FolderPublisher).
        if (cursor.files[item.path]?.fingerprint == item.approvedFingerprint) return Holding.InFile
        val document = item.record?.document
        // Any outstanding document that is not at the item's path is a copy for the owner: Kestrel's copy, or a write at the
        // path that the provider named otherwise because the name was taken (review I4).
        if (document != null && document.state == WriteState.WRITTEN && document.name != item.path) {
            val copy = document.name ?: Layout.copyPath(item.path)
            return if (document.fingerprint == item.approvedFingerprint) Holding.InCopy(copy) else Holding.OlderCopy(copy)
        }
        return Holding.NotYet
    }

    override fun toString(): String = "FolderSync"
}
