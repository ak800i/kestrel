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
import dev.kestrel.customization.store.fitsTheFolder
import java.io.IOException

/** What one publish did (plan 8D): the documents that it wrote and read back, and those that went wrong or stay open. */
data class PublishReport(val written: Int = 0, val failed: Int = 0)

/**
 * Publishing into Kestrel's folder without writing over a file (spec 22.4.5; D38; plan 8D), after a scan: for each active
 * item whose approved revision passes the write gate, is not private and fits its path's limit (plan 8F), with no
 * outstanding document and no pending
 * deletion, a new document at its path when the folder has no file there, or a published copy beside its file when the
 * file holds another version (a file whose bytes no scan could read waits: [Present.Unread]); and Kestrel's README when
 * the folder has none, recorded in the folder's setting ([ReadmeWrite]). Each write is recorded before it starts,
 * by a compare and set on the approved revision ([FolderOperations.startWrite]), then made, then read back: equal bytes
 * complete it, and the cursor keeps the read-back as what Kestrel last read of the document; other bytes abandon it as an
 * incomplete copy, which the next publish replaces under a new name; a read-back that fails leaves it open for the next
 * scan to settle.
 */
class FolderPublisher(
    private val port: FolderPort,
    private val operations: FolderOperations,
    private val folder: String,
    private val settings: FolderSettings,
) {
    private enum class Write { DONE, FAILED, SKIPPED }

    suspend fun publish(snapshot: FolderSnapshot, present: Map<String, Present>, readme: Boolean): PublishReport {
        var written = 0
        var failed = 0
        if (!readme) {
            when (readme()) {
                Write.DONE -> written++
                Write.FAILED -> failed++
                Write.SKIPPED -> Unit
            }
        }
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
    // Task 5's review, I1), and no revision larger than its path's limit goes at all, because no read could take it back
    // (plan 8F, "Changes to the design" 14).
    private fun target(item: FolderItem, snapshot: FolderSnapshot, present: Map<String, Present>): Pair<PublishTarget, String>? {
        val file = item.file ?: return null
        if (!file.passes || item.record?.document != null || !fitsTheFolder(item.path, file.bytes.size)) return null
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
        // The document holds the item's bytes, so it is read back with the item's limit, whatever name the provider gave it,
        // also " (1)" at the item's own path (plan 8F, "Changes to the design" 14).
        val back = try {
            port.read(created.id, Limits.forPath(item.path))
        } catch (e: FolderFailure) {
            throw e
        } catch (e: IOException) {
            return Write.FAILED
        }
        if (back is DocumentBytes.Whole && back.bytes.contentEquals(file.bytes)) {
            operations.written(folder, item.id)
            readBack(created, fingerprint, file.bytes.size)
            return Write.DONE
        }
        val found = (back as? DocumentBytes.Whole)?.bytes ?: ByteArray(0)
        operations.abandoned(folder, item.id, FolderFinding.Changed(item.path, found, CandidateKind.INCOMPLETE_COPY, created.path.takeIf { it != item.path }))
        return Write.FAILED
    }

    // Kestrel's README (spec 22.4.4), created only when the folder has none, written once and never written over or deleted
    // (D38; Task 6's re-check). Its write is recorded before the create and its document's id after it, so that a process
    // that ends or a cancellation is settled by the next scan; the read-back settles it now: Kestrel's text whole is done;
    // the owner's bytes are his README, and the record goes; anything else keeps the document as it is and the record,
    // and the screen asks the owner to delete it, after which the next sync writes it again.
    private suspend fun readme(): Write {
        recordReadme(ReadmeWrite())
        val created = try {
            port.create(Layout.README, MARKDOWN)
        } catch (e: FolderFailure) {
            throw e
        } catch (e: IOException) {
            return Write.FAILED
        }
        recordReadme(ReadmeWrite(created.id))
        try {
            port.write(created, FolderReadme.TEXT.encodeToByteArray())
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
            return Write.FAILED.also { recordReadme(ReadmeWrite(created.id, incomplete = true)) }
        }
        return when (FolderReadme.judge(back)) {
            ReadmeBytes.KESTRELS -> Write.DONE.also { recordReadme(null) }
            ReadmeBytes.OWNERS -> Write.SKIPPED.also { recordReadme(null) }
            ReadmeBytes.INCOMPLETE -> Write.FAILED.also { recordReadme(ReadmeWrite(created.id, incomplete = true)) }
        }
    }

    private suspend fun recordReadme(write: ReadmeWrite?) = settings.setSetting(settings.setting().copy(readme = write))

    // A read-back that held the written bytes is a read of the document, so the cursor keeps it as a scan keeps its reads
    // (plan 8D, the fix round after Task 9, D): what holds each item's approved revision is then known at once
    // (FolderSync.status). The provider's time is not known here, so the next scan reads the document again (spec
    // 22.4.3: missing metadata never counts as unchanged) and its view replaces this one.
    private suspend fun readBack(created: Created, fingerprint: String, size: Int) {
        val cursor = settings.cursor().of(folder)
        val seen = SeenFile(created.id, size.toLong(), modified = null, fingerprint, ReadOutcome.READ, cursor.scans)
        settings.setCursor(cursor.copy(files = cursor.files + (created.path to seen)))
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
