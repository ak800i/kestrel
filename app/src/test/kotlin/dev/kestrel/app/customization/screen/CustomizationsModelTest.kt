package dev.kestrel.app.customization.screen

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryRefusal
import dev.kestrel.agent.guidance.MemorySpot
import dev.kestrel.agent.guidance.RouteDraft
import dev.kestrel.agent.memory.MemoryDraft
import dev.kestrel.app.agent.MemorySettings
import dev.kestrel.app.conversation.ComposerHandoff
import dev.kestrel.app.customization.LearningSwitch
import dev.kestrel.app.customization.SkillDrafter
import dev.kestrel.app.customization.folder.CustomizationsFolder
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.customization.conversion.LegacyMemory
import dev.kestrel.customization.folder.Choice
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.folder.FolderStatus
import dev.kestrel.customization.folder.FolderTree
import dev.kestrel.customization.folder.GrantCheck
import dev.kestrel.customization.folder.Holding
import dev.kestrel.customization.folder.PickResult
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.learning.SuggestionDesk
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.CustomizationTables
import dev.kestrel.customization.store.Fingerprint
import dev.kestrel.customization.store.FolderFinding
import dev.kestrel.customization.store.FolderStaged
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.StagedFile
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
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
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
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
    private val store = testStore(CustomizationContext.Owner, rows, { now }, { "id${++ids}" })
    private val sharesScope = CoroutineScope(Job())
    private val shares by lazy { ShareCache(temporary.newFolder(ShareCache.FOLDER), { now }, sharesScope, Dispatchers.Unconfined) }
    private val log = RecordingLog()

    // Plan 8D: a context's folder that records what the model asked of it.
    private class RecordingFolder(var status: FolderStatus = FolderStatus.NONE, var choice: Choice = Choice.Refused(GrantCheck.TREE)) : CustomizationsFolder {
        val asked = mutableListOf<String>()
        var bytes = setOf<String>()
        var failDeleteAll = false

        // Whether a status read lets other coroutines run first, as the real folder's read may (plan 8E's final fix round).
        var yields = false

        override suspend fun status(): FolderStatus {
            if (yields) yield()
            return status.also { asked += "status" }
        }

        override suspend fun deletingItems(items: Set<String>, delete: suspend (Map<String, Set<String>>) -> Boolean): Boolean {
            asked += "deleting ${items.joinToString()}"
            return delete(items.associateWith { bytes })
        }

        override suspend fun deletingAll(erase: suspend () -> Boolean): Boolean {
            asked += "deletingAll"
            if (failDeleteAll) throw java.io.IOException("the folder cannot be read")
            return erase()
        }

        override suspend fun choose(pick: PickResult): Choice = choice.also { asked += "choose" }

        override fun changed() {
            asked += "changed"
        }
    }

    private val folder = RecordingFolder()
    private val model by lazy { CustomizationsModel(store, SuggestionDesk(store), SkillDrafter { null }, LearningSwitch(MemorySettings.store()), shares, log, folder, ComposerHandoff()) }
    private val state get() = model.state.value

    @After
    fun cancelShares() = sharesScope.cancel()

    private fun file(path: String, text: String) = StagedFile(path, text.encodeToByteArray())

    private fun read(vararg files: StagedFile, leftOut: List<LeftOut> = emptyList()) = ImportRead(files.toList(), leftOut)

    private suspend fun saved(path: String, text: String, item: String? = null, base: String? = null) =
        store.save(OwnEdit(item, path, text, base)) as ChangeResult.Done

    // Spec 22.3.4: the review lists one group per import, with its name and its count, in the order of the imports, and
    // each import's files in the order that it staged them, also when every import has the same time (plan 8E): the
    // paths' order is the other way round.
    @Test
    fun theReviewListsOneGroupPerImportWithItsNameAndCount() = runTest {
        model.imported(read(file(TRAVEL, A), file(OTHER, B)), "trips.zip")
        model.imported(read(file(ALPHA, C)), "more.zip")

        assertEquals(CustomizationsTab.REVIEW, state.tab)
        assertEquals(listOf("Imported from trips.zip, 2 files", "Imported from more.zip, 1 file"), state.groups.map { it.title })
        assertEquals(listOf(listOf(TRAVEL, OTHER), listOf(ALPHA)), state.groups.map { group -> group.candidates.map { it.path } })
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
        model.save(OwnEdit(null, Layout.CONVERTED_FACTS, B, base = null))
        assertEquals(CustomizationTexts.BAD_PATH, state.message)
        model.save(OwnEdit(null, ALWAYS, "word ".repeat(2_000), base = null))
        assertEquals(CustomizationTexts.DOES_NOT_FIT, state.message)

        assertEquals(OpenPart.NewFile, state.open)
        assertEquals(listOf(TRAVEL), store.view().items.map { it.path })
    }

    // Plan 8E, Task 3's review (I1): a rename that would change a file's kind is refused with its reason, not as a failure.
    @Test
    fun aRenameThatWouldChangeAFilesKindSaysWhy() = runTest {
        val created = saved(TRAVEL, A)

        model.guarded { save(OwnEdit(created.item, "memory/owner.md", "- a = b\n", base = created.revision)) }

        assertEquals(CustomizationTexts.KIND_CHANGED, state.message)
        assertTrue(log.failures.isEmpty())
        assertEquals(listOf(TRAVEL to created.revision), store.view().items.map { it.path to it.approved })
    }

    // Spec 22.3.8: an import that read nothing says why; one that did names its count and every file that it left out.
    @Test
    fun anImportSaysWhatItStagedAndNamesWhatItLeftOut() = runTest {
        model.imported(ImportRead(emptyList(), emptyList(), ImportProblem.NOT_A_ZIP), "x.zip")
        assertEquals("This is no zip file, so Kestrel imported nothing.", state.message)
        model.imported(ImportRead(emptyList(), emptyList(), ImportProblem.UNREADABLE), "x.zip")
        assertEquals("Kestrel could not read what you picked, so it imported nothing.", state.message)

        model.imported(read(file(TRAVEL, A), leftOut = listOf(LeftOut("agents/x/SKILL.md", LeftOutReason.OTHER_DOMAIN))), "pack", cut = true)

        assertEquals(
            "Import 1: 1 file waits for your review. Not imported: agents/x/SKILL.md (Kestrel reads only instructions, memory files and " +
                "skills). Kestrel stopped listing the folder after 1000 files.",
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
        val keeping = testStore(
            CustomizationContext.Owner,
            object : CustomizationRows by rows {
                override suspend fun deleteAll(old: (LegacyMemory) -> Unit): Boolean {
                    rows.deleteAll(old)
                    return false
                }
            },
            { now }, { "id${++ids}" },
        )
        val model = CustomizationsModel(keeping, SuggestionDesk(keeping), SkillDrafter { null }, LearningSwitch(MemorySettings.store()), shares, log, folder, ComposerHandoff())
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
        val failing = testStore(
            CustomizationContext.Owner,
            object : CustomizationRows by rows {
                override suspend fun <T> read(block: (CustomizationTables) -> T): T = throw IllegalStateException("store")
            },
            { now }, { "id${++ids}" },
        )
        val model = CustomizationsModel(failing, SuggestionDesk(failing), SkillDrafter { null }, LearningSwitch(MemorySettings.store()), shares, log, folder, ComposerHandoff())

        model.guarded { refresh() }

        assertEquals(CustomizationTexts.FAILED, model.state.value.message)
        assertEquals(listOf(IllegalStateException::class), log.failures.map { it::class })
    }

    // Fix round after Task 9, F: where the folder picker opens is resolved as every action is: a failure is logged by its
    // classes and said, and the picker opens at Documents; a start that resolves is used as it is.
    @Test
    fun aPickerStartThatFailsIsLoggedAndOpensAtDocuments() = runTest {
        assertEquals("Documents/Kestrel", model.pickerStart { "Documents/Kestrel" })
        assertTrue(log.failures.isEmpty())

        val start = model.pickerStart { throw IllegalStateException("settings") }

        assertEquals("Documents", start)
        assertEquals(CustomizationTexts.FAILED, model.state.value.message)
        assertEquals(listOf(IllegalStateException::class), log.failures.map { it::class })
    }

    // Spec 22.4.2 and 22.4.5: the screen shows the folder's state and which file holds each approved revision.
    @Test
    fun aRefreshReadsTheFoldersStatus() = runTest {
        folder.status = FolderStatus(
            FolderState.READ_ONLY, unreachable = false, holdings = mapOf("i1" to Holding.InFile), notUsed = emptyList(), left = 3, readmeIncomplete = false,
        )

        model.refresh()

        assertEquals(FolderState.READ_ONLY, model.state.value.folder.state)
        assertEquals(Holding.InFile, model.state.value.folder.holdings["i1"])
        assertEquals(3, model.state.value.folder.left)
    }

    // Spec 22.4.5, "Deletion", and 22.3.8: a deletion ignores the folder's bytes for its path, and "Delete all customizations"
    // runs through the folder, after the deletion. That Delete all then ignores every file in the folder is the folder's
    // rule, which FolderSyncTest.deleteAllIgnoresEveryFileThatIsInTheFolderThen checks.
    @Test
    fun aDeletionIgnoresTheFoldersBytesAndDeleteAllRunsThroughTheFolder() = runTest {
        val done = store.save(OwnEdit(null, TRAVEL, "One.\n", null)) as ChangeResult.Done
        folder.bytes = setOf(Fingerprint.of("Two.\n".encodeToByteArray()))
        model.refresh()

        model.delete(done.item, done.revision)
        val staged = store.folder.apply("any", listOf(FolderFinding.Changed(TRAVEL, "Two.\n".encodeToByteArray())), emptyList())
        model.deleteAll()

        assertTrue("deleting ${done.item}" in folder.asked)
        assertEquals(FolderStaged(0, 1), staged)
        assertTrue(folder.asked.indexOf("deletingAll") > folder.asked.indexOf("deleting ${done.item}"))
    }

    // The whole-plan review, I1: Kestrel never renames a file in the folder, so a rename in the editor and an undo across
    // one say, while the context has a folder, to rename or delete the file at the path that the item left, as a deletion
    // says to delete it; without a folder they say nothing.
    @Test
    fun aRenameAndAnUndoAcrossItSayWhatToDoWithTheOldFile() = runTest {
        val done = saved(TRAVEL, A)
        model.refresh()
        model.save(OwnEdit(done.item, OTHER, A, done.revision))
        val renameWithoutFolder = state.message
        folder.status = FolderStatus(FolderState.READY, unreachable = false, holdings = emptyMap(), notUsed = emptyList(), left = 0, readmeIncomplete = false)
        model.refresh()
        suspend fun approved() = store.view().items.single().approved!!

        model.undo(done.item, approved())
        val undoAcrossRename = state.message
        model.dismiss()
        model.save(OwnEdit(done.item, TRAVEL, B, approved()))
        val editInPlace = state.message
        model.undo(done.item, approved())
        val undoInPlace = state.message
        model.save(OwnEdit(done.item, OTHER, A, approved()))

        assertNull(renameWithoutFolder)
        assertEquals(CustomizationTexts.renamePlainCopy(OTHER), undoAcrossRename)
        assertNull(editInPlace)
        assertNull(undoInPlace)
        assertEquals(CustomizationTexts.renamePlainCopy(TRAVEL), state.message)
    }

    // Review I3: a Delete all whose folder fails still clears the shares' cache and the drafts, and reports the failure.
    @Test
    fun aDeleteAllWhoseFolderFailsStillClearsTheSharesAndDrafts() = runTest {
        model.newFile()
        model.edit(DraftKey(null, null), Draft("instructions/x.instructions.md", "Draft.\n"))
        folder.failDeleteAll = true

        model.deleteAll()

        assertTrue(model.state.value.drafts.isEmpty())
        assertEquals(null, model.state.value.share)
        assertEquals(CustomizationTexts.DELETE_ALL_FAILED, model.state.value.message)
    }

    // Spec 22.4.5: an approved change commits in the store first, and then asks for a sync that publishes it; a change that
    // the store refused asks for nothing.
    @Test
    fun anApprovedChangeAsksForASyncAndARefusedOneDoesNot() = runTest {
        val done = store.save(OwnEdit(null, TRAVEL, "One.\n", null)) as ChangeResult.Done
        folder.asked.clear()

        model.save(OwnEdit(done.item, TRAVEL, "Two.\n", done.revision))
        val afterSave = folder.asked.count { it == "changed" }
        model.save(OwnEdit(done.item, TRAVEL, "Three.\n", done.revision))

        assertEquals(1, afterSave)
        assertEquals(1, folder.asked.count { it == "changed" })
    }

    // Spec 22.4.2: a chosen folder is said, a refused one by its check, and a cancelled pick says nothing.
    @Test
    fun aPickedFolderIsSaidByItsResult() = runTest {
        val pick = PickResult("content://t", FolderTree("content://t", "external", "primary:Documents/Kestrel"), read = true, write = false, persistable = true)
        folder.choice = Choice.Refused(GrantCheck.FLAGS)

        model.chooseFolder(pick)
        val refused = model.state.value.message
        model.dismiss()
        model.chooseFolder(null)
        val cancelled = model.state.value.message

        assertEquals("Android lets Kestrel read this folder but not write it.", refused)
        assertNull(cancelled)
    }

    // Spec 22.3.7: the Memory tab adds an entry to a file as the owner's own revision, with no question.
    @Test
    fun theMemoryTabAddsAnEntryAsTheOwnersRevision() = runTest {
        model.addEntry("memory/owner.md", "mom → contact Mama")

        val item = store.view().items.single()
        assertEquals("memory/owner.md", item.path)
        assertEquals(Origin.OwnerEditor, store.itemDetail(item.id)!!.approved!!.origin)
        assertEquals(CustomizationsTab.MEMORY, model.state.value.tab)
        assertTrue("changed" in folder.asked)
    }

    // Task 12's review I1: the tab adds an entry to a memory file by its path, also when its name is no name that the
    // model's add takes, such as memory/Family.md, which the layout accepts.
    @Test
    fun theMemoryTabAddsAnEntryToAFileOfAnyNameThatTheLayoutAccepts() = runTest {
        val family = store.save(OwnEdit(null, FAMILY, "- mom → contact Mama\n", null)) as ChangeResult.Done
        model.refresh()

        model.addEntry(FAMILY, "dad → contact Tata", EntryKey(family.item, family.revision, null))

        assertNull(model.state.value.message)
        assertEquals(listOf(MemoryEntry.Alias("mom", "contact Mama"), MemoryEntry.Alias("dad", "contact Tata")), store.memory().single { it.path == FAMILY }.entries)
    }

    // Spec 22.3.7 and Task 12's review M2: an entry is edited and deleted at its spot, never found by its text or key, so
    // that the note "Home" goes while the alias "home" before it stays; a spot of a revision that moved on is refused.
    @Test
    fun anEntryIsEditedAndDeletedAtItsSpot() = runTest {
        val saved = store.save(OwnEdit(null, OWNER, "- home → Main Street 1\n- Home\n- gate = blue\n", null)) as ChangeResult.Done
        model.refresh()

        model.removeEntry(MemorySpot(OWNER, 1, saved.revision))
        val deleted = model.state.value.message
        val now = store.view().items.single().approved!!
        model.changeEntry(MemorySpot(OWNER, 1, now), "gate = red")
        model.changeEntry(MemorySpot(OWNER, 0, saved.revision), "home → Fixture Street 2")

        assertNull(deleted)
        assertEquals(listOf(MemoryEntry.Alias("home", "Main Street 1"), MemoryEntry.Fact("gate", "red")), store.memory().single().entries)
        assertEquals(CustomizationTexts.CHANGED, model.state.value.message)
    }

    // Kestrel's code refuses what a memory file must never hold, also from the owner's editor, and the screen says why.
    @Test
    fun anEntryThatKestrelsCodeRefusesIsNotWrittenAndTheScreenSaysWhy() = runTest {
        model.addEntry(OWNER, "card = 4111 1111 1111 1111")

        assertTrue(store.view().items.isEmpty())
        assertEquals(CustomizationTexts.memoryRefused(MemoryRefusal.SECRET), model.state.value.message)
    }

    // Spec 22.3.5: the tab shows which entries a key earlier in the store's order shadows.
    @Test
    fun theTabKnowsTheShadowedEntries() = runTest {
        store.save(OwnEdit(null, "memory/alpha.md", "- home → Main Street 1\n", null))
        store.save(OwnEdit(null, "memory/zeta.md", "- Home → Fixture Street 2\n", null))

        model.refresh()

        assertEquals(setOf("memory/zeta.md" to 0), model.state.value.shadowed)
    }

    // Spec 22.8.1: the Review tab's suggestions: Accept adds the route, Reject removes it, both read the list again.
    @Test
    fun aSuggestionIsAcceptedOrRejectedFromTheReviewTab() = runTest {
        val desk = SuggestionDesk(store)
        val draft = RouteDraft("org.telegram.messenger", "Telegram", "tap \"Chats\"", null, null)
        desk.proposeRoutes(listOf(draft))
        val first = desk.proposeRoutes(listOf(draft)).single()
        model.refresh()
        assertEquals(listOf(first.id), model.state.value.suggestions.map { it.id })

        model.accept(first.id)

        assertTrue(model.state.value.suggestions.isEmpty())
        assertEquals(listOf("instructions/apps/org.telegram.messenger.instructions.md"), store.view().items.map { it.path })
    }

    // Spec 22.8.1 and Task 12's review M3: Reject reads the list again, writes nothing, and the same route proposed twice
    // more is never suggested again.
    @Test
    fun aRejectedSuggestionWritesNothingAndIsNeverSuggestedAgain() = runTest {
        val desk = SuggestionDesk(store)
        val draft = RouteDraft("org.telegram.messenger", "Telegram", "tap \"Chats\"", null, null)
        desk.proposeRoutes(listOf(draft))
        val first = desk.proposeRoutes(listOf(draft)).single()
        model.refresh()
        assertEquals(listOf(first.id), model.state.value.suggestions.map { it.id })
        folder.asked.clear()

        model.reject(first.id)

        assertTrue(model.state.value.suggestions.isEmpty())
        assertTrue(store.view().items.isEmpty())
        assertFalse("changed" in folder.asked)
        assertTrue("status" in folder.asked)
        desk.proposeRoutes(listOf(draft))
        assertTrue(desk.proposeRoutes(listOf(draft)).isEmpty())
        assertTrue(desk.pending().isEmpty())
    }

    // Spec 22.8.1: Edit opens Kestrel's editor with the app's file and the line, unsaved.
    @Test
    fun editOpensTheEditorWithTheLine() = runTest {
        val desk = SuggestionDesk(store)
        val draft = RouteDraft("org.telegram.messenger", "Telegram", "tap \"Chats\"", null, null)
        desk.proposeRoutes(listOf(draft))
        val id = desk.proposeRoutes(listOf(draft)).single().id

        model.editSuggestion(id)

        val state = model.state.value
        assertEquals(OpenPart.NewFile, state.open)
        assertTrue(state.drafts.getValue(DraftKey(null, null)).text.endsWith("- tap \"Chats\"\n"))
        assertTrue(store.view().items.isEmpty())
    }

    // Task 12's review I2: a suggestion's new app file saved from the editor is private, as its Accept would make it, so
    // that the owner's route notes never become a plain file in the folder without his publication.
    @Test
    fun aSuggestionsNewFileSavedFromTheEditorIsPrivate() = runTest {
        val id = suggested("tap \"Chats\"")
        model.editSuggestion(id)
        val draft = state.drafts.getValue(DraftKey.NEW)

        model.save(OwnEdit(null, draft.path, draft.text, null))

        val item = store.view().items.single()
        assertEquals(TELEGRAM_FILE, item.path)
        assertTrue(item.private)
        assertTrue(store.itemDetail(item.id)!!.approved!!.private)
        assertTrue(ZipExport.plan(store.approvedFiles()).included.isEmpty())
    }

    // Task 12's review M1: a suggestion's line joins the unsaved text of its file, never replacing it.
    @Test
    fun aSuggestionsLineJoinsTheUnsavedTextOfItsFile() = runTest {
        val first = suggested("tap \"Chats\"")
        val second = suggested("tap \"Calls\"")
        model.editSuggestion(first)
        val typed = state.drafts.getValue(DraftKey.NEW).let { it.copy(text = it.text + "My own words.\n") }
        model.edit(DraftKey.NEW, typed)

        model.editSuggestion(second)

        val joined = state.drafts.getValue(DraftKey.NEW)
        assertTrue("My own words." in joined.text)
        assertTrue("- tap \"Chats\"" in joined.text)
        assertTrue("- tap \"Calls\"" in joined.text)
        assertEquals(Privacy.PRIVATE, joined.privacy)
        assertTrue(state.suggestions.isEmpty())
    }

    // Task 12's review M1: while the new file's editor holds another file's unsaved text, a suggestion for an app without
    // a file waits, and a new memory file opens that text instead of replacing it; nothing typed is lost.
    @Test
    fun theNewFilesUnsavedTextIsNeverReplaced() = runTest {
        val id = suggested("tap \"Chats\"")
        model.newFile()
        val typed = Draft("instructions/x.instructions.md", "Mine.\n")
        model.edit(DraftKey.NEW, typed)
        model.draftEntry(EntryKey(null, null, null), "family")

        model.editSuggestion(id)
        val waits = state.message
        model.newMemoryFile("family")

        assertEquals(CustomizationTexts.SUGGESTION_WAITS, waits)
        assertEquals(listOf(id), state.suggestions.map { it.id })
        assertEquals(typed, state.drafts.getValue(DraftKey.NEW))
        assertEquals(OpenPart.NewFile, state.open)
        assertEquals(CustomizationTexts.UNSAVED_NEW_FILE, state.message)
        assertEquals("family", state.entryDrafts[EntryKey(null, null, null)])
    }

    // Task 12's review M1: an existing file's unsaved edit keeps what the owner typed, and the line joins it.
    @Test
    fun aSuggestionForAnExistingFileJoinsItsUnsavedEdit() = runTest {
        val file = saved(TELEGRAM_FILE, "---\napplyTo: 'app:org.telegram.messenger'\n---\nUse Saved Messages.\n")
        val id = suggested("tap \"Chats\"")
        val key = DraftKey(file.item, file.revision)
        model.edit(key, Draft(TELEGRAM_FILE, "---\napplyTo: 'app:org.telegram.messenger'\n---\nTyped, not saved.\n"))

        model.editSuggestion(id)

        val draft = state.drafts.getValue(key)
        assertTrue("Typed, not saved." in draft.text)
        assertTrue("- tap \"Chats\"" in draft.text)
        assertEquals(Privacy.INHERIT, draft.privacy)
    }

    // Plan 8E's final fix round (Q1): two quick "Edit" taps on suggestions for two apps without a file take one into the new
    // file's editor and leave the other waiting; one app's line never joins the other app's draft, also when the first
    // edit's refresh lets the second one run.
    @Test
    fun twoQuickEditsOfSuggestionsForTwoNewFilesNeverMixTheirLines() = runTest {
        val telegram = suggested("tap \"Chats\"")
        val viber = suggested("tap \"Calls\"", "com.viber.voip")
        folder.yields = true

        listOf(telegram, viber).map { launch { model.editSuggestion(it) } }.joinAll()

        val draft = state.drafts.getValue(DraftKey.NEW)
        assertEquals(TELEGRAM_FILE, draft.path)
        assertTrue("- tap \"Chats\"" in draft.text)
        assertTrue("Calls" !in draft.text)
        assertEquals(CustomizationTexts.SUGGESTION_WAITS, state.message)
        assertEquals(listOf(viber), state.suggestions.map { it.id })
    }

    // A route's second proposal, which waits as a suggestion; its id.
    private suspend fun suggested(path: String, packageName: String = "org.telegram.messenger"): String {
        val desk = SuggestionDesk(store)
        val draft = RouteDraft(packageName, packageName, path, null, null)
        desk.proposeRoutes(listOf(draft))
        return desk.proposeRoutes(listOf(draft)).single().id.also { model.refresh() }
    }

    // A memory entry's suggestion of [line] (plan 8H), which waits at once; its id.
    private suspend fun remembered(line: String): String =
        SuggestionDesk(store).proposeMemory(listOf(MemoryDraft(line))).single().id.also { model.refresh() }

    // 14. Plan 8H: Edit on a memory entry's suggestion opens the Memory tab's new entry of memory/owner.md with the line, and
    // the suggestion leaves the list; the owner's save of it is his own entry.
    @Test
    fun editOfAMemorySuggestionOpensTheMemoryTabsNewEntryWithTheLine() = runTest {
        val file = store.save(OwnEdit(null, OWNER, "- gym = Tuesday\n", null)) as ChangeResult.Done
        val id = remembered("Ana → contact Ana Petrović")
        model.select(CustomizationsTab.REVIEW)

        model.editSuggestion(id)

        val key = EntryKey(file.item, file.revision, null)
        assertEquals(CustomizationsTab.MEMORY, state.tab)
        assertNull(state.open)
        assertEquals("Ana → contact Ana Petrović", state.entryDrafts[key])
        assertTrue(state.suggestions.isEmpty())

        model.addEntry(OWNER, state.entryDrafts.getValue(key), key)

        assertEquals("- gym = Tuesday\n- Ana → contact Ana Petrović\n", store.itemDetail(file.item)!!.text)
        assertEquals(Origin.OwnerEditor, store.itemDetail(file.item)!!.approved!!.origin)
        assertNull(state.entryDrafts[key])
    }

    // 15. Plan 8H: without memory/owner.md, Edit opens the new file's editor on it with the line, and its save makes it private,
    // as Accept would.
    @Test
    fun aMemorySuggestionsNewOwnerFileSavedFromTheEditorIsPrivate() = runTest {
        val id = remembered("Ana → contact Ana Petrović")

        model.editSuggestion(id)
        val draft = state.drafts.getValue(DraftKey.NEW)
        assertEquals(OpenPart.NewFile, state.open)
        assertEquals(CustomizationsTab.MEMORY, state.tab)
        assertEquals(Draft(OWNER, "- Ana → contact Ana Petrović\n", Privacy.PRIVATE), draft)

        model.save(OwnEdit(null, draft.path, draft.text, null))

        val item = store.view().items.single()
        assertEquals(OWNER, item.path)
        assertTrue(item.private)
        assertTrue(state.suggestions.isEmpty())
    }

    // 16. Plan 8H: while the new file's editor holds another file's unsaved text, Edit on a memory entry's suggestion leaves
    // that text, the suggestion waits, and the screen says so.
    @Test
    fun aMemorySuggestionWaitsWhileTheNewFilesEditorHoldsAnotherFile() = runTest {
        val id = remembered("Ana → contact Ana Petrović")
        model.newFile()
        val typed = Draft("instructions/x.instructions.md", "Mine.\n")
        model.edit(DraftKey.NEW, typed)

        model.editSuggestion(id)

        assertEquals(CustomizationTexts.SUGGESTION_WAITS, state.message)
        assertEquals(listOf(id), state.suggestions.map { it.id })
        assertEquals(typed, state.drafts.getValue(DraftKey.NEW))
        assertEquals(OpenPart.NewFile, state.open)
        assertTrue(store.view().items.isEmpty())
    }

    // Review round 2: the Memory tab's unsaved text has one home, the model, keyed to its target: a refused save keeps it,
    // a done save drops it, a draft whose item changed goes, and the key prints no text.
    @Test
    fun anEntrysDraftIsTheModelsKeyedToItsTarget() = runTest {
        val saved = store.save(OwnEdit(null, OWNER, "- gate = blue\n", null)) as ChangeResult.Done
        model.refresh()
        val key = EntryKey(saved.item, saved.revision, 0)
        val spot = MemorySpot(OWNER, 0, saved.revision)

        model.draftEntry(key, "card = 4111 1111 1111 1111")
        model.changeEntry(spot, "card = 4111 1111 1111 1111", key)
        assertEquals("card = 4111 1111 1111 1111", model.state.value.entryDrafts[key])
        model.changeEntry(spot, "gate = red", key)
        assertNull(model.state.value.entryDrafts[key])
        model.draftEntry(EntryKey(saved.item, saved.revision, null), "mom → contact Mama")
        model.refresh()

        assertTrue(model.state.value.entryDrafts.isEmpty())
        assertEquals("EntryKey(new=false, index=0)", key.toString())
    }

    // Spec 22.3.7 (plan 8F, Task 7): the Instructions tab lists the instructions files alone, and a reference from the
    // transcript to a skill's file opens that file on the Skills tab, so that Back returns to the skills.
    @Test
    fun theInstructionsTabListsNoSkillAndASkillsReferenceOpensTheSkillsTab() = runTest {
        saved(TRAVEL, A)
        val skill = saved("skills/photos/SKILL.md", "---\nname: photos\ndescription: Photos.\n---\nSteps.\n")
        saved("skills/photos/references/a.md", "A.\n")
        model.refresh()
        assertEquals(listOf(TRAVEL), state.instructions.map { it.path })

        model.openReference("skills/photos/SKILL.md", skill.revision)

        assertEquals(CustomizationsTab.SKILLS, state.tab)
        assertEquals(skill.item, (state.open as OpenPart.Item).summary.id)
        model.close()
        assertEquals(CustomizationsTab.SKILLS, state.tab)
    }

    private companion object {
        const val ALWAYS = "instructions/kestrel-instructions.md"
        const val TRAVEL = "instructions/travel.instructions.md"
        const val OTHER = "instructions/other.instructions.md"
        const val THIRD = "instructions/third.instructions.md"
        const val ALPHA = "instructions/alpha.instructions.md"
        const val A = "---\ndescription: a\n---\nA\n"
        const val B = "---\ndescription: a\n---\nB\n"
        const val C = "---\ndescription: a\n---\nC\n"
        const val D = "---\ndescription: a\n---\nD\n"
        const val SECRET = "---\ndescription: b\n---\nSend [OTP_1] to Ana.\n"
        const val OWNER = "memory/owner.md"
        const val FAMILY = "memory/Family.md"
        const val TELEGRAM_FILE = "instructions/apps/org.telegram.messenger.instructions.md"
    }
}
