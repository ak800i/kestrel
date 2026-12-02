package dev.kestrel.customization.folder

import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.Limits
import dev.kestrel.customization.store.CandidateKind
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.FolderFinding
import dev.kestrel.customization.store.FolderItem
import dev.kestrel.customization.store.FolderOperations
import dev.kestrel.customization.store.FolderSnapshot
import dev.kestrel.customization.store.PublishTarget
import java.io.IOException

/** What one publish did (plan 8D): the documents that it wrote and read back, and those that went wrong or stay open. */
data class PublishReport(val written: Int = 0, val failed: Int = 0)

/**
 * Publishing into Kestrel's folder without writing over a file (spec 22.4.5; D38; plan 8D), after a scan: for each active
 * item whose approved revision passes the write gate and is not private, with no outstanding document and no pending
 * deletion, a new document at its path when the folder has no file there, or a published copy beside its file when the
 * file holds another version (a file whose bytes no scan could read waits: [Present.Unread]); and Kestrel's README when
 * the folder has none. Each write is recorded before it starts,
 * by a compare and set on the approved revision ([FolderOperations.startWrite]), then made, then read back: equal bytes
 * complete it; other bytes abandon it as an incomplete copy, which the next publish replaces under a new name; a read-back
 * that fails leaves it open for the next scan to settle.
 */
class FolderPublisher(private val port: FolderPort, private val operations: FolderOperations, private val folder: String) {
    private enum class Write { DONE, FAILED, SKIPPED }

    suspend fun publish(snapshot: FolderSnapshot, present: Map<String, Present>, readme: Boolean): PublishReport {
        var written = 0
        var failed = 0
        if (!readme) if (readme()) written++ else failed++
        for (item in snapshot.items.sortedWith(compareBy(CustomizationStore.ORDER) { it.path })) {
            val (target, path) = target(item, snapshot, present) ?: continue
            when (write(item, target, path)) {
                Write.DONE -> written++
                Write.FAILED -> failed++
                Write.SKIPPED -> Unit
            }
        }
        return PublishReport(written, failed)
    }

    // Where item [item]'s approved revision goes, or null when it needs nothing, must not leave the store, or waits: a copy
    // goes only beside a file that holds another version, so never beside one whose bytes no scan could read (spec 22.4.5;
    // Task 5's review, I1).
    private fun target(item: FolderItem, snapshot: FolderSnapshot, present: Map<String, Present>): Pair<PublishTarget, String>? {
        val file = item.file ?: return null
        if (!file.passes || item.record?.document != null) return null
        if (snapshot.pending.any { it.item == item.id && it.kind == CandidateKind.DELETION }) return null
        val copy = PublishTarget.COPY to Layout.copyPath(item.path)
        return when (val own = present[item.path]) {
            null -> PublishTarget.PATH to item.path
            is Present.Read -> copy.takeIf { own.fingerprint != item.approvedFingerprint }
            is Present.TooLarge -> copy
            is Present.Unread -> null
        }
    }

    private suspend fun write(item: FolderItem, target: PublishTarget, path: String): Write {
        val file = item.file ?: return Write.SKIPPED
        val revision = item.approved ?: return Write.SKIPPED
        val fingerprint = item.approvedFingerprint ?: return Write.SKIPPED
        if (!operations.startWrite(folder, item.id, revision, fingerprint, target)) return Write.SKIPPED
        // A create that fails leaves the write recorded without a document; the next scan abandons it, or settles the
        // document that the provider made after all.
        val created = try {
            port.create(path, mimeOf(path))
        } catch (e: FolderFailure) {
            throw e
        } catch (e: IOException) {
            return Write.FAILED
        }
        operations.created(folder, item.id, created.id, created.path)
        try {
            port.write(created, file.bytes)
        } catch (e: FolderFailure) {
            throw e
        } catch (e: IOException) {
            // The read-back below decides what the document holds.
        }
        val back = try {
            port.read(created.id, Limits.forPath(created.path))
        } catch (e: FolderFailure) {
            throw e
        } catch (e: IOException) {
            return Write.FAILED
        }
        if (back is DocumentBytes.Whole && back.bytes.contentEquals(file.bytes)) {
            operations.written(folder, item.id)
            return Write.DONE
        }
        val found = (back as? DocumentBytes.Whole)?.bytes ?: ByteArray(0)
        operations.abandoned(folder, item.id, FolderFinding.Changed(item.path, found, CandidateKind.INCOMPLETE_COPY, created.path.takeIf { it != item.path }))
        return Write.FAILED
    }

    // Kestrel's README (spec 22.4.4), created only when the folder has none, and read back as an item's write is. One whose
    // write failed or that holds other bytes is deleted, as a document that this publish made and that holds nothing of
    // the owner's, so that the folder has no README and the next publish writes it again (Task 6's review, M1).
    private suspend fun readme(): Boolean {
        val bytes = FolderReadme.TEXT.encodeToByteArray()
        val created = try {
            port.create(Layout.README, MARKDOWN)
        } catch (e: FolderFailure) {
            throw e
        } catch (e: IOException) {
            return false
        }
        val whole = try {
            port.write(created, bytes)
            (port.read(created.id, Limits.forPath(created.path)) as? DocumentBytes.Whole)?.bytes?.contentEquals(bytes) == true
        } catch (e: FolderFailure) {
            throw e
        } catch (e: IOException) {
            false
        }
        if (whole) return true
        try {
            port.deleteCreated(created)
        } catch (e: FolderFailure) {
            throw e
        } catch (e: IOException) {
            // A README that stays is Kestrel's own file at the root: the next scan finds it, and nothing stages it.
        }
        return false
    }

    private fun mimeOf(path: String): String = when {
        path.endsWith(".md") -> MARKDOWN
        path.endsWith(".json") -> "application/json"
        else -> "application/octet-stream"
    }

    override fun toString(): String = "FolderPublisher"

    private companion object {
        const val MARKDOWN = "text/markdown"
    }
}
