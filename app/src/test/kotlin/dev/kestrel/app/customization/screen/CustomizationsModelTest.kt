package dev.kestrel.app.customization.screen

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.CustomizationTables
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.StagedFile
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.transfer.ExportPlan
import dev.kestrel.customization.transfer.ImportProblem
import dev.kestrel.customization.transfer.ImportRead
import dev.kestrel.customization.transfer.LeftOut
import dev.kestrel.customization.transfer.LeftOutReason
import dev.kestrel.customization.transfer.ZipExport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

/** The Customizations screen's rules (spec 22.3.4, 22.3.7 and 22.3.8; plan 8C), on a store in memory. */
class CustomizationsModelTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private class RecordingLog : CustomizationsLog {
        val failures = mutableListOf<Throwable>()
        val notes = mutableListOf<CustomizationNote>()

        override fun failure(error: Throwable) {
            failures += error
        }

        override fun note(note: CustomizationNote) {
            notes += note
        }
    }

    private var now = 1_000L
    private var ids = 0
    private val rows = MemoryRows()
    private val store = CustomizationStore(CustomizationContext.Owner, rows, { now++ }, { "id${++ids}" })
    private val sharesScope = CoroutineScope(Job())
    private val shares by lazy { ShareCache(temporary.newFolder(ShareCache.FOLDER), { now }, sharesScope, Dispatchers.Unconfined) }
    private val log = RecordingLog()
    private val model by lazy { CustomizationsModel(store, shares, log) }
    private val state get() = model.state.value

    @After
    fun cancelShares() = sharesScope.cancel()

    private fun file(path: String, text: String) = StagedFile(path, text.encodeToByteArray())

    private fun read(vararg files: StagedFile, leftOut: List<LeftOut> = emptyList()) = ImportRead(files.toList(), leftOut)

    private suspend fun saved(path: String, text: String, item: String? = null, base: String? = null) =
        store.save(OwnEdit(item, path, text, base)) as ChangeResult.Done

    // Spec 22.3.4: the review lists one group per import, with its name and its count, in the order of the imports.
    @Test
    fun theReviewListsOneGroupPerImportWithItsNameAndCount() = runTest {
        model.imported(read(file(TRAVEL, A), file(OTHER, B)), "trips.zip")
        model.imported(read(file(THIRD, C)), "more.zip")

        assertEquals(CustomizationsTab.REVIEW, state.tab)
        assertEquals(listOf("Imported from trips.zip, 2 files", "Imported from more.zip, 1 file"), state.groups.map { it.title })
        assertEquals(listOf(TRAVEL, OTHER), state.groups.first().candidates.map { it.path })
    }

    // Spec 22.3.4: "Approve" binds to what the screen showed; a base that changed meanwhile changes nothing, and the
    // candidate is shown again against the new base.
    @Test
    fun approvingACandidateWhoseBaseChangedMeanwhileChangesNothingAndShowsItAgain() = runTest {
        val first = saved(TRAVEL, A)
        model.imported(read(file(TRAVEL, B)), "b.zip")
        model.openCandidate(state.groups.single().candidates.single().id)
        val shown = (state.open as OpenPart.Candidate).review.ref
        assertEquals(first.revision, shown.base)
        val meanwhile = saved(TRAVEL, C, first.item, first.revision)

        model.approve(shown)

        assertEquals(CustomizationTexts.CHANGED, state.message)
        assertEquals(meanwhile.revision, store.view().items.single().approved)
        val again = (state.open as OpenPart.Candidate).review
        assertEquals(meanwhile.revision, again.ref.base)
        assertTrue(again.baseOutdated)
    }

    // Spec 22.2.1 item 2 (plan 8C): a reference from the transcript opens its file, also after a rename, says when the file
    // changed after the command used it, and says when it is gone.
    @Test
    fun aReferenceOpensItsFileAndSaysWhenItChangedOrWent() = runTest {
        val first = saved(TRAVEL, A)

        model.openReference(TRAVEL, first.revision)
        assertEquals(first.item, (state.open as OpenPart.Item).summary.id)
        assertNull(state.message)

        val second = saved(TRAVEL, B, first.item, first.revision)
        model.openReference(TRAVEL, first.revision)
        assertEquals(second.revision, (state.open as OpenPart.Item).summary.approved)
        assertEquals(CustomizationTexts.REFERENCE_CHANGED, state.message)

        val renamed = saved(THIRD, C, first.item, second.revision)
        model.openReference(TRAVEL, first.revision)
        assertEquals(renamed.revision, (state.open as OpenPart.Item).summary.approved)
        assertEquals(THIRD, (state.open as OpenPart.Item).summary.path)

        // A revision that the store let go is found by its path.
        model.openReference(THIRD, "r-gone")
        assertEquals(renamed.item, (state.open as OpenPart.Item).summary.id)
        assertEquals(CustomizationTexts.REFERENCE_CHANGED, state.message)

        model.openReference(OTHER, "r9")
        assertNull(state.open)
        assertEquals(CustomizationTexts.REFERENCE_GONE, state.message)
    }

    // Spec 22.3.4: "Approve all" approves, each by its own compare and set, what the list showed; a candidate whose base
    // changed needs its own review.
    @Test
    fun approveAllApprovesWhatTheListShowedAndLeavesACandidateWithANewBase() = runTest {
        val first = saved(TRAVEL, A)
        model.imported(read(file(TRAVEL, B), file(OTHER, C)), "two.zip")
        val group = state.groups.single()
        saved(TRAVEL, D, first.item, first.revision)

        model.approveAll(group)

        assertEquals(listOf(OTHER, TRAVEL), store.view().items.map { it.path }.sorted())
        assertEquals(listOf(TRAVEL), store.view().pending.map { it.path })
        assertEquals("Approved 1 file. 1 file changed or no longer fits; review it on its own.", state.message)
    }

    // Spec 22.3.4: "Ignore this version" keeps those bytes from coming back; "Drop this import" drops only its candidates.
    @Test
    fun ignoreKeepsAVersionOutAndDropImportDropsOnlyItsCandidates() = runTest {
        model.imported(read(file(TRAVEL, A)), "one.zip")
        model.imported(read(file(OTHER, B)), "two.zip")
        assertEquals(2, state.groups.size)
        model.openCandidate(state.groups.first().candidates.single().id)

        model.ignore((state.open as OpenPart.Candidate).review.ref)
        model.dropImport(state.groups.single())

        assertNull(state.open)
        assertTrue(store.view().pending.isEmpty())
        assertTrue(store.view().items.isEmpty())
        model.imported(read(file(TRAVEL, A), file(OTHER, B)), "again.zip")
        assertEquals(listOf(OTHER), state.groups.single().candidates.map { it.path })
    }

    // Spec 22.3.4: the owner's edits are approved at once against the revision that the editor showed; "Undo" and
    // "Delete" check it too.
    @Test
    fun theEditorSavesUndoesAndDeletesAgainstWhatItShowed() = runTest {
        model.newFile()
        model.save(OwnEdit(null, TRAVEL, A, base = null))
        val created = (state.open as OpenPart.Item).summary
        val first = created.approved!!
        model.save(OwnEdit(created.id, TRAVEL, B, base = first))
        val edited = (state.open as OpenPart.Item).summary
        assertTrue(edited.canUndo)

        model.save(OwnEdit(edited.id, TRAVEL, C, base = first))
        assertEquals(CustomizationTexts.CHANGED, state.message)
        model.undo(edited.id, edited.approved!!)
        assertEquals(first, store.view().items.single().approved)
        model.delete(edited.id, edited.approved)
        assertEquals(CustomizationTexts.CHANGED, state.message)
        model.delete(edited.id, first)

        assertTrue(store.view().items.isEmpty())
        assertNull(state.open)
    }

    // A new file at a taken path, outside the instructions' layout, or always on beyond its budget is refused with its reason.
    @Test
    fun aNewFileThatTheStoreRefusesStaysInTheEditorWithItsReason() = runTest {
        saved(TRAVEL, A)
        model.newFile()

        model.save(OwnEdit(null, TRAVEL, B, base = null))
        assertEquals(CustomizationTexts.PATH_TAKEN, state.message)
        model.save(OwnEdit(null, "memory/owner.md", B, base = null))
        assertEquals(CustomizationTexts.BAD_PATH, state.message)
        model.save(OwnEdit(null, ALWAYS, "word ".repeat(2_000), base = null))
        assertEquals(CustomizationTexts.DOES_NOT_FIT, state.message)

        assertEquals(OpenPart.NewFile, state.open)
        assertEquals(listOf(TRAVEL), store.view().items.map { it.path })
    }

    // Spec 22.3.8: an import that read nothing says why; one that did names its count and every file that it left out.
    @Test
    fun anImportSaysWhatItStagedAndNamesWhatItLeftOut() = runTest {
        model.imported(ImportRead(emptyList(), emptyList(), ImportProblem.NOT_A_ZIP), "x.zip")
        assertEquals("This is no zip file, so Kestrel imported nothing.", state.message)
        model.imported(ImportRead(emptyList(), emptyList(), ImportProblem.UNREADABLE), "x.zip")
        assertEquals("Kestrel could not read what you picked, so it imported nothing.", state.message)

        model.imported(read(file(TRAVEL, A), leftOut = listOf(LeftOut("memory/owner.md", LeftOutReason.OTHER_DOMAIN))), "pack", cut = true)

        assertEquals(
            "Import 1: 1 file waits for your review. Not imported: memory/owner.md (Kestrel reads only instructions files in " +
                "this version). Kestrel stopped listing the folder after 1000 files.",
            state.message,
        )
        assertEquals(listOf(TRAVEL), store.view().pending.map { it.path })
    }

    // Spec 22.3.8: an export holds only what the write gate passes and names the rest; a failed write says so.
    @Test
    fun anExportHoldsOnlyWhatTheGatePassesAndNamesTheRest() = runTest {
        saved(TRAVEL, A)
        saved(OTHER, SECRET)
        var written: ExportPlan? = null

        model.export { plan -> written = plan; true }

        assertEquals(listOf(TRAVEL), written!!.included.map { it.path })
        assertEquals(listOf(OTHER), written.leftOut.map { it.path })
        assertEquals("Exported 1 file. Left out, because Kestrel keeps them only in its encrypted store: $OTHER.", state.message)
        model.export { false }
        assertEquals(CustomizationTexts.EXPORT_FAILED, state.message)
    }

    // Spec 22.3.8: a share holds one file when the gate passes it, in a zip named after it; a private file has nothing to share.
    @Test
    fun aShareSendsOnlyAFileThatTheGatePasses() = runTest {
        val plain = saved(TRAVEL, A)
        val secret = saved(OTHER, SECRET)
        val zips = mutableListOf<File>()

        model.share(secret.item) { zip -> zips += zip; "address" }
        assertEquals(emptyList<File>(), zips)
        assertEquals(CustomizationTexts.NOTHING_TO_SHARE, state.message)
        assertNull(state.share)
        model.share(plain.item) { zip -> zips += zip; "address" }

        val zip = zips.single()
        assertTrue(zip.name.startsWith("travel-"))
        val names = ZipInputStream(zip.inputStream()).use { input -> generateSequence { input.nextEntry }.map { it.name }.toList() }
        assertEquals(listOf(TRAVEL), names)
        assertEquals(zip, (state.share as PendingShare.Ready).file)
    }

    // Spec 22.3.8: one share waits at a time, so a second tap before its sheet returns makes no second zip, whose sheet
    // the first one's return would leave without its file; the sheet opens once, and its return ends the share.
    @Test
    fun aShareWaitsAloneUntilItsSheetReturns() = runTest {
        val plain = saved(TRAVEL, A)
        val zips = mutableListOf<File>()
        model.share(plain.item) { zip -> zips += zip; "address-${zips.size}" }

        model.share(plain.item) { zip -> zips += zip; "address-${zips.size}" }

        assertEquals(1, zips.size)
        assertEquals("address-1", model.openShare())
        assertTrue(state.share is PendingShare.Open)
        assertNull(model.openShare())
        model.share(plain.item) { zip -> zips += zip; "again" }
        assertEquals(1, zips.size)

        model.shareReturned()

        assertNull(state.share)
        assertFalse(zips.single().exists())
        model.share(plain.item) { zip -> zips += zip; "address-${zips.size}" }
        assertEquals(2, zips.size)
        assertTrue(zips.last().exists())
    }

    // Spec 22.3.8: a share whose zip went before the screen opened its sheet, as after its hour while the screen was away,
    // offers nothing: it ends, and the screen says that the share failed.
    @Test
    fun aShareWhoseZipWentBeforeItsSheetOpenedEndsAndSaysSo() = runTest {
        val plain = saved(TRAVEL, A)
        var zip: File? = null
        model.share(plain.item) { file -> zip = file; "address" }
        assertTrue(zip!!.exists())
        shares.clear()

        assertNull(model.openShare())

        assertNull(state.share)
        assertEquals(CustomizationTexts.SHARE_FAILED, state.message)
    }

    // A zip that gets no address leaves nothing behind, and the share ends.
    @Test
    fun aShareWhoseZipGetsNoAddressDeletesItAndEnds() = runTest {
        val plain = saved(TRAVEL, A)
        var zip: File? = null

        model.share(plain.item) { file -> zip = file; null }

        assertFalse(zip!!.exists())
        assertNull(state.share)
        assertEquals(CustomizationTexts.SHARE_FAILED, state.message)
    }

    // Spec 22.3.8: "Delete all customizations" empties both tabs.
    @Test
    fun deleteAllEmptiesBothTabs() = runTest {
        saved(TRAVEL, A)
        model.imported(read(file(OTHER, B)), "one.zip")
        assertEquals(1, state.view!!.items.size)
        assertEquals(1, state.groups.size)

        model.deleteAll()

        assertTrue(state.view!!.items.isEmpty())
        assertTrue(state.groups.isEmpty())
        assertEquals(CustomizationTexts.DELETED_ALL, state.message)
        assertTrue(log.notes.isEmpty())
    }

    // Spec 22.3.8: the share's zips that wait in the cache are plain copies, so they go with the customizations; a key that
    // could not be erased is noted in the activity log, as "Delete history" notes it (design 9.7 of sub-project 7).
    @Test
    fun deleteAllDeletesTheWaitingSharesAndNotesAKeptKey() = runTest {
        val keeping = CustomizationStore(CustomizationContext.Owner, object : CustomizationRows by rows {
            override suspend fun deleteAll(): Boolean {
                rows.deleteAll()
                return false
            }
        }, { now++ }, { "id${++ids}" })
        val model = CustomizationsModel(keeping, shares, log)
        val plain = saved(TRAVEL, A)
        val waiting = shares.write(ZipExport.plan(listOf(store.approvedFile(plain.item)!!)), "travel")
        assertTrue(waiting.exists())

        model.deleteAll()

        assertFalse(waiting.exists())
        assertTrue(store.view().items.isEmpty())
        assertEquals(CustomizationTexts.DELETED_ALL, model.state.value.message)
        assertEquals(listOf(CustomizationNote.KEY_NOT_ERASED), log.notes)
    }

    // An edit stays with its file while the owner goes back to the list, and comes back when the file opens again, until
    // it is saved; an edit of a revision that is no longer approved goes, as the editor would show the new one.
    @Test
    fun anEditStaysWhileItsFileIsClosedUntilItIsSaved() = runTest {
        val first = saved(TRAVEL, A)
        model.openItem(first.item)
        val key = DraftKey(first.item, first.revision)

        model.edit(key, Draft(TRAVEL, B))
        model.close()
        model.openItem(first.item)

        assertEquals(Draft(TRAVEL, B), state.drafts[key])
        model.save(OwnEdit(first.item, TRAVEL, B, first.revision))
        assertTrue(state.drafts.isEmpty())
        val second = (state.open as OpenPart.Item).summary
        model.edit(DraftKey(second.id, second.approved), Draft(TRAVEL, C))
        saved(TRAVEL, D, second.id, second.approved)
        model.refresh()
        assertTrue(state.drafts.isEmpty())
    }

    // Every failure that the screen meets is logged by its classes and said, never lost.
    @Test
    fun aFailureIsLoggedAndSaid() = runTest {
        val failing = CustomizationStore(CustomizationContext.Owner, object : CustomizationRows by rows {
            override suspend fun <T> read(block: (CustomizationTables) -> T): T = throw IllegalStateException("store")
        }, { now++ }, { "id${++ids}" })
        val model = CustomizationsModel(failing, shares, log)

        model.guarded { refresh() }

        assertEquals(CustomizationTexts.FAILED, model.state.value.message)
        assertEquals(listOf(IllegalStateException::class), log.failures.map { it::class })
    }

    private companion object {
        const val ALWAYS = "instructions/kestrel-instructions.md"
        const val TRAVEL = "instructions/travel.instructions.md"
        const val OTHER = "instructions/other.instructions.md"
        const val THIRD = "instructions/third.instructions.md"
        const val A = "---\ndescription: a\n---\nA\n"
        const val B = "---\ndescription: a\n---\nB\n"
        const val C = "---\ndescription: a\n---\nC\n"
        const val D = "---\ndescription: a\n---\nD\n"
        const val SECRET = "---\ndescription: b\n---\nSend [OTP_1] to Ana.\n"
    }
}
