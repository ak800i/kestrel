package dev.kestrel.customization.folder

import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.Limits
import dev.kestrel.customization.store.CandidateKind
import dev.kestrel.customization.store.DocumentChange
import dev.kestrel.customization.store.Fingerprint
import dev.kestrel.customization.store.FolderFinding
import dev.kestrel.customization.store.FolderItem
import dev.kestrel.customization.store.FolderSnapshot
import dev.kestrel.customization.store.PublishTarget
import dev.kestrel.customization.store.WriteState
import java.io.IOException

/** A file of the folder as a scan saw it: its document's [id], and the [fingerprint] of its bytes when Kestrel knows them. */
data class Present(val id: String, val fingerprint: String?) {
    override fun toString(): String = "Present(known=${fingerprint != null})"
}

/**
 * What one scan found (spec 22.4.3; plan 8D): the [findings] to stage and the [documents]' changes, which the store takes
 * in one transaction; the [cursor] to keep after that; every item or copy file that it saw by its path ([present]), which
 * the publishing reads; whether the folder has Kestrel's README ([readme]); and the document id of every listed file
 * ([listed]), by which the sync drops the ignored documents that are gone.
 */
class ScanResult(
    val findings: List<FolderFinding>,
    val documents: List<DocumentChange>,
    val cursor: ScanCursor,
    val present: Map<String, Present>,
    val readme: Boolean,
    val listed: Set<String> = emptySet(),
) {
    override fun toString(): String = "ScanResult(findings=${findings.size}, documents=${documents.size}, $cursor)"
}

/**
 * One scan of Kestrel's folder (spec 22.4.3; D52; plan 8D): a metadata pass over every listed file, and a content pass
 * over the changed known files, at most [Limits.NEW_FILES_PER_SCAN] unknown files (the never-tried first, then the
 * retries in turn: [Discovery]), and a rotation of
 * the unchanged known files of at most [Limits.ROTATION_BYTES]. Kestrel's own documents are resolved by their ids before
 * their names ([FolderSnapshot.owned]). It changes nothing itself: a scan cancelled at any read
 * leaves the store and the cursor as they were. A listing's failure ([FolderFailure]) fails it; a read's failure only
 * lists that file as unreadable.
 */
class FolderScan(private val port: FolderPort) {
    private class Listed(val path: String, val entry: FolderEntry, val place: FolderPath)

    private sealed interface Read {
        class Bytes(val bytes: ByteArray) : Read

        data object TooLarge : Read

        data object Failed : Read
    }

    suspend fun scan(record: FolderRecord, previous: ScanCursor, snapshot: FolderSnapshot, ignored: List<IgnoredDocument> = emptyList()): ScanResult {
        val old = previous.of(record.id)
        val number = old.scans + 1
        val owned = snapshot.owned()
        val notUsed = mutableListOf<NotUsedFile>()
        val listed = mutableListOf<Listed>()
        walk(null, "", listed, notUsed)
        // Spec 22.4.5 (review I4): a document that Kestrel made for an item is that item's by its id, whatever its name is
        // now, so it is resolved before its name is classified, and never listed as not used.
        listed.filter { it.entry.id !in owned }.mapNotNull { it.place as? FolderPath.NotUsed }.forEach { notUsed += NotUsedFile(it.path, it.kind) }
        val files = listed.filter { it.entry.id in owned || it.place is FolderPath.Item || it.place is FolderPath.Copy }
        val (known, unknown) = files.partition { isKnown(it, snapshot, old) }
        val discovery = Discovery(unknown, old)
        val rotation = rotation(known.filterNot { changed(it, old) }, old.rotation)
        val outcomes = mutableMapOf<String, ReadOutcome>()
        val read = mutableMapOf<String, ByteArray>()
        // The changed known files are read outside the discovery's quota; the quota bounds only the unknown files.
        for (file in known.filter { changed(it, old) } + discovery.chosen + rotation) {
            when (val outcome = readOne(file)) {
                is Read.Bytes -> {
                    read[file.path] = outcome.bytes
                    outcomes[file.path] = ReadOutcome.READ
                }
                Read.TooLarge -> outcomes[file.path] = ReadOutcome.TOO_LARGE
                Read.Failed -> outcomes[file.path] = ReadOutcome.FAILED
            }
        }
        val seen = files.mapNotNull { file ->
            val before = old.files[file.path]?.takeIf { it.id == file.entry.id }
            val tried = outcomes[file.path]
            when {
                // A file that waits keeps what the last scan knew of it, so that its place among the retries stays.
                file.path in discovery.waiting -> before?.let { file.path to it }
                else -> {
                    val fingerprint = read[file.path]?.let(Fingerprint::of) ?: before?.fingerprint?.takeIf { tried == null && !changed(file, old) }
                    val outcome = tried ?: before?.outcome
                    file.path to SeenFile(file.entry.id, file.entry.size, file.entry.modifiedMillis, fingerprint, outcome, if (tried != null) number else before?.attempt ?: 0)
                }
            }
        }.toMap()
        // A file that was too large or unreadable at its last read is listed so until a read finds otherwise.
        for ((path, file) in seen) {
            when (file.outcome) {
                ReadOutcome.TOO_LARGE -> notUsed += NotUsedFile(path, NotUsedKind.TOO_LARGE)
                ReadOutcome.FAILED -> notUsed += NotUsedFile(path, NotUsedKind.UNREADABLE)
                else -> Unit
            }
        }
        val judged = Judgement(snapshot, old, owned, ignored.associateBy { it.id })
        files.forEach { file -> read[file.path]?.let { judged.file(file, it) } }
        judged.ends(listed.map { it.entry.id }.toSet(), files.map { it.path }.toSet())
        val cursor = ScanCursor(record.id, seen, rotation.lastOrNull()?.path ?: old.rotation, notUsed.distinct().sortedBy { it.path }, discovery.left, number)
        return ScanResult(
            judged.findings, judged.documents, cursor, seen.mapValues { (_, file) -> Present(file.id, file.fingerprint) },
            listed.any { it.place is FolderPath.Readme },
            listed.map { it.entry.id }.toSet(),
        )
    }

    /**
     * Every item and copy file of the folder with the fingerprint of its bytes, by the path that a scan would stage it at
     * (an item's path, or the item's of a copy), for "Delete all customizations" (spec 22.3.8). A file that is too large or
     * unreadable is left out: a scan never stages such a file either.
     */
    suspend fun fingerprints(snapshot: FolderSnapshot): Map<String, Set<String>> {
        val listed = mutableListOf<Listed>()
        walk(null, "", listed, mutableListOf())
        val owned = snapshot.owned()
        val byPath = mutableMapOf<String, MutableSet<String>>()
        for (file in listed) {
            // A document of Kestrel's is its item's by its id, whatever its name is now (review I4).
            val stagedAt = owned[file.entry.id]?.path ?: when (val place = file.place) {
                is FolderPath.Item -> place.path
                is FolderPath.Copy -> place.of
                else -> continue
            }
            val bytes = (readOne(file) as? Read.Bytes)?.bytes ?: continue
            byPath.getOrPut(stagedAt) { mutableSetOf() } += Fingerprint.of(bytes)
        }
        return byPath
    }

    // The listing, down to the layout's depth: a hidden or too deep folder is listed as not used, never opened.
    private suspend fun walk(folderId: String?, prefix: String, files: MutableList<Listed>, notUsed: MutableList<NotUsedFile>) {
        for (entry in port.children(folderId).sortedBy { it.name }) {
            val path = prefix + entry.name
            if (!entry.directory) {
                files += Listed(path, entry, FolderPaths.of(path))
            } else if (FolderPaths.walks(path)) {
                walk(entry.id, "$path/", files, notUsed)
            } else {
                notUsed += NotUsedFile(path, if (path.split('/').any(Layout::hidden)) NotUsedKind.HIDDEN else NotUsedKind.TOO_DEEP)
            }
        }
    }

    // Spec 22.4.3: the known files are the items' paths and the documents that their records name, and a new document at
    // an item's copy name while that item's write has no id yet.
    private fun isKnown(file: Listed, snapshot: FolderSnapshot, old: ScanCursor): Boolean {
        if (snapshot.items.any { it.record?.document?.id == file.entry.id }) return true
        return when (val place = file.place) {
            is FolderPath.Item -> snapshot.itemAt(file.path) != null
            is FolderPath.Copy -> snapshot.itemAt(place.of)?.record?.document?.let { it.id == null && it.state == WriteState.WRITING && file.path !in old.files } == true
            else -> false
        }
    }

    /**
     * The unknown files that this scan reads (spec 22.3.6; review I2), at most [Limits.NEW_FILES_PER_SCAN]: first every
     * file that Kestrel never tried in its present form (no read recorded for its document, or a size or time that
     * changed), by path; then the retries (a file whose metadata is missing, or whose last read failed), the one tried
     * longest ago first, then by path. So no file that was never read waits behind files that are read again, and the
     * retries take turns: a folder of 500 unreadable files and 100 new ones reads the new ones at the next scan.
     */
    private class Discovery(unknown: List<Listed>, old: ScanCursor) {
        val chosen: List<Listed>
        val waiting: Set<String>

        /** How many files that Kestrel never tried wait for the next scan, which the screen names (retries are not new). */
        val left: Int

        init {
            val fresh = mutableListOf<Listed>()
            val retries = mutableListOf<Pair<Listed, Long>>()
            for (file in unknown) {
                val before = old.files[file.path]?.takeIf { it.id == file.entry.id && it.outcome != null }
                val entry = file.entry
                val metadata = entry.size != null && entry.modifiedMillis != null
                when {
                    before == null -> fresh += file
                    // Metadata that is present now and differs from what the last read saw, also missing then (review round 3,
                    // I4), is a change that needs a bounded read.
                    metadata && (before.size != entry.size || before.modified != entry.modifiedMillis) -> fresh += file
                    !metadata || before.outcome == ReadOutcome.FAILED -> retries += file to before.attempt
                }
            }
            val ordered = fresh.sortedBy { it.path } + retries.sortedWith(compareBy({ it.second }, { it.first.path })).map { it.first }
            chosen = ordered.take(Limits.NEW_FILES_PER_SCAN)
            waiting = ordered.drop(Limits.NEW_FILES_PER_SCAN).map { it.path }.toSet()
            left = (fresh.size - Limits.NEW_FILES_PER_SCAN).coerceAtLeast(0)
        }
    }

    // Spec 22.4.3: missing metadata never counts as unchanged, and a file whose bytes Kestrel did not read is read again.
    private fun changed(file: Listed, old: ScanCursor): Boolean {
        val before = old.files[file.path] ?: return true
        val entry = file.entry
        return entry.size == null || entry.modifiedMillis == null || before.fingerprint == null ||
            before.id != entry.id || before.size != entry.size || before.modified != entry.modifiedMillis
    }

    // The unchanged known files that this scan reads again: by path from after [after], around to the start, until they
    // hold Limits.ROTATION_BYTES, at least one, so that every known file is read again in turn.
    private fun rotation(unchanged: List<Listed>, after: String?): List<Listed> {
        val sorted = unchanged.sortedBy { it.path }
        if (sorted.isEmpty()) return emptyList()
        val start = sorted.indexOfFirst { after == null || it.path > after }.let { if (it < 0) 0 else it }
        val chosen = mutableListOf<Listed>()
        var bytes = 0L
        for (file in sorted.drop(start) + sorted.take(start)) {
            val size = file.entry.size ?: 0
            if (chosen.isNotEmpty() && bytes + size > Limits.ROTATION_BYTES) break
            chosen += file
            bytes += size
        }
        return chosen
    }

    private suspend fun readOne(file: Listed): Read = try {
        when (val bytes = port.read(file.entry.id, Limits.forPath(file.path))) {
            is DocumentBytes.Whole -> Read.Bytes(bytes.bytes)
            DocumentBytes.TooLarge -> Read.TooLarge
        }
    } catch (e: FolderFailure) {
        throw e
    } catch (e: IOException) {
        Read.Failed
    }

    /** What the read files mean (spec 22.4.3 and 22.4.5), and the records that this scan settles. */
    private class Judgement(
        private val snapshot: FolderSnapshot,
        private val old: ScanCursor,
        private val owned: Map<String, FolderItem>,
        private val ignored: Map<String, IgnoredDocument>,
    ) {
        val findings = mutableListOf<FolderFinding>()
        val documents = mutableListOf<DocumentChange>()
        private val settled = mutableSetOf<String>()

        fun file(file: Listed, bytes: ByteArray) {
            owned[file.entry.id]?.let { return ownedFile(it, file, bytes) }
            // Review round 3, I3: a document whose bytes a deletion ignored needs nothing while it holds them, whatever its
            // name is now; other bytes in it are the owner's new content.
            if (ignored[file.entry.id]?.fingerprints?.contains(Fingerprint.of(bytes)) == true) return
            when (val place = file.place) {
                is FolderPath.Item -> itemFile(file, bytes)
                is FolderPath.Copy -> copy(file, place.of, bytes)
                else -> Unit
            }
        }

        // Review I4: item [item]'s outstanding document, by its id, wherever it is now. A write that the process did not
        // finish is settled; at the item's own path it is the item's file now, which leaves the record and is judged as the
        // item's file; anywhere else its name follows the rename, and other bytes are a change of that item, never a new item.
        private fun ownedFile(item: FolderItem, file: Listed, bytes: ByteArray) {
            val document = item.record?.document ?: return
            settled += item.id
            if (document.state == WriteState.WRITING) return settle(item, file, bytes)
            if (file.path == item.path) {
                documents += DocumentChange.Released(item.id)
                if (Fingerprint.of(bytes) !in item.known) findings += FolderFinding.Changed(file.path, bytes)
                return
            }
            if (file.path != document.name) documents += DocumentChange.Moved(item.id, file.path)
            if (Fingerprint.of(bytes) != document.fingerprint) findings += FolderFinding.Changed(item.path, bytes, CandidateKind.CHANGE, file.path)
        }

        // Every item's record that this scan did not settle: a recorded document that is gone is released; a write whose
        // document never appeared is abandoned. Then each item whose file held its approved content and is gone is a deletion.
        fun ends(listedIds: Set<String>, paths: Set<String>) {
            for (item in snapshot.items) {
                val document = item.record?.document ?: continue
                if (item.id in settled || (document.id != null && document.id in listedIds)) continue
                documents += if (document.state == WriteState.WRITTEN) DocumentChange.Released(item.id) else DocumentChange.Abandoned(item.id)
            }
            for (item in snapshot.items) {
                val before = old.files[item.path] ?: continue
                if (item.path !in paths && before.fingerprint != null && before.fingerprint == item.approvedFingerprint) {
                    findings += FolderFinding.Deleted(item.id, item.path)
                }
            }
        }

        private fun itemFile(file: Listed, bytes: ByteArray) {
            val item = snapshot.itemAt(file.path)
            val document = item?.record?.document
            if (item != null && document != null && document.state == WriteState.WRITING && writes(item, file, PublishTarget.PATH)) return settle(item, file, bytes)
            // A provider that keeps a document's id when it moves: the owner moved Kestrel's copy over the item's file.
            if (item != null && document != null && document.target == PublishTarget.COPY && document.id == file.entry.id && settled.add(item.id)) {
                documents += DocumentChange.Released(item.id)
            }
            if (item != null && Fingerprint.of(bytes) in item.known) return
            findings += FolderFinding.Changed(file.path, bytes)
        }

        private fun copy(file: Listed, of: String, bytes: ByteArray) {
            val item = snapshot.itemAt(of)
            val fingerprint = Fingerprint.of(bytes)
            val document = item?.record?.document
            if (item != null && document != null && writes(item, file, PublishTarget.COPY)) {
                if (document.state == WriteState.WRITING) return settle(item, file, bytes)
                settled += item.id
                if (fingerprint != document.fingerprint) findings += FolderFinding.Changed(of, bytes, CandidateKind.CHANGE, file.path)
                return
            }
            if (item != null && fingerprint in item.known) {
                if (document == null && settled.add(item.id)) documents += DocumentChange.Adopted(item.id, file.entry.id, file.path, fingerprint)
                return
            }
            findings += FolderFinding.Changed(of, bytes, CandidateKind.CHANGE, file.path)
        }

        // Whether [file] is the outstanding document of [item]'s record for [target]: the one that it names, or, for a
        // write whose process ended before its id was recorded, a document new since the last scan at the write's target.
        private fun writes(item: FolderItem, file: Listed, target: PublishTarget): Boolean {
            val document = item.record?.document ?: return false
            if (document.target != target) return false
            if (document.id != null) return document.id == file.entry.id
            return document.state == WriteState.WRITING && file.path !in old.files
        }

        // A write that the process did not finish: equal bytes complete it, other bytes abandon it as an incomplete copy.
        private fun settle(item: FolderItem, file: Listed, bytes: ByteArray) {
            val document = item.record?.document ?: return
            settled += item.id
            if (Fingerprint.of(bytes) == document.fingerprint) {
                documents += DocumentChange.Completed(item.id, file.entry.id, file.path)
            } else {
                documents += DocumentChange.Abandoned(item.id)
                findings += FolderFinding.Changed(item.path, bytes, CandidateKind.INCOMPLETE_COPY, file.path.takeIf { it != item.path })
            }
        }
    }

    override fun toString(): String = "FolderScan"
}
