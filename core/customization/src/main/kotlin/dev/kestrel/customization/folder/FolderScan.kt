package dev.kestrel.customization.folder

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

/**
 * A file of the folder as a scan saw it, by its document's [id] and what Kestrel knows of its bytes (spec 22.4.5; plan 8D,
 * Task 5's review): it read them whole ([Read]), they are larger than their limit ([TooLarge]), or it does not know them
 * ([Unread]: the last read failed, or none was tried yet). A publish writes a copy only beside a file that holds another
 * version, so never beside an [Unread] one. toString prints only the kind.
 */
sealed interface Present {
    val id: String

    data class Read(override val id: String, val fingerprint: String) : Present {
        override fun toString(): String = "Present.Read"
    }

    data class TooLarge(override val id: String) : Present {
        override fun toString(): String = "Present.TooLarge"
    }

    data class Unread(override val id: String) : Present {
        override fun toString(): String = "Present.Unread"
    }

    companion object {
        /** What the cursor's [file] says: the fingerprint of the bytes that Kestrel read, else how its last read went. */
        fun of(file: SeenFile): Present = when {
            file.fingerprint != null -> Read(file.id, file.fingerprint)
            file.outcome == ReadOutcome.TOO_LARGE -> TooLarge(file.id)
            else -> Unread(file.id)
        }
    }
}

/**
 * What one scan found (spec 22.4.3; plan 8D): the [findings] to stage and the [documents]' changes, which the store takes
 * in one transaction; the [cursor] to keep after that; every item or copy file that it saw by its path ([present]), which
 * the publishing reads; whether the folder has a README ([readme]); the document id of every listed file ([listed]), by
 * which the sync drops the ignored documents that are gone; Kestrel's README write as this scan settled it
 * ([readmeWrite], null once it is settled), which the sync keeps; and, by item, the fingerprint of the approved bytes that
 * it read in the folder for that item ([outside]), which the store keeps as evidence of bytes outside it (plan 8E).
 */
class ScanResult(
    val findings: List<FolderFinding>,
    val documents: List<DocumentChange>,
    val cursor: ScanCursor,
    val present: Map<String, Present>,
    val readme: Boolean,
    val listed: Set<String>,
    val readmeWrite: ReadmeWrite?,
    val outside: Map<String, String> = emptyMap(),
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

    suspend fun scan(record: FolderRecord, previous: ScanCursor, snapshot: FolderSnapshot, ignored: List<IgnoredDocument>, readme: ReadmeWrite?): ScanResult {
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
        val unfinished = files.mapNotNull { file -> unfinishedWrite(file, snapshot, old)?.let { file.path to it } }.toMap()
        val (known, unknown) = files.partition { isKnown(it, snapshot, owned, unfinished) }
        val discovery = Discovery(unknown, old)
        val rotation = rotation(known.filterNot { changed(it, old) }, old.rotation, owned)
        val outcomes = mutableMapOf<String, ReadOutcome>()
        val read = mutableMapOf<String, ByteArray>()
        // The changed known files are read outside the discovery's quota; the quota bounds only the unknown files.
        for (file in known.filter { changed(it, old) } + discovery.chosen + rotation) {
            when (val outcome = readOne(file, owned)) {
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
        // Task 5's review, M1, and the controller's decision on it: an unfinished write's document whose read failed keeps
        // the write open and stays out of the cursor, so that the next scan meets it as new at the write's target again,
        // reads it, and settles the write. Kestrel's own bytes always fit their limit, so a document that is too large is
        // not Kestrel's write: the write ends, and the file is judged as any other file at its path.
        val unread = unfinished.filterKeys { outcomes[it] == ReadOutcome.FAILED }
        val judged = Judgement(snapshot, old, owned, unfinished, unread.values.map { it.id }.toSet(), ignored.associateBy { it.id })
        files.forEach { file -> read[file.path]?.let { judged.file(file, it) } }
        judged.ends(listed.map { it.entry.id }.toSet(), files.map { it.path }.toSet())
        val kept = seen.filterKeys { it !in unread }
        val cursor = ScanCursor(record.id, kept, rotation.lastOrNull()?.path ?: old.rotation, notUsed.distinct().sortedBy { it.path }, discovery.left, number)
        return ScanResult(
            judged.findings, judged.documents, cursor, seen.mapValues { (_, file) -> Present.of(file) },
            listed.any { it.place is FolderPath.Readme },
            listed.map { it.entry.id }.toSet(),
            readme?.let { settle(it, listed) },
            judged.outside,
        )
    }

    // Task 6's re-check: Kestrel's recorded README write, by the README that the folder holds now: the recorded document,
    // or for a write whose process ended before its id was recorded, the README at the root. Gone, Kestrel's text whole,
    // or the owner's bytes settle it; a part of Kestrel's text, or a read that failed, keeps it, with the document's id.
    private suspend fun settle(write: ReadmeWrite, listed: List<Listed>): ReadmeWrite? {
        val file = listed.firstOrNull { it.place is FolderPath.Readme && (write.id == null || it.entry.id == write.id) } ?: return null
        val read = try {
            port.read(file.entry.id, Limits.forPath(file.path))
        } catch (e: FolderFailure) {
            throw e
        } catch (e: IOException) {
            return ReadmeWrite(file.entry.id, incomplete = true)
        }
        return ReadmeWrite(file.entry.id, incomplete = true).takeIf { FolderReadme.judge(read) == ReadmeBytes.INCOMPLETE }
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
            val bytes = (readOne(file, owned) as? Read.Bytes)?.bytes ?: continue
            byPath.getOrPut(stagedAt) { mutableSetOf() } += Fingerprint.of(bytes)
        }
        return byPath
    }

    // The listing, down to the layout's depth: a folder that FolderPaths does not walk is listed as not used, never opened.
    private suspend fun walk(folderId: String?, prefix: String, files: MutableList<Listed>, notUsed: MutableList<NotUsedFile>) {
        for (entry in port.children(folderId).sortedBy { it.name }) {
            val path = prefix + entry.name
            if (!entry.directory) {
                files += Listed(path, entry, FolderPaths.of(path))
                continue
            }
            when (val reason = FolderPaths.unwalked(path)) {
                null -> walk(entry.id, "$path/", files, notUsed)
                else -> notUsed += NotUsedFile(path, reason)
            }
        }
    }

    // Spec 22.4.3: the known files are the items' paths, the documents that their records name ([owned]), and the new
    // documents of the writes that a process did not finish before it recorded their ids ([unfinished]).
    private fun isKnown(file: Listed, snapshot: FolderSnapshot, owned: Map<String, FolderItem>, unfinished: Map<String, FolderItem>): Boolean =
        file.entry.id in owned || file.path in unfinished || (file.place is FolderPath.Item && snapshot.itemAt(file.path) != null)

    // Spec 22.4.5: the item whose write the process did not finish before it recorded the new document's id, when [file] is
    // that document: one that the last scan did not record, at the write's target (the item's path, or its copy's name).
    // A write whose id is recorded is the item's by that id ([FolderSnapshot.owned]), never by a name.
    private fun unfinishedWrite(file: Listed, snapshot: FolderSnapshot, old: ScanCursor): FolderItem? {
        if (file.path in old.files) return null
        val (item, target) = when (val place = file.place) {
            is FolderPath.Item -> snapshot.itemAt(place.path) to PublishTarget.PATH
            is FolderPath.Copy -> snapshot.itemAt(place.of) to PublishTarget.COPY
            else -> return null
        }
        val document = item?.record?.document ?: return null
        return item.takeIf { document.id == null && document.state == WriteState.WRITING && document.target == target }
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

    // Spec 22.4.3: missing metadata never counts as unchanged, and a file whose bytes Kestrel did not read is read again,
    // except one that was too large for its limit with the same id, size and time, as the discovery takes it (Task 5's
    // review, M5): only the rotation reads that one again.
    private fun changed(file: Listed, old: ScanCursor): Boolean {
        val before = old.files[file.path] ?: return true
        val entry = file.entry
        val knownBytes = before.fingerprint != null || before.outcome == ReadOutcome.TOO_LARGE
        return entry.size == null || entry.modifiedMillis == null || !knownBytes ||
            before.id != entry.id || before.size != entry.size || before.modified != entry.modifiedMillis
    }

    // The unchanged known files that this scan reads again: by path from after [after], around to the start, until they
    // hold Limits.ROTATION_BYTES, at least one, so that every known file is read again in turn. A file counts with the
    // bytes that its bounded read takes, at most its limit and one byte.
    private fun rotation(unchanged: List<Listed>, after: String?, owned: Map<String, FolderItem>): List<Listed> {
        val sorted = unchanged.sortedBy { it.path }
        if (sorted.isEmpty()) return emptyList()
        val start = sorted.indexOfFirst { after == null || it.path > after }.let { if (it < 0) 0 else it }
        val chosen = mutableListOf<Listed>()
        var bytes = 0L
        for (file in sorted.drop(start) + sorted.take(start)) {
            val size = minOf(file.entry.size ?: 0, limitOf(file, owned) + 1L)
            if (chosen.isNotEmpty() && bytes + size > Limits.ROTATION_BYTES) break
            chosen += file
            bytes += size
        }
        return chosen
    }

    // A file's read limit (spec 22.3.6): its item's when it is a document that Kestrel made for an item, which holds that
    // item's bytes whatever name the provider gave it (plan 8F, "Changes to the design" 14), else its path's.
    private fun limitOf(file: Listed, owned: Map<String, FolderItem>): Int = Limits.forPath(owned[file.entry.id]?.path ?: file.path)

    private suspend fun readOne(file: Listed, owned: Map<String, FolderItem>): Read = try {
        when (val bytes = port.read(file.entry.id, limitOf(file, owned))) {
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
        private val unfinished: Map<String, FolderItem>,
        private val waiting: Set<String>,
        private val ignored: Map<String, IgnoredDocument>,
    ) {
        val findings = mutableListOf<FolderFinding>()
        val documents = mutableListOf<DocumentChange>()

        // By item, the approved bytes that this scan read in the folder for it (plan 8E).
        val outside = mutableMapOf<String, String>()
        private val settled = mutableSetOf<String>()

        // Bytes that need nothing for [item]; when they are its approved bytes, the folder holds them, which the store keeps.
        private fun known(item: FolderItem, fingerprint: String): Boolean {
            if (fingerprint !in item.known) return false
            if (fingerprint == item.approvedFingerprint) outside[item.id] = fingerprint
            return true
        }

        fun file(file: Listed, bytes: ByteArray) {
            owned[file.entry.id]?.let { return ownedFile(it, file, bytes) }
            // Review round 3, I3: a document whose bytes a deletion ignored needs nothing while it holds them, whatever its
            // name is now; other bytes in it are the owner's new content.
            if (ignored[file.entry.id]?.fingerprints?.contains(Fingerprint.of(bytes)) == true) return
            unfinished[file.path]?.let { return settle(it, file, bytes) }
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
                if (!known(item, Fingerprint.of(bytes))) findings += FolderFinding.Changed(file.path, bytes)
                return
            }
            if (file.path != document.name) documents += DocumentChange.Moved(item.id, file.path)
            if (Fingerprint.of(bytes) != document.fingerprint) findings += FolderFinding.Changed(item.path, bytes, CandidateKind.CHANGE, file.path)
        }

        // Every item's record that this scan did not settle: a recorded document that is gone is released; a write whose
        // document never appeared, or is too large to be Kestrel's, is abandoned, but not one whose new document this scan
        // found and could not read ([waiting]; Task 5's review, M1): the next scan reads it and settles it. Then each item
        // whose file held its approved content and is gone is a deletion.
        fun ends(listedIds: Set<String>, paths: Set<String>) {
            for (item in snapshot.items) {
                val document = item.record?.document ?: continue
                if (item.id in settled || item.id in waiting || (document.id != null && document.id in listedIds)) continue
                documents += if (document.state == WriteState.WRITTEN) DocumentChange.Released(item.id) else DocumentChange.Abandoned(item.id)
            }
            for (item in snapshot.items) {
                val before = old.files[item.path] ?: continue
                if (item.path !in paths && before.fingerprint != null && before.fingerprint == item.approvedFingerprint) {
                    findings += FolderFinding.Deleted(item.id, item.path)
                }
            }
        }

        // An item's file that no record names: bytes that need nothing for its item are none of the owner's changes.
        private fun itemFile(file: Listed, bytes: ByteArray) {
            val item = snapshot.itemAt(file.path)
            if (item != null && known(item, Fingerprint.of(bytes))) return
            findings += FolderFinding.Changed(file.path, bytes)
        }

        // A copy that no record names: one that holds bytes that Kestrel published for its item becomes that item's
        // outstanding copy while it has none; other bytes are the owner's change of the item.
        private fun copy(file: Listed, of: String, bytes: ByteArray) {
            val item = snapshot.itemAt(of)
            val fingerprint = Fingerprint.of(bytes)
            if (item != null && known(item, fingerprint)) {
                if (item.record?.document == null && settled.add(item.id)) documents += DocumentChange.Adopted(item.id, file.entry.id, file.path, fingerprint)
                return
            }
            findings += FolderFinding.Changed(of, bytes, CandidateKind.CHANGE, file.path)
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
