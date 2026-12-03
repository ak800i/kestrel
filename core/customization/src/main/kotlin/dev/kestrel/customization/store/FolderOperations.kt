package dev.kestrel.customization.store

import dev.kestrel.customization.gate.WriteGate

/** An active item as a scan and a publish see it (plan 8D). toString prints only kinds. */
class FolderItem(
    val id: String,
    val path: String,
    /** The approved revision's id and fingerprint, null for an item without one. */
    val approved: String?,
    val approvedFingerprint: String?,
    /** The approved revision through the write gate: only a file that [ApprovedFile.passes] is published. */
    val file: ApprovedFile?,
    /** What Kestrel wrote for it into this folder; null when it wrote nothing there, or wrote into another folder. */
    val record: ItemFolder?,
    /** The bytes that need nothing when a scan reads them for this item, by the one rule [FolderItem.known]. */
    val known: Set<String>,
) {
    override fun toString(): String = "FolderItem(approved=${approved != null}, record=$record)"

    companion object {
        /**
         * The one rule of the bytes that need nothing when a scan reads them for an item (spec 22.4.3): its approved
         * revision's, [approvedFingerprint], and every version that Kestrel wrote for it into this folder, [record].
         */
        fun known(approvedFingerprint: String?, record: ItemFolder?): Set<String> = setOfNotNull(approvedFingerprint) + record?.kestrels().orEmpty()
    }
}

/** A pending candidate by the path that it applies at, its fingerprint and kind, and its item (null for a new file). */
data class PendingFolderFile(val path: String, val fingerprint: String, val kind: CandidateKind, val item: String?) {
    override fun toString(): String = "PendingFolderFile($kind)"
}

/** Everything that a scan and a publish read of the store, in one transaction (plan 8D). */
class FolderSnapshot(val items: List<FolderItem>, val pending: List<PendingFolderFile>) {
    fun itemAt(path: String): FolderItem? = items.firstOrNull { it.path == path }

    fun item(id: String): FolderItem? = items.firstOrNull { it.id == id }

    /**
     * The authoritative association of the folder's documents with the items (spec 22.4.5; plan 8D): each outstanding
     * document that the provider made for an item, by its document id, whatever its name is now. A scan resolves a listed
     * file by it before it classifies the file's name.
     */
    fun owned(): Map<String, FolderItem> = items.mapNotNull { item -> item.record?.document?.id?.let { it to item } }.toMap()

    override fun toString(): String = "FolderSnapshot(items=${items.size}, pending=${pending.size})"
}

/** What a scan found that may become a candidate (spec 22.4.3). toString prints only kinds and sizes. */
sealed interface FolderFinding {
    /** [bytes] for the item at [path], or a new file there; [source] is the folder's file when it is another, such as a copy. */
    class Changed(val path: String, val bytes: ByteArray, val kind: CandidateKind = CandidateKind.CHANGE, val source: String? = null) : FolderFinding {
        override fun toString(): String = "Changed(${bytes.size} bytes, $kind, copy=${source != null})"
    }

    /** Item [item]'s approved content was at [path] at the last scan and is gone now. */
    data class Deleted(val item: String, val path: String) : FolderFinding {
        override fun toString(): String = "Deleted"
    }
}

/** What a scan found of an item's outstanding document (spec 22.4.5). */
sealed interface DocumentChange {
    val item: String

    /** The document is gone, or it is the item's own file now: its bytes stay Kestrel's, and the record is free again. */
    data class Released(override val item: String) : DocumentChange

    /** A write that the process did not finish holds the intended bytes: it is written. */
    data class Completed(override val item: String, val id: String, val name: String) : DocumentChange {
        override fun toString(): String = "Completed"
    }

    /** A write that went wrong: the document leaves the record, and the scan stages its bytes as an incomplete copy. */
    data class Abandoned(override val item: String) : DocumentChange

    /** The item's outstanding document, known by its id, has the name [name] now: the provider's or the owner's rename. */
    data class Moved(override val item: String, val name: String) : DocumentChange {
        override fun toString(): String = "Moved"
    }

    /** An unrecorded copy that holds bytes that Kestrel published for the item becomes its outstanding copy. */
    data class Adopted(override val item: String, val id: String, val name: String, val fingerprint: String) : DocumentChange {
        override fun toString(): String = "Adopted"
    }
}

/**
 * The store's transactions for Kestrel's folder (spec 22.4.3 and 22.4.5; plan 8D), over the same rows as
 * [CustomizationStore]: a scan's snapshot, its staging with the records of the documents that it found, a publish's
 * records before and after each write, and "Delete all customizations"' ignored files. A folder is named by its record's
 * id, so that what Kestrel wrote into another folder counts as none. Each call is one transaction.
 */
class FolderOperations internal constructor(
    private val rows: CustomizationRows,
    private val clock: () -> Long,
    private val newId: () -> String,
    private val gate: WriteGate,
) {
    suspend fun snapshot(folder: String): FolderSnapshot = rows.read { tables ->
        val read = Decoded(tables, clock())
        val items = read.active().map { item ->
            val approved = item.approved?.let(read::revision)
            val record = item.folder?.takeIf { it.folder == folder }
            FolderItem(
                item.id, item.path, approved?.id, approved?.fingerprint,
                approved?.let { ApprovedFile.checked(gate, item.id, item.path, it.content, it.private) },
                record, FolderItem.known(approved?.fingerprint, record),
            )
        }
        FolderSnapshot(items, read.candidates().map { PendingFolderFile(it.path, it.fingerprint, it.kind, it.item) })
    }

    /**
     * Every version that the store holds for each active item, by its id, by the one rule that a deletion keeps as ignored
     * versions of its path (`Decoded.held`): only "Delete all customizations"' manifest needs them, so a snapshot, which
     * every sync and the folder's status read, leaves them out (Task 6's review, I1). It reads the candidates once.
     */
    suspend fun held(): Map<String, Set<String>> = rows.read { tables ->
        val read = Decoded(tables, clock())
        val candidates = read.candidates()
        read.active().associate { it.id to read.held(it, candidates) }
    }

    /**
     * A scan's result in one transaction (spec 22.4.3): first the [documents]' changes, then each finding staged unless
     * its bytes need nothing: the item's approved revision, bytes that Kestrel wrote for it, a pending candidate at the
     * same path, or an ignored version. A deletion is staged once, and only for an active item that still has [Deleted.path].
     * [outside] gives, by item, the approved bytes that the scan read in the folder for it, which join the item's evidence of
     * bytes outside the store while they are still its approved bytes (plan 8E).
     */
    suspend fun apply(
        folder: String,
        findings: List<FolderFinding>,
        documents: List<DocumentChange>,
        outside: Map<String, String> = emptyMap(),
    ): FolderStaged = rows.write { tables ->
        val read = Decoded(tables, clock())
        documents.forEach { record(read, folder, it) }
        for ((id, fingerprint) in outside) {
            val item = read.item(id)?.takeIf { it.state == ItemState.ACTIVE } ?: continue
            if (item.approved?.let(read::revision)?.fingerprint == fingerprint) read.seenOutside(item, fingerprint)
        }
        val pending = read.candidates().map { it.path to it.fingerprint }.toMutableSet()
        var staged = 0
        for (finding in findings) {
            val done = when (finding) {
                is FolderFinding.Changed -> stage(read, folder, finding, pending, staged)
                is FolderFinding.Deleted -> stageDeletion(read, finding, staged)
            }
            if (done) staged++
        }
        FolderStaged(staged, findings.size - staged)
    }

    /**
     * Records the write that Kestrel is about to make (spec 22.4.5), before it makes it: only while [revision] is still
     * item [item]'s approved revision and no other document of the item is outstanding. False when either changed.
     */
    suspend fun startWrite(folder: String, item: String, revision: String, fingerprint: String, target: PublishTarget): Boolean = rows.write { tables ->
        val read = Decoded(tables, clock())
        val found = read.item(item)?.takeIf { it.state == ItemState.ACTIVE && it.approved == revision } ?: return@write false
        val record = found.folder?.takeIf { it.folder == folder } ?: ItemFolder(folder)
        if (record.document != null) return@write false
        tables.putItem(read.itemRow(found, folder = record.copy(document = PublishedDocument(revision, fingerprint, target, WriteState.WRITING))))
        true
    }

    /** The provider made the document of the write that [startWrite] recorded, with the id [id] and the name [name]. */
    suspend fun created(folder: String, item: String, id: String, name: String) = changeDocument(folder, item) { it.copy(id = id, name = name) }

    /**
     * The read-back held the intended bytes: the write is done. A document that the provider made at the item's own path
     * is its file now, and leaves the record; any other, a copy or a write at the path whose name the provider changed
     * because the name was taken meanwhile, stays the item's outstanding document by its id ([settled]).
     */
    suspend fun written(folder: String, item: String) = rows.write { tables ->
        val read = Decoded(tables, clock())
        val found = read.item(item) ?: return@write
        val record = found.folder?.takeIf { it.folder == folder } ?: return@write
        val document = record.document ?: return@write
        tables.putItem(read.itemRow(found, folder = settled(record, document.copy(state = WriteState.WRITTEN), found.path)))
    }

    /**
     * A write that went wrong (spec 22.4.5): its document leaves the record, never to be written again, and the bytes that
     * the read-back found, if any, are staged as an incomplete copy, in one transaction.
     */
    suspend fun abandoned(folder: String, item: String, incomplete: FolderFinding.Changed?) = rows.write { tables ->
        val read = Decoded(tables, clock())
        record(read, folder, DocumentChange.Abandoned(item))
        incomplete?.let { stage(read, folder, it, read.candidates().map { c -> c.path to c.fingerprint }.toMutableSet(), index = 0) }
    }

    /**
     * "Delete all customizations" (spec 22.3.8): with the store's new key, every fingerprint of [byPath] is kept as an
     * ignored version of its path, so that the next scan offers none of the files that were in the folder.
     */
    suspend fun ignoreFiles(byPath: Map<String, Set<String>>) = rows.write { tables ->
        val read = Decoded(tables, clock())
        for ((path, fingerprints) in byPath) fingerprints.forEach { read.ignore(read.activeAt(path), path, it) }
    }

    private suspend fun changeDocument(folder: String, item: String, change: (PublishedDocument) -> PublishedDocument) = rows.write { tables ->
        val read = Decoded(tables, clock())
        val found = read.item(item) ?: return@write
        val record = found.folder?.takeIf { it.folder == folder } ?: return@write
        val document = record.document ?: return@write
        tables.putItem(read.itemRow(found, folder = record.copy(document = change(document))))
    }

    private fun record(read: Decoded, folder: String, change: DocumentChange) {
        val found = read.item(change.item) ?: return
        val record = found.folder?.takeIf { it.folder == folder } ?: ItemFolder(folder)
        val document = record.document
        val next = when (change) {
            is DocumentChange.Released -> document?.let { record.copy(document = null).publishing(it.fingerprint) } ?: record
            is DocumentChange.Abandoned -> record.copy(document = null)
            is DocumentChange.Completed ->
                document?.let { settled(record, it.copy(state = WriteState.WRITTEN, id = change.id, name = change.name), found.path) } ?: record
            is DocumentChange.Moved -> document?.takeIf { it.id != null }?.let { record.copy(document = it.copy(name = change.name)) } ?: record
            is DocumentChange.Adopted -> if (document != null) {
                record
            } else {
                val holdsApproved = found.approved?.let(read::revision)?.fingerprint == change.fingerprint
                record.copy(
                    document = PublishedDocument(found.approved.takeIf { holdsApproved }, change.fingerprint, PublishTarget.COPY, WriteState.WRITTEN, change.id, change.name),
                )
            }
        }
        if (next != found.folder) read.tables.putItem(read.itemRow(found, folder = next))
    }

    // The one rule of a finished write (spec 22.4.5; plan 8D): a document at the item's own path is its file and leaves the
    // record; any other is the item's outstanding document, known by its id wherever the provider or the owner names it.
    private fun settled(record: ItemFolder, document: PublishedDocument, itemPath: String): ItemFolder =
        if (document.name == itemPath) record.copy(document = null).publishing(document.fingerprint) else record.copy(document = document).publishing(document.fingerprint)

    // [index] is the finding's place among what this transaction stages, which the review keeps (plan 8E).
    private fun stage(read: Decoded, folder: String, finding: FolderFinding.Changed, pending: MutableSet<Pair<String, String>>, index: Int): Boolean {
        val item = read.activeAt(finding.path)
        val fingerprint = Fingerprint.of(finding.bytes)
        val approved = item?.approved?.let(read::revision)
        val known = FolderItem.known(approved?.fingerprint, item?.folder?.takeIf { it.folder == folder })
        val needsNothing = fingerprint in known || (finding.path to fingerprint) in pending || fingerprint in read.ignored(item, finding.path)
        if (needsNothing) return false
        read.tables.putCandidate(
            CandidateRow(
                newId(), item?.id, null, read.now,
                RowCodec.candidatePayload(finding.bytes, fingerprint, Origin.Folder, item?.approved, finding.path, gate.check(finding.path, finding.bytes), index, finding.kind, finding.source),
            ),
        )
        pending += finding.path to fingerprint
        return true
    }

    private fun stageDeletion(read: Decoded, finding: FolderFinding.Deleted, index: Int): Boolean {
        val item = read.item(finding.item)?.takeIf { it.state == ItemState.ACTIVE && it.path == finding.path } ?: return false
        val approved = item.approved ?: return false
        if (read.candidates().any { it.item == item.id && it.kind == CandidateKind.DELETION }) return false
        val empty = ByteArray(0)
        read.tables.putCandidate(
            CandidateRow(
                newId(), item.id, null, read.now,
                RowCodec.candidatePayload(empty, Fingerprint.of(empty), Origin.Folder, approved, item.path, gate.check(item.path, empty), index, CandidateKind.DELETION),
            ),
        )
        return true
    }

    override fun toString(): String = "FolderOperations"
}
