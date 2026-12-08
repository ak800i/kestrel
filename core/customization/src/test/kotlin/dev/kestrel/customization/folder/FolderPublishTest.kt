package dev.kestrel.customization.folder

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.store.CandidateKind
import dev.kestrel.customization.store.CandidateSummary
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Fingerprint
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.PublishResult
import dev.kestrel.customization.store.WriteState
import dev.kestrel.customization.testing.MemoryFolder
import dev.kestrel.customization.testing.MemoryFolderSettings
import dev.kestrel.customization.testing.MemoryGrants
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Publishing without writing over a file (main spec 22.4.5; plan 8D), through the sync's own order. */
class FolderPublishTest {
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, MemoryRows(), { 1_000L }, { "id${++ids}" })
    private val folder = MemoryFolder()
    private val settings = MemoryFolderSettings(FolderSetting(RECORD))
    private val sync = FolderSync(store, settings, MemoryGrants(PersistedGrant(RECORD.tree.uri, read = true, write = true)), { folder }, { 0L })

    private suspend fun item(path: String, text: String) = store.save(OwnEdit(null, path, text, null)) as ChangeResult.Done

    private suspend fun record(item: String) = store.folder.snapshot(RECORD.id).item(item)!!.record

    private fun onDemand(name: String, body: String) = "---\ndescription: $name\n---\n$body\n"

    // Spec 22.4.5: an item without a file gets a new document at its path, written and read back, and is then in sync.
    @Test
    fun anItemWithoutAFileGetsANewDocumentAtItsPath() = runTest {
        val text = onDemand("a", "One.")
        val done = item(A, text)

        val report = sync.sync()
        val second = sync.sync()

        assertEquals(text, folder.text(A))
        assertEquals(2, report.written)
        assertEquals(0, second.written)
        assertNull(record(done.item)!!.document)
        assertEquals(listOf(Fingerprint.of(text.encodeToByteArray())), record(done.item)!!.published)
        assertTrue(Layout.README in folder.paths())
    }

    // Spec 22.4.5: a new revision of an item that has a file goes into a copy beside it; the file stays as it was, and the
    // name that the provider gave a taken name is recorded.
    @Test
    fun aNewRevisionGoesIntoACopyBesideTheFileUnderTheNameThatTheProviderGave() = runTest {
        val first = item(A, onDemand("a", "One."))
        sync.sync()
        folder.put(COPY, "the owner's own file at the copy's name")
        store.save(OwnEdit(first.item, A, onDemand("a", "Two."), first.revision))

        sync.sync()

        val document = record(first.item)!!.document!!
        assertEquals(onDemand("a", "One."), folder.text(A))
        assertEquals("instructions/a.instructions.kestrel (1).md", document.name)
        assertEquals(onDemand("a", "Two."), folder.text(document.name!!))
        assertEquals(WriteState.WRITTEN, document.state)
        assertEquals("the owner's own file at the copy's name", folder.text(COPY))
    }

    // Spec 22.4.5 (Task 5's review, I1): a copy goes only beside a file that holds another version, so a file in sync that
    // the scan cannot read gets none; it waits for a scan that reads it.
    @Test
    fun aFileInSyncThatCannotBeReadGetsNoCopy() = runTest {
        item(A, onDemand("a", "One."))
        sync.sync()
        sync.sync()
        folder.unreadable += A

        val report = sync.sync()

        assertEquals(0, report.written)
        assertEquals(listOf(Layout.README, A).sorted(), folder.paths().sorted())
    }

    // Spec 22.4.4 and D38 (Task 6's re-check): Kestrel's README is written once and never written over or deleted. One whose
    // write failed stays as it is, and the screen asks the owner to delete it; then the next sync writes it whole.
    @Test
    fun anIncompleteReadmeIsKeptAndWrittenAgainOnlyAfterTheOwnerDeletesIt() = runTest {
        folder.failWrite = true

        val first = sync.sync()
        folder.failWrite = false
        val second = sync.sync()
        val kept = folder.text(Layout.README)
        val notice = sync.status().readmeIncomplete
        folder.delete(Layout.README)
        sync.sync()

        assertEquals(1 to 0, first.failed to second.written)
        assertEquals("" to true, kept to notice)
        assertEquals(FolderReadme.TEXT, folder.text(Layout.README))
        assertFalse(sync.status().readmeIncomplete)
        assertNull(settings.value.readme)
    }

    // Task 6's re-check: a README that holds a part of Kestrel's text is Kestrel's incomplete one; bytes that are no part of
    // it are the owner's README, which Kestrel keeps, with no notice of its own.
    @Test
    fun aReadmeThatHoldsOtherBytesIsTheOwnersAndNoNoticeShows() = runTest {
        folder.cutWrite = true
        sync.sync()
        folder.cutWrite = false
        val cut = sync.status().readmeIncomplete
        folder.delete(Layout.README)
        folder.onRead = { path -> if (path == Layout.README) folder.put(Layout.README, "The owner's own README.") }

        sync.sync()
        folder.onRead = {}
        sync.sync()

        assertTrue(cut)
        assertEquals("The owner's own README.", folder.text(Layout.README))
        assertFalse(sync.status().readmeIncomplete)
        assertNull(settings.value.readme)
    }

    // Task 6's re-check: the README's write is recorded before its create, so a sync cancelled between the create and the
    // read-back leaves the record, and the next scan settles it from the folder without writing the README again.
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aReadmeWriteThatACancellationCutIsSettledByTheNextScan() = runTest {
        val held = CompletableDeferred<Unit>()
        folder.onRead = { path -> if (path == Layout.README) held.await() }

        val job = launch { sync.sync() }
        runCurrent()
        job.cancelAndJoin()
        val recorded = settings.value.readme
        // A cut write whose README is whole is not known to be incomplete: no notice until a read says so (fix round after
        // Task 9, C).
        assertFalse(sync.status().readmeIncomplete)
        folder.onRead = {}
        val next = sync.sync()

        assertEquals(folder.idOf(Layout.README), recorded?.id)
        assertEquals(0, next.written)
        assertEquals(FolderReadme.TEXT, folder.text(Layout.README))
        assertNull(settings.value.readme)
        assertFalse(sync.status().readmeIncomplete)
    }

    // Spec 22.4.5: at most one outstanding copy per item; once it is gone, the newest approved revision is published.
    @Test
    fun anItemHasAtMostOneOutstandingCopy() = runTest {
        val first = item(A, onDemand("a", "One."))
        sync.sync()
        val second = store.save(OwnEdit(first.item, A, onDemand("a", "Two."), first.revision)) as ChangeResult.Done
        sync.sync()
        store.save(OwnEdit(first.item, A, onDemand("a", "Three."), second.revision))

        val whileOutstanding = sync.sync()
        folder.delete(COPY)
        sync.sync()

        assertEquals(0, whileOutstanding.written)
        assertEquals(onDemand("a", "Three."), folder.text(COPY))
        assertEquals(1, folder.paths().count { Layout.copyOf(it) == A })
    }

    // Spec 22.3.3 and "Changes to the design": a private revision never reaches the folder, nor does an item whose file the
    // owner deleted while that deletion waits for his review.
    @Test
    fun aPrivateItemAndAnItemWithAPendingDeletionAreNotPublished() = runTest {
        val secret = item(B, onDemand("b", "The code is 483920."))
        val deleted = item(A, onDemand("a", "One."))
        sync.sync()
        sync.sync()
        folder.delete(A)

        sync.sync()

        assertFalse(B in folder.paths())
        assertEquals(null, record(secret.item))
        assertEquals(listOf(CandidateKind.DELETION), store.view().pending.map { it.kind })
        assertFalse(A in folder.paths())
        assertEquals(deleted.item, store.view().pending.single().item)
    }

    // Spec 22.4.5: a write that went wrong is never written again; it waits as an incomplete copy, and the revision is
    // published again under a new name. A create that ended the process is settled by the next scan.
    @Test
    fun aWriteThatWentWrongIsAnIncompleteCopyAndTheRevisionIsPublishedAgain() = runTest {
        val first = item(A, onDemand("a", "One."))
        sync.sync()
        store.save(OwnEdit(first.item, A, onDemand("a", "Two."), first.revision))
        folder.cutWrite = true

        sync.sync()
        folder.cutWrite = false
        sync.sync()

        val pending = store.view().pending.single()
        assertEquals(CandidateKind.INCOMPLETE_COPY, pending.kind)
        assertEquals(COPY, pending.source)
        assertEquals("instructions/a.instructions.kestrel (1).md", record(first.item)!!.document!!.name)
        assertEquals(onDemand("a", "Two."), folder.text("instructions/a.instructions.kestrel (1).md"))

        // The process ends right after the provider made B's new document, before Kestrel recorded its id.
        val other = item(B, onDemand("b", "Bee."))
        folder.endAfterCreate = true
        val ended = runCatching { sync.sync() }
        folder.endAfterCreate = false
        sync.sync()

        assertTrue(ended.isFailure)
        assertEquals("", folder.text(B))
        assertEquals(onDemand("b", "Bee."), folder.text(Layout.copyPath(B)))
        assertEquals(2, store.view().pending.count { it.kind == CandidateKind.INCOMPLETE_COPY })
        assertEquals(WriteState.WRITTEN, record(other.item)!!.document!!.state)
    }

    // Spec 22.9.3's race: a file that changes in the folder while Kestrel publishes a copy beside it is never touched, and
    // the next scan stages its change.
    @Test
    fun aFileThatChangesWhileKestrelPublishesBesideItIsStagedByTheNextScan() = runTest {
        val first = item(A, onDemand("a", "One."))
        sync.sync()
        store.save(OwnEdit(first.item, A, onDemand("a", "Two."), first.revision))
        folder.onCreate = { path -> if (path == COPY) folder.put(A, onDemand("a", "The owner's edit.")) }

        sync.sync()
        folder.onCreate = {}
        sync.sync()

        assertEquals(onDemand("a", "Two."), folder.text(COPY))
        assertEquals(onDemand("a", "The owner's edit."), folder.text(A))
        assertEquals(listOf(A), store.view().pending.map { it.path })
    }

    // Plan 8F, "Changes to the design" 14: the owner's publication of a routine.json over 256 KB is refused, and a public
    // revision over its path's limit gets no document in the folder, because no read could take it back.
    @Test
    fun noRevisionLargerThanItsPathsLimitLeavesForTheFolder() = runTest {
        val saved = store.skills.saveRoutine(routine("big", 25_000))
        val private = store.view().items.single { it.path == saved }
        val public = item("skills/huge/routine.json", RoutineFormat.write(routine("huge", 25_000)).decodeToString())

        val published = store.publish(private.id, private.approved!!)
        sync.sync()
        sync.sync()

        assertEquals(PublishResult.TooLarge, published)
        assertFalse(store.view().items.single { it.id == public.item }.private)
        assertEquals(listOf(Layout.README), folder.paths())
        assertNull(record(public.item))
    }

    // Plan 8F, "Changes to the design" 14: a public routine between 128 and 256 KB is written as routine.json, read back and
    // in sync at the next scan; so are its copy routine.kestrel.json and a copy that the provider named
    // routine.kestrel (1).json, and a write at the item's path that the provider named routine (1).json.
    @Test
    fun aRoutineOfMoreThan128KbIsWrittenReadBackAndRecognisedUnderEveryName() = runTest {
        val one = item(ROUTINE, routineText("mid", 1))
        sync.sync()
        sync.sync()
        assertEquals(routineText("mid", 1), folder.text(ROUTINE))
        assertInSync(one.item, Holding.InFile)

        val two = store.save(OwnEdit(one.item, ROUTINE, routineText("mid", 2), one.revision)) as ChangeResult.Done
        sync.sync()
        sync.sync()
        assertEquals(routineText("mid", 2), folder.text(ROUTINE_COPY))
        assertInSync(one.item, Holding.InCopy(ROUTINE_COPY))

        folder.move(ROUTINE_COPY, ROUTINE)
        sync.sync()
        folder.put(ROUTINE_COPY, "The owner's own file at the copy's name.")
        store.save(OwnEdit(one.item, ROUTINE, routineText("mid", 3), two.revision))
        sync.sync()
        sync.sync()
        assertEquals(routineText("mid", 3), folder.text(NUMBERED_COPY))
        assertInSync(one.item, Holding.InCopy(NUMBERED_COPY))

        val late = item(LATE, routineText("late", 1))
        folder.onRead = { path -> if (path == ROUTINE && LATE !in folder.paths()) folder.put(LATE, "The owner's file, made while Kestrel scanned.") }
        sync.sync()
        folder.onRead = {}
        sync.sync()
        assertEquals(routineText("late", 1), folder.text("skills/late/routine (1).json"))
        assertEquals("skills/late/routine (1).json", record(late.item)!!.document!!.name)
        assertInSync(late.item, Holding.InCopy("skills/late/routine (1).json"))
    }

    // Item [item]'s approved revision is in the file that [holding] names, the folder lists nothing as too large, and no
    // write of the item was abandoned as an incomplete copy.
    private suspend fun assertInSync(item: String, holding: Holding) {
        val status = sync.status()
        assertEquals(holding, status.holdings[item])
        assertEquals(emptyList<NotUsedFile>(), status.notUsed.filter { it.kind == NotUsedKind.TOO_LARGE })
        assertEquals(emptyList<CandidateSummary>(), store.view().pending.filter { it.item == item && it.kind == CandidateKind.INCOMPLETE_COPY })
    }

    // A routine whose one step types [size] times "lorem ipsum ", which the write gate passes.
    private fun routine(name: String, size: Int) =
        Routine(name, listOf("run the $name"), emptyList(), listOf(RoutineStep("type_text", text = "lorem ipsum ".repeat(size))), created = 3)

    // A routine's file of about 168 KB, between the 128 KB of a skill's other files and the 256 KB of a routine.json;
    // [version] makes each revision's bytes its own.
    private fun routineText(name: String, version: Int) = RoutineFormat.write(routine(name, 14_000).copy(created = version.toLong())).decodeToString()

    private companion object {
        val RECORD = FolderRecord("folder-1", FolderTree("tree", "provider", "root"))
        const val A = "instructions/a.instructions.md"
        const val B = "instructions/b.instructions.md"
        const val COPY = "instructions/a.instructions.kestrel.md"
        const val ROUTINE = "skills/mid/routine.json"
        const val ROUTINE_COPY = "skills/mid/routine.kestrel.json"
        const val NUMBERED_COPY = "skills/mid/routine.kestrel (1).json"
        const val LATE = "skills/late/routine.json"
    }
}
