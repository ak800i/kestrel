package dev.kestrel.customization.store

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.memory.Slot
import dev.kestrel.agent.memory.SlotType
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.format.RoutineText
import dev.kestrel.customization.gate.GateResult
import dev.kestrel.customization.guidance.StoreGuidance
import dev.kestrel.customization.learning.LearningScope
import dev.kestrel.customization.memory.FactWord
import dev.kestrel.customization.memory.FactsFormat
import dev.kestrel.customization.memory.MemoryRead
import dev.kestrel.customization.memory.StoredFact
import dev.kestrel.customization.review.DiffKind
import dev.kestrel.customization.review.Notice
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import dev.kestrel.customization.transfer.ZipExport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The store of customizations and its trust rules (main spec 22.3.1, 22.3.4, 22.3.8 and 22.5.2; plan 8C). */
class CustomizationStoreTest {
    private val rows = MemoryRows()
    private var now = 1_000L
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, rows, { now }, { "id${++ids}" })

    private fun file(path: String, text: String) = StagedFile(path, text.encodeToByteArray())

    private suspend fun stage(vararg files: StagedFile, name: String = "trips.zip") = store.stage(name, files.toList())

    private suspend fun ref(path: String): CandidateRef = store.view().pending.first { it.path == path }.let { store.review(it.id)!!.ref }

    private suspend fun approved(path: String): String? = store.view().items.firstOrNull { it.path == path }?.approved

    // Spec 22.3.4 and D39: a pending candidate never reaches a prompt.
    @Test
    fun anImportStagesEachFileAsAPendingCandidateThatNoPinSees() = runTest {
        val staged = stage(file(TRAVEL, "---\ndescription: Trips.\n---\nBook with Ana.\n"), file(ALWAYS, "Answer in English.\n"))

        assertEquals(listOf(TRAVEL, ALWAYS), staged.staged)
        assertEquals(1, staged.number)
        val view = store.view()
        assertEquals(2, view.pending.size)
        assertTrue(view.pending.all { it.origin == Origin.Import(1, "trips.zip") && it.importId == staged.importId })
        assertEquals(emptyList<ItemSummary>(), view.items)
        val pin = store.pin()
        assertEquals(emptyList<String>(), pin.revisions)
        assertEquals(emptyList<Any>(), StoreGuidance(store, pin, LearningScope.FULL).instructions())
    }

    @Test
    fun approvingACandidateMakesItsRevisionApprovedAndTheNextPinSeesIt() = runTest {
        stage(file(TRAVEL, "---\ndescription: Trips.\n---\nBook with Ana.\n"))
        val ref = ref(TRAVEL)

        val done = store.approve(ref) as ChangeResult.Done

        val item = store.view().items.single()
        assertEquals(TRAVEL, item.path)
        assertEquals(done.revision, item.approved)
        assertFalse(item.private)
        assertEquals(emptyList<CandidateSummary>(), store.view().pending)
        val files = StoreGuidance(store, store.pin(), LearningScope.FULL).instructions()
        assertEquals(listOf(TRAVEL to Applies.OnDemand), files.map { it.path to it.applies })
        assertEquals("Book with Ana.\n", files.single().text)
        assertEquals(done.revision, files.single().revision)
    }

    // Spec 22.3.4: approval binds to what the screen showed, by the candidate's id, path, fingerprint and base.
    @Test
    fun anApprovalIsRefusedWhenWhatTheScreenShowedNoLongerHolds() = runTest {
        stage(file(TRAVEL, "One.\n"), file(OTHER, "---\ndescription: x\n---\nTwo.\n"))
        val shown = ref(OTHER)

        assertEquals(ChangeResult.Changed, store.approve(shown.copy(fingerprint = "0".repeat(64))))
        assertEquals(ChangeResult.Changed, store.approve(shown.copy(base = "r-gone")))
        assertEquals(ChangeResult.Changed, store.approve(shown.copy(id = "id-gone")))
        assertEquals(ChangeResult.Changed, store.approve(shown.copy(path = THIRD)))
        assertFalse(store.ignore(shown.copy(path = THIRD)))
        assertNull(approved(OTHER))
        assertTrue(store.approve(shown) is ChangeResult.Done)
        assertEquals(ChangeResult.Changed, store.approve(shown))
    }

    // Spec 22.9.3's race: two candidates of one item, approved one after the other; the second needs a new review
    // against the new approved revision.
    @Test
    fun twoCandidatesOfOneItemAreApprovedOneAfterTheOtherOnlyWithANewReview() = runTest {
        stage(file(TRAVEL, "---\ndescription: Trips.\n---\nv1\n"), name = "a.zip")
        val first = store.approve(ref(TRAVEL)) as ChangeResult.Done
        now = 2_000L
        stage(file(TRAVEL, "---\ndescription: Trips.\n---\nv2\n"), name = "b.zip")
        now = 3_000L
        stage(file(TRAVEL, "---\ndescription: Trips.\n---\nv3\n"), name = "c.zip")
        val (v2, v3) = store.view().pending.map { store.review(it.id)!! }
        assertEquals(first.revision, v2.ref.base)
        assertEquals(first.revision, v3.ref.base)

        val second = store.approve(v2.ref) as ChangeResult.Done
        assertEquals(ChangeResult.Changed, store.approve(v3.ref))
        val again = store.review(v3.candidate.id)!!

        assertEquals(second.revision, again.ref.base)
        assertTrue(again.baseOutdated)
        assertEquals(listOf("v2"), again.diff.filter { it.kind == DiffKind.REMOVED }.map { it.text })
        val third = store.approve(again.ref) as ChangeResult.Done
        val item = store.view().items.single()
        assertEquals(third.revision to second.revision, item.approved to store.itemDetail(item.id)!!.previous?.id)
    }

    // Spec 22.3.4: "Approve all" approves, each by its own compare and set, every candidate of that import that is still
    // pending, and nothing else.
    @Test
    fun approveAllApprovesOnlyThatImportsStillPendingCandidates() = runTest {
        val first = stage(file(TRAVEL, "---\ndescription: a\n---\nA\n"), file(OTHER, "---\ndescription: b\n---\nB\n"), name = "first.zip")
        val second = stage(file(THIRD, "---\ndescription: c\n---\nC\n"), name = "second.zip")
        val shown = store.view().pending.filter { it.importId == first.importId }.map { store.review(it.id)!!.ref }
        val another = store.view().pending.single { it.importId == second.importId }.ref
        assertTrue(store.ignore(shown.first { it.path == OTHER }))

        val results = store.approveAll(first.importId, shown + another)

        assertEquals(listOf(TRAVEL), store.view().items.map { it.path })
        assertEquals(listOf(THIRD), store.view().pending.map { it.path })
        assertEquals(3, results.size)
        assertTrue(results[shown.indexOfFirst { it.path == TRAVEL }] is ChangeResult.Done)
        assertEquals(ChangeResult.Changed, results[shown.indexOfFirst { it.path == OTHER }])
        assertEquals(ChangeResult.Changed, results.last())
    }

    // Spec 22.3.4: a candidate of an item that the owner renamed meanwhile applies at the item's current path, which the
    // review shows, and never moves the item back onto a path that another item has taken since.
    @Test
    fun aCandidateOfARenamedItemAppliesAtTheItemsCurrentPath() = runTest {
        val created = store.save(OwnEdit(null, TRAVEL, "---\ndescription: a\n---\nA\n", base = null)) as ChangeResult.Done
        stage(file(TRAVEL, "---\ndescription: a\n---\nB\n"))
        val renamed = store.save(OwnEdit(created.item, OTHER, "---\ndescription: a\n---\nA\n", base = created.revision)) as ChangeResult.Done
        val taken = store.save(OwnEdit(null, TRAVEL, "---\ndescription: t\n---\nT\n", base = null)) as ChangeResult.Done
        val review = store.review(store.view().pending.single().id)!!
        assertEquals(TRAVEL to OTHER, review.candidate.path to review.path)
        assertEquals(renamed.revision, review.ref.base)

        val done = store.approve(review.ref) as ChangeResult.Done

        assertEquals(created.item, done.item)
        assertEquals(listOf(OTHER to done.revision, TRAVEL to taken.revision), store.view().items.map { it.path to it.approved })
        assertEquals(listOf(OTHER, TRAVEL), store.pinned(store.pin()).map { it.first })
        assertEquals("B\n", StoreGuidance(store, store.pin(), LearningScope.FULL).instructions().first { it.path == OTHER }.text)
    }

    // Spec 22.3.4: "Ignore this version" keeps the approved revision and never stages the same bytes again; bytes equal
    // to the approved revision or to a pending candidate are not staged twice either.
    @Test
    fun ignoringAVersionKeepsItFromComingBack() = runTest {
        stage(file(TRAVEL, "---\ndescription: a\n---\nA\n"))
        store.approve(ref(TRAVEL))
        stage(file(TRAVEL, "---\ndescription: a\n---\nB\n"))
        assertTrue(store.ignore(ref(TRAVEL)))

        val again = stage(file(TRAVEL, "---\ndescription: a\n---\nB\n"), file(TRAVEL, "---\ndescription: a\n---\nA\n"), file(OTHER, "x\n"), file(OTHER, "x\n"))

        assertEquals(listOf(OTHER), again.staged)
        assertEquals(
            listOf(SkippedFile(TRAVEL, SkipReason.IGNORED), SkippedFile(TRAVEL, SkipReason.APPROVED), SkippedFile(OTHER, SkipReason.PENDING)),
            again.skipped,
        )
        assertEquals(listOf(OTHER), store.view().pending.map { it.path })
    }

    // Spec 22.3.2 and 22.3.4: an ignored version of a new file stays ignored once an item has its path, and the usage
    // rows' plain ids are items' stable ids or the store's fixed words, never a value made from a path.
    @Test
    fun anIgnoredVersionOfANewFileStaysIgnoredOnceAnItemHasItsPath() = runTest {
        stage(file(OTHER, "x\n"))
        assertTrue(store.ignore(ref(OTHER)))
        assertEquals(listOf(SkippedFile(OTHER, SkipReason.IGNORED)), stage(file(OTHER, "x\n")).skipped)

        val created = store.save(OwnEdit(null, OTHER, "---\ndescription: o\n---\nO\n", base = null)) as ChangeResult.Done
        val again = stage(file(OTHER, "x\n"))

        assertEquals(listOf(SkippedFile(OTHER, SkipReason.IGNORED)), again.skipped)
        assertEquals(emptyList<CandidateSummary>(), store.view().pending)
        assertEquals(setOf(created.item), rows.usageIds - setOf(UsageIds.IMPORTS, UsageIds.NEW_PATHS, UsageIds.PINS))
    }

    // Plan 8E (the second round of Task 11's review, M2): a private item that Kestrel wrote and never published has no bytes
    // outside the store, so its deletion records no ignored version; the store's ignored versions do not grow with it.
    @Test
    fun deletingANeverPublishedPrivateItemOfKestrelsRecordsNothing() = runTest {
        val made = store.commitKestrel(OwnEdit(null, TRAVEL, "---\ndescription: a\n---\nA\n", null), Privacy.PRIVATE, LineOrigin.OWNER) as ChangeResult.Done
        assertTrue(store.itemDetail(made.item)!!.approved!!.private)

        assertTrue(store.delete(made.item, made.revision))

        assertEquals(emptySet<String>(), store.reading { it.ignored(null, TRAVEL) })
        assertFalse(UsageIds.NEW_PATHS in rows.usageIds)
    }

    // Plan 8E: an import's bytes exist outside the store, so they stay the item's evidence when a private revision of
    // Kestrel's follows them, and its deletion records them, and not the private revision's bytes, which never left it.
    @Test
    fun deletingAnImportedItemRecordsTheImportsBytesButNotKestrelsPrivateRevision() = runTest {
        val imported = "---\ndescription: a\n---\nImported.\n"
        stage(file(TRAVEL, imported))
        val first = store.approve(ref(TRAVEL)) as ChangeResult.Done
        val private = "---\ndescription: a\n---\nKestrel's.\n"
        val made = store.commitKestrel(OwnEdit(first.item, TRAVEL, private, first.revision), Privacy.PRIVATE, LineOrigin.OWNER) as ChangeResult.Done

        assertTrue(store.delete(made.item, made.revision))

        assertEquals(setOf(Fingerprint.of(imported.encodeToByteArray())), store.reading { it.ignored(null, TRAVEL) })
    }

    // Spec 22.3.8 (plan 8F, the store's one deletion): an item's deletion drops its pending candidates with it, and only
    // its own.
    @Test
    fun aDeletionDropsTheItemsPendingCandidatesAndNoOthers() = runTest {
        val travel = store.save(OwnEdit(null, TRAVEL, "Use the train.\n", null)) as ChangeResult.Done
        val other = store.save(OwnEdit(null, OTHER, "Use the bus.\n", null)) as ChangeResult.Done
        stage(file(TRAVEL, "Use the boat.\n"), file(OTHER, "Use the car.\n"))

        assertTrue(store.delete(travel.item, travel.revision))

        assertEquals(listOf(other.item), store.view().pending.map { it.item })
        assertEquals(listOf(OTHER), store.view().items.map { it.path })
    }

    // Spec 22.3.1: a deleted item's usage goes with its rows once no open pin names one of its revisions.
    @Test
    fun aDeletedItemsUsageGoesWithItsRows() = runTest {
        val created = store.save(OwnEdit(null, TRAVEL, "---\ndescription: a\n---\nA\n", base = null)) as ChangeResult.Done
        stage(file(TRAVEL, "---\ndescription: a\n---\nB\n"))
        assertTrue(store.ignore(ref(TRAVEL)))
        assertTrue(created.item in rows.usageIds)

        assertTrue(store.delete(created.item, created.revision))
        store.commandEnded(store.pin())

        assertFalse(created.item in rows.usageIds)
        assertNull(store.itemDetail(created.item))
    }

    // Spec 22.3.3: a revision that fails the gate may be approved and used, but it is private.
    @Test
    fun aRevisionThatFailsTheGateIsApprovedPrivateAndUsed() = runTest {
        stage(file(TRAVEL, "---\ndescription: Card\n---\nPay with 4111 1111 1111 1111.\n"))
        val review = store.review(store.view().pending.single().id)!!
        assertEquals(GateResult.Secret("CARD"), review.candidate.gate)

        store.approve(review.ref)

        assertTrue(store.view().items.single().private)
        assertEquals(1, StoreGuidance(store, store.pin(), LearningScope.FULL).instructions().size)
        assertEquals(emptyList<String>(), store.approvedFiles().filter { it.passes }.map { it.path })
    }

    // Spec 22.5.1: the review refuses an instructions file that would make the always-on instructions pass 1,500 tokens.
    @Test
    fun anAlwaysOnFileThatWouldNotFitIsRefusedAndNothingChanges() = runTest {
        stage(file(ALWAYS, "word ".repeat(1_400)))

        assertEquals(ChangeResult.DoesNotFit, store.approve(ref(ALWAYS)))
        assertFalse(store.review(store.view().pending.single().id)!!.fits)
        assertEquals(emptyList<ItemSummary>(), store.view().items)
        assertEquals(1, store.view().pending.size)
    }

    // Spec 22.3.4: Kestrel's own revisions, as the owner's edit in Kestrel's editor, are approved at once.
    @Test
    fun theOwnersEditIsApprovedAtOnceWithItsCompareAndSet() = runTest {
        val created = store.save(OwnEdit(null, TRAVEL, "---\ndescription: a\n---\nA\n", base = null)) as ChangeResult.Done
        assertEquals(ChangeResult.PathTaken, store.save(OwnEdit(null, TRAVEL, "B\n", base = null)))
        assertEquals(ChangeResult.BadPath, store.save(OwnEdit(null, Layout.CONVERTED_FACTS, "B\n", base = null)))

        val edited = store.save(OwnEdit(created.item, TRAVEL, "---\ndescription: a\n---\nB\n", base = created.revision)) as ChangeResult.Done

        assertEquals(ChangeResult.Changed, store.save(OwnEdit(created.item, TRAVEL, "C\n", base = created.revision)))
        assertEquals(edited.revision, approved(TRAVEL))
        assertEquals(Origin.OwnerEditor, store.itemDetail(created.item)!!.approved!!.origin)
    }

    // Spec 22.3.1 (review minor 6): a revision that an open pin names stays until that pin's command ends, whatever other
    // commands end meanwhile.
    @Test
    fun aRevisionThatAnOpenPinNamesStaysUntilItsCommandEnds() = runTest {
        val first = store.save(OwnEdit(null, TRAVEL, "---\ndescription: a\n---\nA\n", base = null)) as ChangeResult.Done
        val older = store.pin()
        val second = store.save(OwnEdit(first.item, TRAVEL, "---\ndescription: a\n---\nB\n", base = first.revision)) as ChangeResult.Done
        store.save(OwnEdit(second.item, TRAVEL, "---\ndescription: a\n---\nC\n", base = second.revision))
        val newer = store.pin()

        store.commandEnded(newer)
        assertEquals(listOf(first.revision), store.pinned(older).map { it.second.id })
        store.commandEnded(older)

        assertEquals(emptyList<String>(), store.pinned(older).map { it.second.id })
    }

    // Review minor 5: a rename during a command never changes what its pin holds: a pinned revision keeps its own path.
    @Test
    fun aRenameDuringACommandKeepsThePinnedRevisionsPath() = runTest {
        val created = store.save(OwnEdit(null, TRAVEL, "---\ndescription: a\n---\nA\n", base = null)) as ChangeResult.Done
        val pin = store.pin()

        val renamed = store.save(OwnEdit(created.item, ALWAYS, "Answer briefly.\n", base = created.revision)) as ChangeResult.Done

        assertEquals(listOf(ALWAYS), store.view().items.map { it.path })
        assertEquals(listOf(TRAVEL to created.revision), store.pinned(pin).map { (path, revision) -> path to revision.id })
        assertEquals(listOf(ALWAYS to renamed.revision), store.pinned(store.pin()).map { (path, revision) -> path to revision.id })
    }

    // Spec 22.3.4: "Undo" makes the previous approved revision the approved one again, once.
    @Test
    fun undoPutsThePreviousRevisionBackOnce() = runTest {
        val first = store.save(OwnEdit(null, TRAVEL, "---\ndescription: a\n---\nA\n", base = null)) as ChangeResult.Done
        val second = store.save(OwnEdit(first.item, TRAVEL, "---\ndescription: a\n---\nB\n", base = first.revision)) as ChangeResult.Done

        assertEquals(ChangeResult.Changed, store.undo(first.item, first.revision))
        assertTrue(store.undo(first.item, second.revision) is ChangeResult.Done)

        assertEquals(first.revision, approved(TRAVEL))
        assertNull(store.itemDetail(first.item)!!.previous)
        assertEquals(ChangeResult.Changed, store.undo(first.item, first.revision))
    }

    // Spec 22.3.4 and 22.5.1: an undo after a rename puts the previous path back with the previous revision, so that the
    // screen, the budget's check and the pin read one path.
    @Test
    fun anUndoAfterARenamePutsThePreviousPathBack() = runTest {
        val created = store.save(OwnEdit(null, TRAVEL, "---\ndescription: a\n---\nA\n", base = null)) as ChangeResult.Done
        val renamed = store.save(OwnEdit(created.item, OTHER, "---\ndescription: a\n---\nB\n", base = created.revision)) as ChangeResult.Done

        assertEquals(ChangeResult.Done(created.item, created.revision), store.undo(created.item, renamed.revision))

        assertEquals(listOf(TRAVEL to created.revision), store.view().items.map { it.path to it.approved })
        assertEquals(listOf(TRAVEL to created.revision), store.pinned(store.pin()).map { (path, revision) -> path to revision.id })
        assertEquals(TRAVEL, store.itemDetail(created.item)!!.item.path)
    }

    // An undo follows the rules of a save: the previous path must be free, and the always-on files must fit at it.
    @Test
    fun anUndoIsRefusedWhenThePreviousPathIsTakenOrWouldNotFit() = runTest {
        val travel = store.save(OwnEdit(null, TRAVEL, "---\ndescription: a\n---\nA\n", base = null)) as ChangeResult.Done
        val moved = store.save(OwnEdit(travel.item, OTHER, "---\ndescription: a\n---\nB\n", base = travel.revision)) as ChangeResult.Done
        store.save(OwnEdit(null, TRAVEL, "---\ndescription: t\n---\nT\n", base = null))
        val always = store.save(OwnEdit(null, ALWAYS, "word ".repeat(600), base = null)) as ChangeResult.Done
        val away = store.save(OwnEdit(always.item, THIRD, "---\ndescription: k\n---\nK\n", base = always.revision)) as ChangeResult.Done
        store.save(OwnEdit(null, "instructions/all.instructions.md", "---\napplyTo: '**'\n---\n" + "word ".repeat(600), base = null))

        assertEquals(ChangeResult.PathTaken, store.undo(travel.item, moved.revision))
        assertEquals(ChangeResult.DoesNotFit, store.undo(always.item, away.revision))

        assertEquals(OTHER to moved.revision, store.itemDetail(travel.item)!!.item.let { it.path to it.approved })
        assertEquals(THIRD to away.revision, store.itemDetail(always.item)!!.item.let { it.path to it.approved })
    }

    // Spec 22.5.2 and "Changes to the design": a pinned revision stays readable through approvals and a deletion until
    // its command ends; then only the approved and previous revisions stay.
    @Test
    fun aPinnedRevisionStaysUntilItsCommandEnds() = runTest {
        val first = store.save(OwnEdit(null, TRAVEL, "---\ndescription: a\n---\nA\n", base = null)) as ChangeResult.Done
        val other = store.save(OwnEdit(null, OTHER, "---\ndescription: b\n---\nO\n", base = null)) as ChangeResult.Done
        val pin = store.pin()
        val second = store.save(OwnEdit(first.item, TRAVEL, "---\ndescription: a\n---\nB\n", base = first.revision)) as ChangeResult.Done
        store.save(OwnEdit(first.item, TRAVEL, "---\ndescription: a\n---\nC\n", base = second.revision))
        assertTrue(store.delete(other.item, other.revision))

        assertEquals(listOf("A\n", "O\n"), StoreGuidance(store, pin, LearningScope.FULL).instructions().map { it.text }.sorted())
        assertEquals(2, store.pinned(pin).size)

        val pruned = store.commandEnded(pin)

        // TRAVEL's first revision (neither approved nor previous after two more saves), and the deleted OTHER with its one
        // revision: one row each.
        assertEquals(3, pruned)
        assertEquals(emptyList<String>(), StoreGuidance(store, pin, LearningScope.FULL).instructions().map { it.text })
        assertEquals(listOf(TRAVEL), store.view().items.map { it.path })
        assertEquals(listOf("C\n"), StoreGuidance(store, store.pin(), LearningScope.FULL).instructions().map { it.text })
    }

    // Spec 22.3.8: one transaction for the rows, then the key.
    @Test
    fun deleteAllDeletesEveryRowAndErasesTheKey() = runTest {
        store.save(OwnEdit(null, TRAVEL, "---\ndescription: a\n---\nA\n", base = null))
        stage(file(OTHER, "x\n"))

        assertTrue(store.deleteAll())

        assertEquals(0, rows.size)
        assertTrue(rows.erased)
        assertEquals(StoreView(emptyList(), emptyList(), 0), store.view())
    }

    // A row that fails its check (moved, damaged, or under an erased key) is counted and left out, never a crash.
    @Test
    fun anUnreadableRowIsCountedAndLeftOut() = runTest {
        val done = store.save(OwnEdit(null, TRAVEL, "---\ndescription: a\n---\nA\n", base = null)) as ChangeResult.Done
        store.save(OwnEdit(null, OTHER, "---\ndescription: b\n---\nB\n", base = null))
        rows.damage(done.item)

        val view = store.view()

        assertEquals(listOf(OTHER), view.items.map { it.path })
        assertEquals(1, view.unreadable)
    }

    // Plan cln-99: the view never lists a deleted item, so a deleted row that fails its check is not counted either.
    @Test
    fun anUnreadableDeletedRowIsNotCounted() = runTest {
        val done = store.save(OwnEdit(null, TRAVEL, "---\ndescription: a\n---\nA\n", base = null)) as ChangeResult.Done
        store.save(OwnEdit(null, OTHER, "---\ndescription: b\n---\nB\n", base = null))
        assertTrue(store.delete(done.item, done.revision))
        rows.damage(done.item)

        val view = store.view()

        assertEquals(listOf(OTHER), view.items.map { it.path })
        assertEquals(0, view.unreadable)
    }

    // Spec 22.5.1 and 22.5.3: the always-on file first, then by path; files that are not used are left out.
    @Test
    fun theGuidanceGivesThePinnedUsedFilesInTheStoresOrder() = runTest {
        store.save(OwnEdit(null, "instructions/b.instructions.md", "---\napplyTo: 'task:calendar'\n---\nB\n", base = null))
        store.save(OwnEdit(null, "instructions/a.instructions.md", "Not used: no scope.\n", base = null))
        store.save(OwnEdit(null, ALWAYS, "K\n", base = null))
        store.save(OwnEdit(null, "instructions/apps/org.telegram.messenger.instructions.md", "---\napplyTo: 'app:org.telegram.messenger'\n---\nT\n", base = null))

        val files = StoreGuidance(store, store.pin(), LearningScope.FULL).instructions()

        assertEquals(
            listOf(ALWAYS, "instructions/apps/org.telegram.messenger.instructions.md", "instructions/b.instructions.md"),
            files.map { it.path },
        )
        assertEquals(listOf("K\n", "T\n", "B\n"), files.map { it.text })
        val notUsed = store.view().items.first { it.path == "instructions/a.instructions.md" }
        assertEquals("Not used: no scope.\n", store.itemDetail(notUsed.id)!!.text)
    }

    // Spec 22.3.1: each import has its own number, also after an import was dropped.
    @Test
    fun droppingAnImportDropsOnlyItsCandidates() = runTest {
        val first = stage(file(TRAVEL, "a\n"), file(OTHER, "b\n"), name = "first.zip")
        stage(file(THIRD, "c\n"), name = "second.zip")

        assertEquals(2, store.dropImport(first.importId))

        assertEquals(listOf(THIRD), store.view().pending.map { it.path })
        assertEquals(3, stage(file(TRAVEL, "z\n"), name = "third.zip").number)
    }

    // Spec 22.3.1 and 22.3.4 (plan 8E): a memory file is staged, reviewed and approved as an instructions file is.
    @Test
    fun aMemoryFileIsStagedReviewedAndApprovedAsAnInstructionsFileIs() = runTest {
        stage(file(MEMORY, "# People\n- mom → contact Mama\n"))
        val review = store.review(store.view().pending.single().id)!!

        assertTrue((review.read as ItemRead.Memory).read is MemoryRead.Used)
        assertTrue(store.approve(review.ref) is ChangeResult.Done)
        val item = store.view().items.single()
        assertEquals(ItemKind.MEMORY, item.kind)
        assertEquals(1, ((item.read as ItemRead.Memory).read as MemoryRead.Used).entries.size)
    }

    // Plan 8E: the store's own facts items never come from outside.
    @Test
    fun aFactsItemIsNeverStagedFromAnImportNorSavedInTheEditor() = runTest {
        val facts = FactsFormat.write(listOf(StoredFact("a", "b", FactWord.FACT, 0)))

        assertTrue(runCatching { store.stage("x.zip", listOf(StagedFile(FACTS, facts))) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(ChangeResult.BadPath, store.save(OwnEdit(null, FACTS, "{}", null)))
        assertEquals(emptyList<ItemSummary>(), store.view().items)
    }

    // Spec 22.3.4: the owner's edit of a memory file in Kestrel's editor is his own revision, approved at once.
    @Test
    fun theOwnersEditOfAMemoryFileIsHisOwnApprovedRevision() = runTest {
        val done = store.save(OwnEdit(null, MEMORY, "- gate colour = blue\n", null)) as ChangeResult.Done

        val detail = store.itemDetail(done.item)!!
        assertEquals(ItemKind.MEMORY, detail.item.kind)
        assertEquals(Origin.OwnerEditor, detail.approved!!.origin)
    }

    // Plan 8E: a revision of Kestrel's own is private when its caller says so, however clean its bytes are.
    @Test
    fun aKestrelRevisionIsPrivateWhenItsCallerSaysSo() = runTest {
        val done = store.commitKestrel(OwnEdit(null, MEMORY, "- gate colour = blue\n", null), Privacy.PRIVATE, LineOrigin.OWNER) as ChangeResult.Done

        val revision = store.itemDetail(done.item)!!.approved!!
        assertEquals(Origin.Kestrel, revision.origin)
        assertTrue(revision.private)
        assertFalse(store.approvedFile(done.item)!!.passes)
    }

    // Plan 8E: an item's kind follows its path, which the commit reads, so that a memory file is never an instructions item.
    @Test
    fun eachItemsKindFollowsItsPath() = runTest {
        store.save(OwnEdit(null, ALWAYS, "Answer in English.\n", null))
        store.save(OwnEdit(null, MEMORY, "- a = b\n", null))

        assertEquals(mapOf(ALWAYS to ItemKind.INSTRUCTIONS, MEMORY to ItemKind.MEMORY), store.view().items.associate { it.path to it.kind })
        assertEquals(ItemKind.FACTS, ItemKinds.ofPath(FACTS))
        assertNull(ItemKinds.ofPath("skills/x.md"))
    }

    // Plan 8F: each file of a skill folder has its kind, which a change of path never changes: a SKILL.md never becomes a
    // routine, and a skill's other file never becomes its SKILL.md.
    @Test
    fun aSkillsFilesKeepTheirKinds() = runTest {
        assertEquals(ItemKind.SKILL, ItemKinds.ofPath("skills/a/SKILL.md"))
        assertEquals(ItemKind.ROUTINE, ItemKinds.ofPath("skills/a/routine.json"))
        assertEquals(ItemKind.SKILL_FILE, ItemKinds.ofPath("skills/a/references/x.md"))
        val skill = store.save(OwnEdit(null, "skills/a/SKILL.md", "---\nname: a\ndescription: d\n---\nx\n", null)) as ChangeResult.Done
        val file = store.save(OwnEdit(null, "skills/b/references/x.md", "Steps.\n", null)) as ChangeResult.Done

        assertEquals(ChangeResult.KindChanged, store.save(OwnEdit(skill.item, "skills/a/routine.json", "{}", skill.revision)))
        assertEquals(ChangeResult.KindChanged, store.save(OwnEdit(file.item, "skills/b/SKILL.md", "Steps.\n", file.revision)))
        assertEquals(
            mapOf("skills/a/SKILL.md" to ItemKind.SKILL, "skills/b/references/x.md" to ItemKind.SKILL_FILE),
            store.view().items.associate { it.path to it.kind },
        )
    }

    // Spec 22.5.6 (review): the owner's clean edit of a private item in Kestrel's editor keeps it private.
    @Test
    fun aCleanEditOfAPrivateItemKeepsItPrivate() = runTest {
        val converted = store.commitKestrel(OwnEdit(null, APP, "## Routes\n- tap \"Chats\"\n", null), Privacy.PRIVATE, LineOrigin.OWNER) as ChangeResult.Done

        val edited = store.save(OwnEdit(converted.item, APP, "## Routes\n- tap \"Calls\"\n", converted.revision)) as ChangeResult.Done

        assertTrue(store.itemDetail(edited.item)!!.approved!!.private)
        assertFalse(store.approvedFile(edited.item)!!.passes)
    }

    // Spec 22.5.6 (review): an approved candidate of an import or of the folder never makes a private item public.
    @Test
    fun anApprovedCandidateKeepsAPrivateItemPrivate() = runTest {
        val converted = store.commitKestrel(OwnEdit(null, APP, "## Routes\n- tap \"Chats\"\n", null), Privacy.PRIVATE, LineOrigin.OWNER) as ChangeResult.Done
        stage(file(APP, "## Routes\n- tap \"Search\"\n"))
        store.folder.apply("folder-1", listOf(FolderFinding.Changed(MEMORY, "- a = b\n".encodeToByteArray())), emptyList())
        store.commitKestrel(OwnEdit(null, MEMORY, "- a = c\n", null), Privacy.PRIVATE, LineOrigin.OWNER)

        for (pending in store.view().pending) assertTrue(store.approve(store.review(pending.id)!!.ref) is ChangeResult.Done)

        assertTrue(store.view().items.all { it.private })
        assertTrue(store.itemDetail(converted.item)!!.approved!!.private)
    }

    // Spec 22.5.6 (review): Kestrel's own change of a private item stays private; of a plain one, it follows the write gate.
    @Test
    fun kestrelsChangeInheritsThePrivacyOfTheItem() = runTest {
        val private = store.commitKestrel(OwnEdit(null, MEMORY, "- a = b\n", null), Privacy.PRIVATE, LineOrigin.OWNER) as ChangeResult.Done
        val plain = store.save(OwnEdit(null, TRAVEL, "Use the train.\n", null)) as ChangeResult.Done

        store.commitKestrel(OwnEdit(private.item, MEMORY, "- a = c\n", private.revision), Privacy.INHERIT, LineOrigin.OWNER)
        store.commitKestrel(OwnEdit(plain.item, TRAVEL, "Use the bus.\n", plain.revision), Privacy.INHERIT, LineOrigin.OWNER)

        assertTrue(store.itemDetail(private.item)!!.approved!!.private)
        assertFalse(store.itemDetail(plain.item)!!.approved!!.private)
    }

    // Plan 8E: only the explicit publication makes a private item public, and only bytes that pass the gate; never a facts item.
    @Test
    fun onlyThePublicationMakesAPrivateItemPublic() = runTest {
        val clean = store.commitKestrel(OwnEdit(null, MEMORY, "- a = b\n", null), Privacy.PRIVATE, LineOrigin.OWNER) as ChangeResult.Done
        val secret = store.commitKestrel(OwnEdit(null, "memory/codes.md", "- card = 4111 1111 1111 1111\n", null), Privacy.PRIVATE, LineOrigin.OWNER) as ChangeResult.Done
        val facts = store.writing { it.commit(null, FACTS, FactsFormat.write(listOf(StoredFact("a", "b", FactWord.FACT, 0))), Origin.Conversion("facts"), Privacy.PRIVATE, LineOrigin.OWNER) }

        val published = store.publish(clean.item, clean.revision)

        assertTrue(published is PublishResult.Done)
        assertFalse(store.itemDetail(clean.item)!!.approved!!.private)
        assertTrue(store.approvedFile(clean.item)!!.passes)
        assertTrue(store.publish(secret.item, secret.revision) is PublishResult.Gate)
        assertEquals(PublishResult.StoreOnly, store.publish(facts.item, facts.revision))
        assertEquals(PublishResult.Changed, store.publish(clean.item, clean.revision))
    }

    // Review round 2: Undo after the conversion keeps the item private: the owner's earlier, public revision comes back as a
    // private revision, so that no export, share or folder takes it; Undo stays one level deep.
    @Test
    fun undoAfterAConversionKeepsTheItemPrivate() = runTest {
        val own = store.save(OwnEdit(null, APP, "## Routes\n- tap \"Chats\"\n", null)) as ChangeResult.Done
        assertFalse(store.itemDetail(own.item)!!.approved!!.private)
        val converted = store.writing { write ->
            write.commit(write.read.item(own.item), APP, "## Routes\n- tap \"Chats\" (version 1.0, en-US)\n".encodeToByteArray(), Origin.Conversion("route-notes"), Privacy.PRIVATE, LineOrigin.OWNER)
        }

        val undone = store.undo(own.item, converted.revision) as ChangeResult.Done

        val approved = store.itemDetail(own.item)!!.approved!!
        assertTrue(approved.private)
        assertEquals("## Routes\n- tap \"Chats\"\n", store.itemDetail(own.item)!!.text)
        assertNotEquals(own.revision, undone.revision)
        assertFalse(store.view().items.single().canUndo)
        assertFalse(store.approvedFile(own.item)!!.passes)
        assertTrue(ZipExport.plan(store.approvedFiles()).included.none { it.path == APP })
    }

    // Plan 8E, Task 3's review (I1): a save that would give an item a path of another kind is refused with its reason, and
    // nothing is stored.
    @Test
    fun aSaveThatWouldChangeAnItemsKindIsRefused() = runTest {
        val created = store.save(OwnEdit(null, TRAVEL, "Use the train.\n", null)) as ChangeResult.Done

        assertEquals(ChangeResult.KindChanged, store.save(OwnEdit(created.item, MEMORY, "- a = b\n", created.revision)))
        assertEquals(ChangeResult.KindChanged, store.commitKestrel(OwnEdit(created.item, MEMORY, "- a = b\n", created.revision), Privacy.PRIVATE, LineOrigin.OWNER))

        assertEquals(listOf(TRAVEL to created.revision), store.view().items.map { it.path to it.approved })
        assertEquals(ItemKind.INSTRUCTIONS, store.itemDetail(created.item)!!.item.kind)
    }

    // Plan 8E, Task 3's review (I1): an approval and an undo keep the same rule, for an item whose row has a kind that its
    // path does not make (a row of another version).
    @Test
    fun anApprovalOrAnUndoThatWouldChangeAnItemsKindIsRefused() = runTest {
        val first = store.save(OwnEdit(null, TRAVEL, "Use the train.\n", null)) as ChangeResult.Done
        val second = store.save(OwnEdit(first.item, TRAVEL, "Use the bus.\n", first.revision)) as ChangeResult.Done
        stage(file(TRAVEL, "Use the boat.\n"))
        store.writing { write -> write.tables.putItem(write.read.itemRow(write.read.item(first.item)!!.withKind(ItemKind.MEMORY))) }

        assertEquals(ChangeResult.KindChanged, store.approve(ref(TRAVEL)))
        assertEquals(ChangeResult.KindChanged, store.undo(first.item, second.revision))

        assertEquals(TRAVEL to second.revision, store.itemDetail(first.item)!!.item.let { it.path to it.approved })
        assertEquals(1, store.view().pending.size)
    }

    private fun Item.withKind(kind: ItemKind) = Item(id, kind, state, changedMillis, path, approved, previous, folder)

    // Spec 22.3.4, 22.6.4 and 22.6.5 (plan 8F): the review shows a skill's notices, against its approved SKILL.md and with
    // the folder's files that its approval would leave (the active ones and its own import's, not another import's), and a
    // routine's steps.
    @Test
    fun theReviewShowsASkillsAndARoutinesNotices() = runTest {
        val head = "---\nname: photos\ndescription: Photos.\nallowed-tools: Bash\nmetadata:\n  version: \"%s\"\n---\nSteps.\n"
        store.save(OwnEdit(null, PHOTOS, head.format("1.2"), null))
        store.save(OwnEdit(null, "skills/photos/references/a.md", "A.\n", null))
        stage(file("skills/photos/references/other.md", "Other.\n"), name = "other.zip")
        val routine = Routine("Viber late", listOf("tell {contact} late"), listOf(Slot("contact", SlotType.CONTACT)), listOf(RoutineStep("back")), 1L)
        stage(
            file(PHOTOS, head.format("1.3")),
            file("skills/photos/scripts/run.sh", "echo\n"),
            StagedFile("skills/photos/routine.json", RoutineFormat.write(routine)),
            name = "photos.zip",
        )
        val pending = store.view().pending

        val skill = store.review(pending.single { it.path == PHOTOS }.id)!!
        val steps = store.review(pending.single { it.path.endsWith("routine.json") }.id)!!

        assertEquals(
            listOf(Notice.SkillFiles(listOf("references/a.md", "routine.json", "scripts/run.sh")), Notice.AllowedTools(listOf("Bash")), Notice.Version("1.2", "1.3"), Notice.Scripts),
            skill.notices.takeLast(4),
        )
        assertEquals(Notice.RoutineSteps(RoutineText.steps(routine)), steps.notices.last())
    }

    // Plan 8E: a new revision keeps the usage of each line that it still holds, and a deleted item's goes with it.
    @Test
    fun aNewRevisionKeepsTheUsageOfItsLinesAndADeletedItemsGoesWithIt() = runTest {
        val first = store.save(OwnEdit(null, APP, "## Routes\n- tap \"A\"\n- tap \"B\"\n", null)) as ChangeResult.Done
        store.writing { write ->
            UseRows.putEntry(write.tables, "u1", EntryUsage(first.item, UseRows.lineFingerprint("- tap \"A\""), Provenance.LEARNED, 2, 1))
            UseRows.putEntry(write.tables, "u2", EntryUsage(first.item, UseRows.lineFingerprint("- tap \"B\""), Provenance.LEARNED, 2, 0))
        }

        val second = store.save(OwnEdit(first.item, APP, "## Routes\n- tap \"A\"\n", first.revision)) as ChangeResult.Done

        assertEquals(setOf("u1"), store.reading { UseRows.entries(it.tables) }.keys)
        assertTrue(store.delete(second.item, second.revision))
        store.commandEnded(store.pin())
        assertEquals(emptyMap<String, EntryUsage>(), store.reading { UseRows.entries(it.tables) })
    }

    // Plan 8E: each transaction reads the store's clock once, and every row that it stamps has that one time: an edit, a
    // staging of several files, an approval that commits and one that deletes, an Undo that leaves a path and approves,
    // a publication and a scan's staging.
    @Test
    fun eachTransactionReadsTheClockOnceAndStampsItsRowsWithThatTime() = runTest {
        var reads = 0L
        val counted = testStore(CustomizationContext.Owner, rows, { ++reads * 1_000L }, { "id${++ids}" })
        suspend fun <T> once(block: suspend () -> T): Pair<T, Long> {
            val before = reads
            val result = block()
            assertEquals("clock reads", 1L, reads - before)
            return result to reads * 1_000L
        }
        suspend fun itemChanged(item: String) = rows.read { it.item(item)!!.changedMillis }
        suspend fun revisionMade(revision: String) = rows.read { it.revision(revision)!!.createdMillis }
        suspend fun shown(path: String) = counted.view().pending.first { it.path == path }.let { counted.review(it.id)!!.ref }
        val text = "---\ndescription: a\n---\n"

        val (saved, savedAt) = once { counted.save(OwnEdit(null, TRAVEL, "${text}A\n", null)) as ChangeResult.Done }
        assertEquals(savedAt to savedAt, itemChanged(saved.item) to revisionMade(saved.revision))
        val (staged, stagedAt) = once { counted.stage("trips.zip", listOf(file(TRAVEL, "${text}B\n"), file(OTHER, "${text}C\n"))) }
        assertEquals(listOf(stagedAt, stagedAt), rows.read { tables -> tables.candidates().map { it.createdMillis } })
        val travel = shown(TRAVEL)
        val other = shown(OTHER)
        val (changed, changedAt) = once { counted.approve(travel) as ChangeResult.Done }
        assertEquals(changedAt to changedAt, itemChanged(changed.item) to revisionMade(changed.revision))
        val (all, allAt) = once { counted.approveAll(staged.importId, listOf(other)).single() as ChangeResult.Done }
        assertEquals(allAt to allAt, itemChanged(all.item) to revisionMade(all.revision))
        val (renamed, _) = once { counted.save(OwnEdit(changed.item, THIRD, "${text}D\n", changed.revision)) as ChangeResult.Done }
        val (_, undoneAt) = once { counted.undo(renamed.item, renamed.revision) as ChangeResult.Done }
        assertEquals(undoneAt, itemChanged(renamed.item))
        val (kestrels, _) = once { counted.commitKestrel(OwnEdit(null, MEMORY, "- a = b\n", null), Privacy.PRIVATE, LineOrigin.OWNER) as ChangeResult.Done }
        val (published, publishedAt) = once { counted.publish(kestrels.item, kestrels.revision) as PublishResult.Done }
        assertEquals(publishedAt to publishedAt, itemChanged(kestrels.item) to revisionMade(published.revision))
        val (_, scannedAt) = once { counted.folder.apply("folder", listOf(FolderFinding.Deleted(all.item, OTHER)), emptyList()) }
        assertEquals(listOf(scannedAt), rows.read { tables -> tables.candidates().map { it.createdMillis } })
        val deletion = shown(OTHER)
        val (_, deletedAt) = once { counted.approve(deletion) as ChangeResult.Deleted }
        assertEquals(deletedAt, itemChanged(all.item))
    }

    // Plan 8H, Task 12 (on kestrel-api37, 378 deleted items held a command's end in one transaction for 12 s): a command's
    // end lets go of every deleted item that no open pin names, with the usage rows that a run recorded for it by a pinned
    // revision after its deletion, by one read of the usage rows, however many items go, because each read decrypts every
    // row; another item's rows stay.
    @Test
    fun aCommandsEndDropsTheDeletedItemsUsageRowsByOneReadOfTheUsageRows() = runTest {
        val counting = UsageReadsCounted(rows)
        val store = testStore(CustomizationContext.Owner, counting, { now }, { "id${++ids}" })
        val deleted = listOf(TRAVEL, OTHER, THIRD).map { store.save(OwnEdit(null, it, "---\ndescription: a\n---\nA\n", base = null)) as ChangeResult.Done }
        val kept = store.save(OwnEdit(null, ALWAYS, "Answer in English.\n", base = null)) as ChangeResult.Done
        val pin = store.pin()
        deleted.forEach { assertTrue(store.delete(it.item, it.revision)) }
        rows.write { tables -> (deleted + kept).forEach { UseRows.putItem(tables, "usage-${it.item}", ItemUsage(it.item, Provenance.OWNER, uses = 1)) } }
        counting.reads = 0

        assertEquals(6, store.commandEnded(pin))

        assertEquals(1, counting.reads)
        assertEquals(setOf("usage-${kept.item}"), rows.read(UseRows::items).keys)
    }

    // Plan 8H, Task 12: the deletion of a skill folder drops its members' usage rows by one read of the usage rows, however
    // many members it has.
    @Test
    fun aSkillFoldersDeletionDropsItsMembersUsageRowsByOneReadOfTheUsageRows() = runTest {
        val counting = UsageReadsCounted(rows)
        val store = testStore(CustomizationContext.Owner, counting, { now }, { "id${++ids}" })
        val members = listOf(PHOTOS to "---\nname: photos\ndescription: Photos.\n---\nSteps.\n", PHOTOS_NOTES to "Notes.\n", PHOTOS_MORE to "More.\n")
            .map { (path, text) -> store.save(OwnEdit(null, path, text, base = null)) as ChangeResult.Done }
        val kept = store.save(OwnEdit(null, ALWAYS, "Answer in English.\n", base = null)) as ChangeResult.Done
        rows.write { tables -> (members + kept).forEach { UseRows.putItem(tables, "usage-${it.item}", ItemUsage(it.item, Provenance.OWNER, uses = 1)) } }
        counting.reads = 0

        assertTrue(store.skills.deleteSkill("photos", members.associate { it.item to it.revision }, emptyMap()))

        assertEquals(1, counting.reads)
        assertEquals(setOf("usage-${kept.item}"), rows.read(UseRows::items).keys)
    }

    // Plan cln-99 (on kestrel-api37, 378 deleted items made each command's end decrypt every item and every revision, about
    // 5 s): a command's end decides from the plain columns which deleted items go and which revisions an item no longer
    // holds, reads the revisions' table once, decrypts only the active items and no revision, and lets go of the same
    // rows as before: the deleted items that no open pin names with their revisions, and each active item's revisions
    // that are neither approved, previous nor pinned.
    @Test
    fun aCommandsEndDecryptsOnlyTheActiveItemsAndReadsEachTableOnce() = runTest {
        val first = store.save(OwnEdit(null, TRAVEL, "---\ndescription: a\n---\nA\n", base = null)) as ChangeResult.Done
        val second = store.save(OwnEdit(first.item, TRAVEL, "---\ndescription: a\n---\nB\n", base = first.revision)) as ChangeResult.Done
        val held = store.save(OwnEdit(null, OTHER, "---\ndescription: o\n---\nO\n", base = null)) as ChangeResult.Done
        val open = store.pin()
        val third = store.save(OwnEdit(first.item, TRAVEL, "---\ndescription: a\n---\nC\n", base = second.revision)) as ChangeResult.Done
        val gone = (1..5).map { store.save(OwnEdit(null, "instructions/gone$it.instructions.md", "---\ndescription: g\n---\nG\n", base = null)) as ChangeResult.Done }
        val pin = store.pin()
        (gone + held).forEach { assertTrue(store.delete(it.item, it.revision)) }
        rows.reads.reset()

        // TRAVEL's first revision, and each of the five deleted items with its one revision.
        assertEquals(1 + 5 * 2, store.commandEnded(pin))

        assertEquals(1, rows.reads.itemPayloads)
        assertEquals(0, rows.reads.revisionPayloads)
        assertEquals(1, rows.reads.revisionLists)
        assertEquals(1, rows.reads.usageLists)
        val heads = rows.read { tables -> tables.itemHeads().map { it.id }.toSet() to tables.revisionHeads().map { it.id }.toSet() }
        assertEquals(setOf(first.item, held.item) to setOf(second.revision, third.revision, held.revision), heads)
        assertEquals(1 + 1, store.commandEnded(open))
        assertEquals(setOf(first.item) to setOf(second.revision, third.revision), rows.read { tables -> tables.itemHeads().map { it.id }.toSet() to tables.revisionHeads().map { it.id }.toSet() })
    }

    // Plan cln-99: a command's end lets go of a deleted item whose payload fails its check like any other deleted item,
    // with its revisions and its usage rows, because it decides from the plain columns; before, it could not decode the
    // item, which then stayed for good.
    @Test
    fun aCommandsEndLetsGoOfADeletedItemWhosePayloadFailsItsCheck() = runTest {
        val first = store.save(OwnEdit(null, TRAVEL, "---\ndescription: a\n---\nA\n", base = null)) as ChangeResult.Done
        val second = store.save(OwnEdit(first.item, TRAVEL, "---\ndescription: a\n---\nB\n", base = first.revision)) as ChangeResult.Done
        val kept = store.save(OwnEdit(null, OTHER, "---\ndescription: o\n---\nO\n", base = null)) as ChangeResult.Done
        val pin = store.pin()
        assertTrue(store.delete(first.item, second.revision))
        rows.write { tables -> listOf(first, kept).forEach { UseRows.putItem(tables, "usage-${it.item}", ItemUsage(it.item, Provenance.OWNER, uses = 1)) } }
        rows.damage(first.item)

        assertEquals(1 + 2, store.commandEnded(pin))

        val heads = rows.read { tables -> tables.itemHeads().map { it.id }.toSet() to tables.revisionHeads().map { it.id }.toSet() }
        assertEquals(setOf(kept.item) to setOf(kept.revision), heads)
        assertEquals(setOf("usage-${kept.item}"), rows.read(UseRows::items).keys)
    }

    // Plan cln-99: a command's pin decrypts only the active items, whatever number of deleted items the store holds.
    @Test
    fun aCommandsPinDecryptsOnlyTheActiveItems() = runTest {
        val kept = listOf(TRAVEL, OTHER).map { store.save(OwnEdit(null, it, "---\ndescription: a\n---\nA\n", base = null)) as ChangeResult.Done }
        (1..5).map { store.save(OwnEdit(null, "instructions/gone$it.instructions.md", "---\ndescription: g\n---\nG\n", base = null)) as ChangeResult.Done }
            .forEach { assertTrue(store.delete(it.item, it.revision)) }
        rows.reads.reset()

        val pin = store.pin()

        assertEquals(kept.map { it.revision }.sorted(), pin.revisions)
        assertEquals(2, rows.reads.itemPayloads)
        assertEquals(0, rows.reads.revisionPayloads)
    }

    // Plan cln-99 (review of 8H's Task 12): an approval's commit follows its units' usage rows and makes the item's own row
    // the owner's, and reads the usage rows once for both; "Approve all" is one such transaction per candidate.
    @Test
    fun anApprovalReadsTheUsageRowsOnceAndApproveAllOncePerCandidate() = runTest {
        val staged = stage(file(TRAVEL, "---\ndescription: a\n---\n- A\n"), file(OTHER, "---\ndescription: b\n---\n- B\n"), file(THIRD, "---\ndescription: c\n---\n- C\n"))
        val (first, others) = store.view().pending.map { store.review(it.id)!!.ref }.let { it.first() to it.drop(1) }
        rows.reads.reset()

        assertTrue(store.approve(first) is ChangeResult.Done)
        assertEquals(1, rows.reads.usageLists)
        rows.reads.reset()
        assertTrue(store.approveAll(staged.importId, others).all { it is ChangeResult.Done })
        assertEquals(others.size, rows.reads.usageLists)
    }

    // The store's rows, counting a write's reads of every usage row.
    private class UsageReadsCounted(private val rows: MemoryRows) : CustomizationRows by rows {
        var reads = 0

        override suspend fun <T> write(block: (CustomizationTables) -> T): T = rows.write { tables ->
            block(
                object : CustomizationTables by tables {
                    override fun usages(): List<UsageRow> = tables.usages().also { reads++ }
                },
            )
        }
    }

    // Plan 8H's whole-plan review: a store made without the steps of a drafted group's owner refuses loudly to approve or
    // drop the group, and keeps it pending, instead of approving it without its owner's policy.
    @Test
    fun aStoreWithoutTheStepsOfADraftedGroupRefusesItsApprovalAndItsDrop() = runTest {
        val bare = CustomizationStore(CustomizationContext.Owner, MemoryRows(), { now }, emptyList(), { "b${++ids}" })
        val skill = "---\nname: mine\ndescription: Mine.\n---\nSteps.\n".encodeToByteArray()
        bare.writing { it.stage(null, Layout.skillPath("mine"), skill, "group", Origin.Drafted("Mine"), 0) }
        val candidate = bare.view().pending.single()
        val ref = bare.review(candidate.id)!!.ref

        assertTrue(runCatching { bare.approve(ref) }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { bare.dropImport("group") }.exceptionOrNull() is IllegalStateException)

        assertEquals(listOf(candidate.id), bare.view().pending.map { it.id })
        assertTrue(bare.view().items.isEmpty())
    }

    private companion object {
        const val ALWAYS = "instructions/kestrel-instructions.md"
        const val TRAVEL = "instructions/travel.instructions.md"
        const val OTHER = "instructions/other.instructions.md"
        const val THIRD = "instructions/third.instructions.md"
        const val MEMORY = "memory/owner.md"
        const val FACTS = "memory/converted.facts"
        const val APP = "instructions/apps/org.telegram.messenger.instructions.md"
        const val PHOTOS = "skills/photos/SKILL.md"
        const val PHOTOS_NOTES = "skills/photos/notes.md"
        const val PHOTOS_MORE = "skills/photos/references/more.md"
    }
}
