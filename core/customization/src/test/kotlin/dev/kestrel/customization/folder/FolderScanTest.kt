package dev.kestrel.customization.folder

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.Limits
import dev.kestrel.customization.store.CandidateKind
import dev.kestrel.customization.store.CandidateSummary
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Fingerprint
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.PublishTarget
import dev.kestrel.customization.store.WriteState
import dev.kestrel.customization.testing.MemoryFolder
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The folder's scan (main spec 22.4.3 and 22.3.6; plan 8D), over a folder in memory and the store in memory. */
class FolderScanTest {
    private val rows = MemoryRows()
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, rows, { 1_000L }, { "id${++ids}" })
    private val folder = MemoryFolder()
    private val record = FolderRecord("folder-1", FolderTree("tree", "provider", "root"))
    private var cursor = ScanCursor()

    // One scan whose result the store takes in one transaction, then its cursor, as FolderSync does.
    private suspend fun scan(): ScanResult {
        val result = FolderScan(folder).scan(record, cursor, store.folder.snapshot(record.id), emptyList(), null)
        store.folder.apply(record.id, result.findings, result.documents, result.outside)
        cursor = result.cursor
        return result
    }

    private suspend fun item(path: String, text: String) = store.save(OwnEdit(null, path, text, null)) as ChangeResult.Done

    private suspend fun pending(): List<CandidateSummary> = store.view().pending

    private fun onDemand(name: String, body: String) = "---\ndescription: $name\n---\n$body\n"

    private fun fp(text: String) = Fingerprint.of(text.encodeToByteArray())

    private fun numbered(prefix: String, i: Int) = "instructions/$prefix${i.toString().padStart(3, '0')}.instructions.md"

    // Spec 22.4.5: a new folder is scanned whole; a file equal to the approved revision is in sync, any other one waits.
    @Test
    fun aNewFolderIsScannedWholeAndAnUnchangedFileIsReadAgainOnlyByTheRotation() = runTest {
        val text = onDemand("a", "A.")
        item(A, text)
        folder.put(A, text)
        folder.put(B, onDemand("b", "B."))

        scan()
        val reads = folder.reads
        scan()

        assertEquals(listOf(B), pending().map { it.path })
        assertEquals(1, folder.reads - reads)
    }

    // Review round 3, I4: a file read while its provider reported no metadata, whose size and time appear later with other
    // bytes, is read again, also when the quota leaves it for a later scan: until it is read, the cursor keeps what the
    // last read saw, so it is never taken as unchanged.
    @Test
    fun metadataThatAppearsIsAChangeThatNeedsARead() = runTest {
        folder.metadata = false
        folder.put(numbered("c", 0), onDemand("c", "First."))
        scan()
        folder.metadata = true
        folder.put(numbered("c", 0), onDemand("c", "Second."))
        repeat(500) { i -> folder.put(numbered("a", i), onDemand("a $i", "A $i.")) }

        scan()
        val waited = cursor.files.getValue(numbered("c", 0))
        scan()

        assertEquals(null to 1L, waited.size to waited.attempt)
        assertTrue(pending().any { it.path == numbered("c", 0) && it.fingerprint == fp(onDemand("c", "Second.")) })
    }

    // Review I2: 600 new files whose provider reports no size and no time: the first scan reads 500 of them by path, the
    // second the 100 that it never tried first, and only then reads the first ones again, as their missing metadata asks.
    @Test
    fun newFilesWithoutMetadataAreAllReachedBeforeAnyIsReadAgain() = runTest {
        folder.metadata = false
        repeat(600) { i -> folder.put(numbered("new", i), onDemand("new $i", "New $i.")) }

        val first = scan()
        val second = scan()

        assertEquals(500 to 100, first.cursor.files.size to first.cursor.left)
        assertEquals(600, pending().size)
        assertEquals(0, second.cursor.left)
        assertTrue((500 until 600).all { second.cursor.files.getValue(numbered("new", it)).attempt == 2L })
        assertEquals(100, (0 until 500).count { second.cursor.files.getValue(numbered("new", it)).attempt == 1L })
    }

    // Review I2: 500 files that cannot be read, sorted before 100 readable ones: the first scan tries the 500, the second
    // reads the 100 that it never tried, within the quota, and the 500 wait as retries behind them.
    @Test
    fun unreadableFilesNeverStarveTheFilesBehindThem() = runTest {
        repeat(500) { i -> numbered("a", i).also { folder.put(it, onDemand("a $i", "A $i.")); folder.unreadable += it } }
        repeat(100) { i -> folder.put(numbered("b", i), onDemand("b $i", "B $i.")) }

        scan()
        val afterFirst = pending().size
        scan()

        assertEquals(0, afterFirst)
        assertEquals((0 until 100).map { numbered("b", it) }, pending().map { it.path }.sorted())
        assertEquals(ReadOutcome.FAILED, cursor.files.getValue(numbered("a", 0)).outcome)
    }

    // Review I2: 500 files over the read limit, sorted before 100 readable ones: they are tried once and then listed as too
    // large without a read, so the 100 are staged at the next scan, and a too-large file is read again only when it changes.
    @Test
    fun oversizedFilesAreTriedOnceAndNeverStarveTheFilesBehindThem() = runTest {
        val big = ByteArray(Limits.forPath(numbered("a", 0)) + 1) { 'x'.code.toByte() }
        repeat(500) { i -> folder.put(numbered("a", i), big) }
        repeat(100) { i -> folder.put(numbered("b", i), onDemand("b $i", "B $i.")) }

        scan()
        scan()
        val reads = folder.reads
        scan()

        assertEquals(100, pending().size)
        assertEquals(0, folder.reads - reads)
        assertTrue(cursor.notUsed.count { it.kind == NotUsedKind.TOO_LARGE } == 500)
    }

    // Spec 22.4.3's test: 600 unknown files and 600 items with an outstanding copy each, then an edit to an active item's file.
    @Test
    fun knownFilesAreAlwaysScannedWhileNewFilesTakeTheirQuotaScanByScan() = runTest {
        repeat(600) { i ->
            val path = numbered("i", i)
            val text = onDemand("item $i", "Body $i.")
            val done = item(path, text)
            val copy = Layout.copyPath(path)
            folder.put(path, text)
            folder.put(copy, text)
            store.folder.startWrite(record.id, done.item, done.revision, fp(text), PublishTarget.COPY)
            store.folder.created(record.id, done.item, folder.idOf(copy)!!, copy)
            store.folder.written(record.id, done.item)
        }
        repeat(600) { i -> folder.put(numbered("new", i), onDemand("new $i", "New $i.")) }

        val first = scan()
        val second = scan()
        folder.put(numbered("i", 300), onDemand("item 300", "Edited."))
        val third = scan()

        assertEquals(listOf(100, 0, 0), listOf(first, second, third).map { it.cursor.left })
        assertEquals(601, pending().size)
        assertNotNull(pending().single { it.path == numbered("i", 300) }.item)
    }

    // Spec 22.4.3: missing metadata never counts as unchanged.
    @Test
    fun aProviderWithoutSizesOrTimesHasEveryFileReadAsChanged() = runTest {
        folder.metadata = false
        val text = onDemand("a", "Book with Ana.")
        item(A, text)
        folder.put(A, text)
        scan()
        val before = folder.reads

        scan()
        val readAgain = folder.reads - before
        folder.put(A, onDemand("a", "Book with Mila."))
        scan()

        assertEquals(1, readAgain)
        assertEquals(listOf(A), pending().map { it.path })
        assertNull(cursor.files.getValue(A).size)
    }

    // Spec 22.4.3: the rotation reads unchanged known files again, at most 1 MB a scan, so that a change that keeps its
    // size and time is found too.
    @Test
    fun theRotationReadsUnchangedKnownFilesAgainAtMostOneMegabyteAScan() = runTest {
        val big = "x".repeat(60 * 1024)
        repeat(40) { i ->
            val text = onDemand("big $i", big + i.toString().padStart(2, '0'))
            item(numbered("b", i), text)
            folder.put(numbered("b", i), text)
        }
        scan()
        folder.put(numbered("b", 29), onDemand("big 29", big + "zz"), keepTime = true)

        val reads = mutableListOf<Int>()
        var foundAt = 0
        for (scanNumber in 1..3) {
            val before = folder.reads
            scan()
            reads += folder.reads - before
            if (foundAt == 0 && pending().isNotEmpty()) foundAt = scanNumber
        }

        assertTrue(reads.toString(), reads.all { it in 1..17 })
        assertTrue("found at scan $foundAt", foundAt in 1..3)
        assertEquals(listOf(numbered("b", 29)), pending().map { it.path })
    }

    // Plan 8D (Task 5's review, M5): a known file that was too large at its last read, with the same id, size and time, is
    // unchanged, as the discovery takes it, so only the rotation reads it again, in its turn.
    @Test
    fun aKnownFileThatIsTooLargeIsReadAgainOnlyInTheRotationsTurn() = runTest {
        val big = "x".repeat(60 * 1024)
        repeat(40) { i ->
            val text = onDemand("big $i", big + i.toString().padStart(2, '0'))
            item(numbered("b", i), text)
            folder.put(numbered("b", i), text)
        }
        item(Z, onDemand("z", "Z."))
        folder.put(Z, ByteArray(Limits.forPath(Z) + 1) { 'x'.code.toByte() })
        scan()
        var readsOfZ = 0
        folder.onRead = { path -> if (path == Z) readsOfZ++ }

        // Forty files of about 60 KiB fill a 1 MiB rotation in about 17 files, so the third rotation reaches Z.
        scan()
        scan()
        val beforeItsTurn = readsOfZ
        scan()

        assertEquals(0 to 1, beforeItsTurn to readsOfZ)
        assertEquals(NotUsedKind.TOO_LARGE, cursor.notUsed.single { it.path == Z }.kind)
    }

    // Spec 22.4.5 (Task 5's review, M1): the new document of a write that the process did not finish, which this scan
    // cannot read, keeps the write open, and the scan that reads it settles it.
    @Test
    fun anUnfinishedWritesDocumentThatCannotBeReadWaitsForTheScanThatReadsIt() = runTest {
        val text = onDemand("a", "One.")
        val a = item(A, text)
        val copy = Layout.copyPath(A)
        store.folder.startWrite(record.id, a.item, a.revision, fp(text), PublishTarget.COPY)
        folder.put(copy, text)
        folder.unreadable += copy

        scan()
        val waiting = store.folder.snapshot(record.id).item(a.item)!!.record!!.document
        folder.unreadable.clear()
        scan()

        assertEquals(WriteState.WRITING, waiting?.state)
        val settled = store.folder.snapshot(record.id).item(a.item)!!.record!!.document!!
        assertEquals(Triple(WriteState.WRITTEN, folder.idOf(copy), copy), Triple(settled.state, settled.id, settled.name))
        assertEquals(emptyList<CandidateSummary>(), pending())
    }

    // Spec 22.4.5 (Task 5's review, I1): a file in sync whose read fails in the rotation is one whose bytes Kestrel does not
    // know, never one that holds another version; a file over its limit is too large.
    @Test
    fun theScanSaysWhatKestrelKnowsOfEachFilesBytes() = runTest {
        val text = onDemand("a", "One.")
        item(A, text)
        folder.put(A, text)
        folder.put(BIG, "x".repeat(Limits.FILE + 1))
        scan()
        folder.unreadable += A

        val result = scan()

        assertEquals(Present.Unread(folder.idOf(A)!!), result.present[A])
        assertEquals(Present.TooLarge(folder.idOf(BIG)!!), result.present[BIG])
    }

    // Spec 22.4.5 (the controller's decision on Task 5's review): Kestrel's own bytes always fit their limit, so a document at
    // an unfinished write's target that is too large is not Kestrel's write: the write ends, and the file is too large.
    @Test
    fun anUnfinishedWritesDocumentThatIsTooLargeEndsTheWrite() = runTest {
        val text = onDemand("a", "One.")
        val a = item(A, text)
        val copy = Layout.copyPath(A)
        store.folder.startWrite(record.id, a.item, a.revision, fp(text), PublishTarget.COPY)
        folder.put(copy, "x".repeat(Limits.FILE + 1))

        scan()

        assertNull(store.folder.snapshot(record.id).item(a.item)!!.record!!.document)
        assertEquals(listOf(copy to NotUsedKind.TOO_LARGE), cursor.notUsed.map { it.path to it.kind })
        assertEquals(emptyList<CandidateSummary>(), pending())
    }

    // Spec 22.4.3: a scan can be cancelled at any read and leaves nothing behind.
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aScanCancelledHalfWayStagesNothingAndTheNextScanStagesAll() = runTest {
        folder.put(A, onDemand("a", "A."))
        folder.put(B, onDemand("b", "B."))
        val held = CompletableDeferred<Unit>()
        folder.onRead = { path -> if (path == B) held.await() }

        val job = launch { scan() }
        runCurrent()
        job.cancelAndJoin()
        val afterCancel = pending()
        val cursorAfterCancel = cursor
        folder.onRead = {}
        scan()

        assertEquals(emptyList<CandidateSummary>(), afterCancel)
        assertEquals(ScanCursor(), cursorAfterCancel)
        assertEquals(setOf(A, B), pending().map { it.path }.toSet())
    }

    // Spec 22.4.3: a file that is gone is a deletion only when it held the item's approved content at that path.
    @Test
    fun aFileThatHeldTheApprovedContentAndIsGoneIsADeletion() = runTest {
        val gone = onDemand("b", "Gone.")
        item(A, onDemand("a", "Kept."))
        item(B, gone)
        folder.put(A, onDemand("a", "Changed."))
        folder.put(B, gone)
        scan()

        folder.delete(A)
        folder.delete(B)
        scan()

        assertEquals(mapOf(A to CandidateKind.CHANGE, B to CandidateKind.DELETION), pending().associate { it.path to it.kind })
    }

    // Spec 22.4.5: Kestrel's copy needs nothing; the owner's edit of it is his change of its item; once it is moved over the
    // item's file it is gone, and its record is free again.
    @Test
    fun aPublishedCopyIsKestrelsUntilTheOwnerEditsItAndItsRecordClearsWhenItGoes() = runTest {
        val one = onDemand("a", "One.")
        val two = onDemand("a", "Two.")
        val three = onDemand("a", "Three.")
        val copy = Layout.copyPath(A)
        val first = item(A, one)
        folder.put(A, one)
        store.folder.startWrite(record.id, first.item, first.revision, fp(one), PublishTarget.PATH)
        store.folder.created(record.id, first.item, folder.idOf(A)!!, A)
        store.folder.written(record.id, first.item)
        val second = store.save(OwnEdit(first.item, A, two, first.revision)) as ChangeResult.Done
        folder.put(copy, two)
        store.folder.startWrite(record.id, first.item, second.revision, fp(two), PublishTarget.COPY)
        store.folder.created(record.id, first.item, folder.idOf(copy)!!, copy)
        store.folder.written(record.id, first.item)

        scan()
        val inSync = pending()
        folder.put(copy, three)
        scan()
        val edited = pending().single()
        store.ignore(edited.ref)
        folder.move(copy, A)
        scan()

        assertEquals(emptyList<CandidateSummary>(), inSync)
        assertEquals(A to copy, edited.path to edited.source)
        assertEquals(emptyList<CandidateSummary>(), pending())
        assertNull(store.folder.snapshot(record.id).item(first.item)!!.record!!.document)
    }

    // Spec 22.4.5 and 22.4.4: a write that the process did not finish is settled by its bytes, and the files that Kestrel
    // does not use are listed with their reasons and never staged.
    @Test
    fun aWriteThatTheProcessDidNotFinishIsSettledAndOtherFilesAreNotUsed() = runTest {
        val one = onDemand("a", "One.")
        val two = onDemand("b", "Two.")
        val a = item(A, one)
        val b = item(B, two)
        store.folder.startWrite(record.id, a.item, a.revision, fp(one), PublishTarget.COPY)
        folder.put(Layout.copyPath(A), one)
        store.folder.startWrite(record.id, b.item, b.revision, fp(two), PublishTarget.COPY)
        folder.put(Layout.copyPath(B), two.take(4))
        store.folder.created(record.id, b.item, folder.idOf(Layout.copyPath(B))!!, Layout.copyPath(B))
        folder.put(".stfolder/marker", "x")
        folder.put("notes.txt", "n")
        folder.put(BIG, "x".repeat(Limits.FILE + 1))
        folder.put(Layout.README, "readme")
        folder.put(C, "c")
        folder.unreadable += C

        val result = scan()

        val snapshot = store.folder.snapshot(record.id)
        assertEquals(WriteState.WRITTEN, snapshot.item(a.item)!!.record!!.document!!.state)
        assertNull(snapshot.item(b.item)!!.record!!.document)
        assertEquals(listOf(CandidateKind.INCOMPLETE_COPY to Layout.copyPath(B)), pending().map { it.kind to it.source })
        assertEquals(
            mapOf(".stfolder" to NotUsedKind.HIDDEN, "notes.txt" to NotUsedKind.OTHER_DOMAIN, BIG to NotUsedKind.TOO_LARGE, C to NotUsedKind.UNREADABLE),
            cursor.notUsed.associate { it.path to it.kind },
        )
        assertTrue(result.readme)
    }

    private companion object {
        const val A = "instructions/a.instructions.md"
        const val B = "instructions/b.instructions.md"
        const val C = "instructions/c.instructions.md"
        const val BIG = "instructions/big.instructions.md"
        const val Z = "instructions/z.instructions.md"
    }
}
