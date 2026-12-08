package dev.kestrel.customization.store

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The store's folder transactions (main spec 22.4.3 and 22.4.5; plan 8D). */
class FolderOperationsTest {
    private val rows = MemoryRows()
    private var now = 1_000L
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, rows, { now }, { "id${++ids}" })
    private val folder = store.folder

    private suspend fun approvedItem(path: String, text: String): ChangeResult.Done =
        store.save(OwnEdit(null, path, text, null)) as ChangeResult.Done

    private fun changed(path: String, text: String, source: String? = null) = FolderFinding.Changed(path, text.encodeToByteArray(), source = source)

    // Spec 22.4.3: other bytes become a candidate of the folder against the item's approved revision.
    @Test
    fun aChangeInTheFolderIsStagedOnceAgainstTheApprovedRevision() = runTest {
        val done = approvedItem(TRAVEL, "Book with Ana.\n")

        val first = folder.apply(FOLDER, listOf(changed(TRAVEL, "Book with Mila.\n")), emptyList())
        val again = folder.apply(FOLDER, listOf(changed(TRAVEL, "Book with Mila.\n"), changed(TRAVEL, "Book with Ana.\n")), emptyList())

        assertEquals(FolderStaged(staged = 1, skipped = 0), first)
        assertEquals(FolderStaged(staged = 0, skipped = 2), again)
        val pending = store.view().pending.single()
        assertEquals(Origin.Folder, pending.origin)
        assertEquals(CandidateKind.CHANGE, pending.kind)
        assertEquals(done.item, pending.item)
        assertEquals(done.revision, pending.base)
    }

    // Plan 8D (review I4): a write at the item's path whose name the provider changed, because the name was taken meanwhile,
    // stays the item's outstanding document by its id; one at the path itself is the item's file and leaves the record; a
    // rename of the outstanding document is followed by its id.
    @Test
    fun aPathWriteThatTheProviderRenamedStaysTheItemsDocument() = runTest {
        val renamed = approvedItem(TRAVEL, "One.\n")
        val exact = approvedItem(OTHER, "---\ndescription: x\n---\nTwo.\n")
        for ((done, name, id) in listOf(Triple(renamed, "instructions/kestrel-instructions (1).md", "doc-1"), Triple(exact, OTHER, "doc-2"))) {
            val fingerprint = store.folder.snapshot(FOLDER).item(done.item)!!.approvedFingerprint!!
            assertTrue(folder.startWrite(FOLDER, done.item, done.revision, fingerprint, PublishTarget.PATH))
            folder.created(FOLDER, done.item, id, name)
            folder.written(FOLDER, done.item)
        }
        folder.apply(FOLDER, emptyList(), listOf(DocumentChange.Moved(renamed.item, "instructions/elsewhere.instructions.md")))

        val snapshot = folder.snapshot(FOLDER)
        val kept = snapshot.item(renamed.item)!!.record!!.document!!
        assertEquals(WriteState.WRITTEN to "instructions/elsewhere.instructions.md", kept.state to kept.name)
        assertNull(snapshot.item(exact.item)!!.record!!.document)
        assertEquals(mapOf("doc-1" to renamed.item), snapshot.owned().mapValues { it.value.id })
    }

    // Spec 22.4.3: bytes that Kestrel published for the item need nothing, and an ignored version never comes back.
    @Test
    fun kestrelsOwnBytesAndIgnoredVersionsAreNotStaged() = runTest {
        val done = approvedItem(TRAVEL, "One.\n")
        val one = Fingerprint.of("One.\n".encodeToByteArray())
        assertTrue(folder.startWrite(FOLDER, done.item, done.revision, one, PublishTarget.COPY))
        folder.created(FOLDER, done.item, "doc-1", COPY)
        folder.written(FOLDER, done.item)
        store.save(OwnEdit(done.item, TRAVEL, "Three.\n", done.revision))
        folder.apply(FOLDER, listOf(changed(TRAVEL, "Two.\n")), emptyList())
        assertTrue(store.ignore(store.view().pending.single().ref))

        val staged = folder.apply(FOLDER, listOf(changed(TRAVEL, "One.\n", source = COPY), changed(TRAVEL, "Two.\n")), emptyList())

        assertEquals(FolderStaged(staged = 0, skipped = 2), staged)
        assertEquals(emptyList<CandidateSummary>(), store.view().pending)
        assertEquals(FolderStaged(staged = 1, skipped = 0), folder.apply(FOLDER, listOf(changed(TRAVEL, "Four.\n")), emptyList()))
    }

    // Spec 22.4.3: a new file is a new item's candidate, which an approval makes an item of the kind of its path.
    @Test
    fun aNewFileIsANewCandidateAndItsApprovalMakesAnItem() = runTest {
        folder.apply(FOLDER, listOf(changed(OTHER, "---\ndescription: x\n---\nTwo.\n")), emptyList())
        val pending = store.view().pending.single()
        assertNull(pending.item)

        val done = store.approve(store.review(pending.id)!!.ref) as ChangeResult.Done

        assertEquals(OTHER, store.view().items.single { it.id == done.item }.path)
    }

    // Spec 22.4.3 and "Changes to the design": a deletion is a candidate of its own kind; its approval deletes the item, and
    // its folder bytes are ignored; ignoring it keeps the item and records no version.
    @Test
    fun aDeletionInTheFolderIsACandidateWhoseApprovalDeletesTheItem() = runTest {
        val kept = approvedItem(OTHER, "---\ndescription: x\n---\nKept.\n")
        val gone = approvedItem(TRAVEL, "Gone.\n")
        folder.apply(FOLDER, listOf(FolderFinding.Deleted(kept.item, OTHER), FolderFinding.Deleted(gone.item, TRAVEL)), emptyList())
        folder.apply(FOLDER, listOf(FolderFinding.Deleted(gone.item, TRAVEL)), emptyList())
        val pending = store.view().pending
        assertEquals(listOf(CandidateKind.DELETION, CandidateKind.DELETION), pending.map { it.kind })

        assertTrue(store.ignore(pending.single { it.item == kept.item }.ref))
        val deleted = store.approve(store.review(pending.single { it.item == gone.item }.id)!!.ref)

        assertEquals(ChangeResult.Deleted(gone.item), deleted)
        assertEquals(listOf(OTHER), store.view().items.map { it.path })
        assertEquals(emptyList<CandidateSummary>(), store.view().pending)
        // The ignored deletion recorded no version: an empty file at the kept item's path is a change of its own.
        assertEquals(FolderStaged(1, 0), folder.apply(FOLDER, listOf(changed(OTHER, "")), emptyList()))
    }

    // Spec 22.4.5: a write is recorded before it starts, by a compare and set on the approved revision and the free slot.
    @Test
    fun aWriteStartsOnlyWhileItsRevisionIsApprovedAndNoDocumentIsOutstanding() = runTest {
        val first = approvedItem(TRAVEL, "One.\n")
        val one = Fingerprint.of("One.\n".encodeToByteArray())
        val two = Fingerprint.of("Two.\n".encodeToByteArray())

        assertTrue(folder.startWrite(FOLDER, first.item, first.revision, one, PublishTarget.COPY))
        assertFalse(folder.startWrite(FOLDER, first.item, first.revision, one, PublishTarget.COPY))
        folder.created(FOLDER, first.item, "doc-1", COPY)
        folder.written(FOLDER, first.item)
        val record = folder.snapshot(FOLDER).items.single().record!!
        assertEquals(PublishedDocument(first.revision, one, PublishTarget.COPY, WriteState.WRITTEN, "doc-1", COPY), record.document)
        assertFalse(folder.startWrite(FOLDER, first.item, first.revision, one, PublishTarget.PATH))
        // The owner moved the copy over the item's file: the slot is free, so only the revision can refuse a write now.
        folder.apply(FOLDER, emptyList(), listOf(DocumentChange.Released(first.item)))
        assertNull(folder.snapshot(FOLDER).items.single().record!!.document)

        val second = store.save(OwnEdit(first.item, TRAVEL, "Two.\n", first.revision)) as ChangeResult.Done

        assertFalse(folder.startWrite(FOLDER, first.item, first.revision, one, PublishTarget.PATH))
        assertTrue(folder.startWrite(FOLDER, first.item, second.revision, two, PublishTarget.PATH))
        val writing = folder.snapshot(FOLDER).items.single().record!!.document!!
        assertEquals(PublishedDocument(second.revision, two, PublishTarget.PATH, WriteState.WRITING), writing)
    }

    // Spec 22.4.3: after an approved deletion in the folder, no version that the store held for the item comes back from
    // its copy: neither one that the owner ignored, nor one that was pending when the deletion dropped it.
    @Test
    fun anApprovedDeletionKeepsEveryVersionThatTheStoreHeldForTheItem() = runTest {
        for (pendingEdit in listOf(false, true)) {
            val done = approvedItem(TRAVEL, "One.\n")
            val one = Fingerprint.of("One.\n".encodeToByteArray())
            assertTrue(folder.startWrite(FOLDER, done.item, done.revision, one, PublishTarget.COPY))
            folder.created(FOLDER, done.item, "doc-$pendingEdit", COPY)
            folder.written(FOLDER, done.item)
            val edit = changed(TRAVEL, "X $pendingEdit.\n", source = COPY)

            assertEquals(FolderStaged(1, 0), folder.apply(FOLDER, listOf(edit), emptyList()))
            val staged = store.view().pending.single()
            assertEquals(COPY to CandidateKind.CHANGE, staged.source to staged.kind)
            if (!pendingEdit) {
                assertTrue(store.ignore(staged.ref))
                assertEquals(emptyList<CandidateSummary>(), store.view().pending)
            }
            folder.apply(FOLDER, listOf(FolderFinding.Deleted(done.item, TRAVEL)), emptyList())
            val deletion = store.view().pending.single { it.kind == CandidateKind.DELETION }
            assertEquals(ChangeResult.Deleted(done.item), store.approve(store.review(deletion.id)!!.ref))
            assertEquals(emptyList<CandidateSummary>(), store.view().pending)

            assertEquals("pending=$pendingEdit", FolderStaged(0, 1), folder.apply(FOLDER, listOf(edit), emptyList()))
        }
    }

    // The whole-plan review, I1: a rename leaves the old path by the rule of a deletion (`leave`): every version that the
    // store held for the item (here one of the folder that the owner ignored) and its approved revision's become ignored
    // versions of the old path, so that neither is staged there as a new file, while other bytes there are.
    @Test
    fun aRenameKeepsEveryVersionThatTheStoreHeldForTheItemAtItsOldPath() = runTest {
        val done = approvedItem(OTHER, "---\ndescription: x\n---\nOne.\n")
        val ignored = changed(OTHER, "---\ndescription: x\n---\nIgnored.\n")
        folder.apply(FOLDER, listOf(ignored), emptyList())
        assertTrue(store.ignore(store.view().pending.single().ref))

        assertTrue(store.save(OwnEdit(done.item, RENAMED, "---\ndescription: x\n---\nOne.\n", done.revision)) is ChangeResult.Done)
        val approved = changed(OTHER, "---\ndescription: x\n---\nOne.\n")
        val other = changed(OTHER, "---\ndescription: x\n---\nOther.\n")

        assertEquals(FolderStaged(1, 2), folder.apply(FOLDER, listOf(approved, ignored, other), emptyList()))
        assertEquals(listOf(OTHER to null), store.view().pending.map { it.path to it.item })
    }

    // Task 6's review, I1: a snapshot, which every sync and the folder's status read, reads the candidates once, whatever
    // the number of items; each candidate costs a decryption in the app. The versions that the store holds for each item,
    // which only Delete all's manifest needs, are read apart, with the candidates read once too.
    @Test
    fun aSnapshotReadsTheCandidatesOnce() = runTest {
        val travel = approvedItem(TRAVEL, "One.\n")
        approvedItem(OTHER, "---\ndescription: x\n---\nTwo.\n")
        folder.apply(FOLDER, listOf(changed(TRAVEL, "Three.\n")), emptyList())
        val before = rows.candidateReads

        folder.snapshot(FOLDER)
        val bySnapshot = rows.candidateReads - before
        val held = folder.held()

        assertEquals(1 to 2, bySnapshot to rows.candidateReads - before)
        assertEquals(setOf(Fingerprint.of("Three.\n".encodeToByteArray())), held[travel.item])
    }

    // Spec 22.4.5: a document at the item's path is the item's file once written; its bytes stay Kestrel's own.
    @Test
    fun aNewDocumentAtThePathIsTheItemsFileOnceWritten() = runTest {
        val done = approvedItem(TRAVEL, "One.\n")
        val one = Fingerprint.of("One.\n".encodeToByteArray())
        folder.startWrite(FOLDER, done.item, done.revision, one, PublishTarget.PATH)
        folder.created(FOLDER, done.item, "doc-1", TRAVEL)

        folder.written(FOLDER, done.item)

        val record = folder.snapshot(FOLDER).items.single().record!!
        assertNull(record.document)
        assertEquals(listOf(one), record.published)
    }

    // Spec 22.4.5 and "Changes to the design": a write that went wrong leaves the record and is staged as an incomplete copy.
    @Test
    fun aWriteThatWentWrongIsStagedAsAnIncompleteCopyAndLeavesTheRecord() = runTest {
        val done = approvedItem(TRAVEL, "One.\n")
        folder.startWrite(FOLDER, done.item, done.revision, Fingerprint.of("One.\n".encodeToByteArray()), PublishTarget.COPY)
        folder.created(FOLDER, done.item, "doc-1", COPY)

        folder.abandoned(FOLDER, done.item, FolderFinding.Changed(TRAVEL, "On".encodeToByteArray(), CandidateKind.INCOMPLETE_COPY, COPY))

        assertNull(folder.snapshot(FOLDER).items.single().record!!.document)
        val pending = store.view().pending.single()
        assertEquals(CandidateKind.INCOMPLETE_COPY, pending.kind)
        assertEquals(COPY, pending.source)
        assertTrue(folder.startWrite(FOLDER, done.item, done.revision, Fingerprint.of("One.\n".encodeToByteArray()), PublishTarget.COPY))
    }

    // "Changes to the design": what Kestrel wrote into another folder counts as none, and a change of the item keeps it.
    @Test
    fun anotherFoldersRecordCountsAsNoneAndAnItemsChangeKeepsItsRecord() = runTest {
        val done = approvedItem(TRAVEL, "One.\n")
        folder.startWrite(FOLDER, done.item, done.revision, Fingerprint.of("One.\n".encodeToByteArray()), PublishTarget.COPY)

        store.save(OwnEdit(done.item, TRAVEL, "Two.\n", done.revision))

        assertEquals(WriteState.WRITING, folder.snapshot(FOLDER).items.single().record!!.document!!.state)
        assertNull(folder.snapshot("another-folder").items.single().record)
    }

    private companion object {
        const val FOLDER = "folder-1"
        const val TRAVEL = "instructions/kestrel-instructions.md"
        const val COPY = "instructions/kestrel-instructions.kestrel.md"
        const val OTHER = "instructions/travel.instructions.md"
        const val RENAMED = "instructions/trips.instructions.md"
    }
}
