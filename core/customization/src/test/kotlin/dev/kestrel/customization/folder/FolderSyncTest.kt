package dev.kestrel.customization.folder

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.WriteState
import dev.kestrel.customization.testing.MemoryFolder
import dev.kestrel.customization.testing.MemoryFolderSettings
import dev.kestrel.customization.testing.MemoryGrants
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sync's order, the folder's states, its status and Delete all's ignored files (main spec 22.4; plan 8D). */
class FolderSyncTest {
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, MemoryRows(), { 1_000L }, { "id${++ids}" })
    private val folder = MemoryFolder()
    private val grants = MemoryGrants(PersistedGrant(RECORD.tree.uri, read = true, write = true))
    private val settings = MemoryFolderSettings(FolderSetting(RECORD))
    private var now = 0L
    private val sync = FolderSync(store, settings, grants, { folder }, { now })

    private suspend fun item(path: String, text: String) = store.save(OwnEdit(null, path, text, null)) as ChangeResult.Done

    private fun onDemand(name: String, body: String) = "---\ndescription: $name\n---\n$body\n"

    // The skill folder [name]'s members as the Skills tab shows them (SkillFolder.members), which a deletion checks.
    private suspend fun members(name: String) = store.skills.folders().single { it.name == name }.members

    // Spec 22.4.2's states: none, revoked, read-only (it stages and publishes nothing) and ready.
    @Test
    fun theStateFollowsTheRecordTheGrantAndTheFolder() = runTest {
        item(A, onDemand("a", "One."))
        folder.put(B, onDemand("b", "New."))
        val none = FolderSync(store, MemoryFolderSettings(), grants, { folder }, { now }).sync()
        grants.revoke(RECORD.tree.uri)
        val revoked = sync.sync()
        grants.take(RECORD.tree.uri, read = true, write = false)
        val readOnly = sync.sync()
        val pathsWhileReadOnly = folder.paths()
        grants.take(RECORD.tree.uri, read = true, write = true)
        val ready = sync.sync()

        assertEquals(listOf(FolderState.NONE, FolderState.REVOKED, FolderState.READ_ONLY, FolderState.READY), listOf(none, revoked, readOnly, ready).map { it.state })
        assertEquals(1, readOnly.staged)
        assertEquals(listOf(B), pathsWhileReadOnly)
        assertTrue(A in folder.paths() && Layout.README in folder.paths())
        assertEquals(FolderState.READY, settings.value.state)
    }

    // Spec 22.4.2 and 22.4.3: a failure backs off from 1 minute, an hour of failures is said, a missing folder is missing.
    @Test
    fun anUnreachableFolderBacksOffAndAMissingOneIsMissing() = runTest {
        folder.failure = FolderFailure.Unavailable()
        val first = sync.sync()
        now += 59_000
        val waiting = sync.sync()
        now += 1_000
        val second = sync.sync()
        now = 61 * 60_000L
        sync.sync()
        val unreachable = sync.status().unreachable
        folder.failure = FolderFailure.Missing()
        now += 60 * 60_000L
        val missing = sync.sync()
        folder.failure = null
        val back = sync.sync()

        assertEquals(FolderState.UNAVAILABLE, first.state)
        assertTrue(waiting.waited)
        assertEquals(FolderState.UNAVAILABLE, second.state)
        assertTrue(unreachable)
        assertEquals(FolderState.MISSING, missing.state)
        assertEquals(FolderState.READY, back.state)
        assertEquals(FolderHealth(), settings.value.health)
    }

    // Spec 22.4.5: a new or recovered folder is scanned first: files equal to an approved revision are in sync, other files
    // become candidates; then the items without a file get new documents, and an item whose file differs gets a copy.
    @Test
    fun aNewFolderIsScannedFirstAndThenPublishedInto() = runTest {
        val inSync = onDemand("a", "In sync.")
        item(A, inSync)
        item(B, onDemand("b", "Without a file."))
        item(C, onDemand("c", "Approved."))
        folder.put(A, inSync)
        folder.put(C, onDemand("c", "The owner's own."))
        folder.put(D, onDemand("d", "New."))

        val first = sync.sync()
        val second = sync.sync()

        assertEquals(2, first.staged)
        assertEquals(setOf(C, D), store.view().pending.map { it.path }.toSet())
        assertEquals(onDemand("b", "Without a file."), folder.text(B))
        assertEquals(onDemand("c", "Approved."), folder.text(Layout.copyPath(C)))
        assertEquals(onDemand("c", "The owner's own."), folder.text(C))
        assertEquals(0, second.staged + second.written)
    }

    // Fix round after Task 9, D: the write's read-back is a read of the file at the item's path, which the cursor keeps, so
    // the status says that the file holds the approved version right after the sync that published it, before any scan
    // has listed the file; the next scan reads it again, because the read-back knew no time.
    @Test
    fun aFileThatTheSyncJustWroteHoldsItsVersionAtOnce() = runTest {
        val a = item(A, onDemand("a", "One."))

        sync.sync()

        assertEquals(onDemand("a", "One."), folder.text(A))
        assertEquals(Holding.InFile, sync.status().holdings[a.item])
        assertEquals(null, settings.cursor().of(RECORD.id).files.getValue(A).modified)
    }

    // Spec 22.4.5: the screen shows which file holds each item's approved revision, and the files that Kestrel does not use.
    @Test
    fun theStatusNamesWhichFileHoldsEachApprovedRevision() = runTest {
        val a = item(A, onDemand("a", "One."))
        val c = item(C, onDemand("c", "One."))
        val secret = item(B, onDemand("b", "The code is 483920."))
        folder.put(C, onDemand("c", "The owner's own."))
        folder.put(".stfolder/marker", "x")
        sync.sync()
        sync.sync()
        val inCopy = sync.status().holdings
        store.save(OwnEdit(c.item, C, onDemand("c", "Two."), c.revision))
        sync.sync()

        val status = sync.status()

        assertEquals(Holding.InFile, inCopy[a.item])
        assertEquals(Holding.InCopy(Layout.copyPath(C)), inCopy[c.item])
        assertEquals(Holding.OlderCopy(Layout.copyPath(C)), status.holdings[c.item])
        assertEquals(Holding.StoreOnly, status.holdings[secret.item])
        assertEquals(listOf(NotUsedFile(".stfolder", NotUsedKind.HIDDEN)), status.notUsed)
    }

    // Spec 22.3.8: after "Delete all customizations", every file that is in the folder at that moment is ignored, and the
    // next scan reads every file again, because what it knew went with the items.
    @Test
    fun deleteAllIgnoresEveryFileThatIsInTheFolderThen() = runTest {
        item(A, onDemand("a", "One."))
        folder.put(D, onDemand("d", "New."))
        sync.sync()
        sync.sync()
        assertTrue(store.view().pending.isNotEmpty())

        val erased = sync.deletingAll { store.deleteAll() }
        val reads = folder.reads
        sync.sync()
        val readAgain = folder.reads - reads
        val afterDelete = store.view().pending
        folder.put(E, onDemand("e", "After."))
        sync.sync()

        assertTrue(erased)
        assertEquals(null, settings.value.deleting)
        assertEquals(2, readAgain)
        assertTrue(afterDelete.isEmpty())
        assertEquals(listOf(E), store.view().pending.map { it.path })
    }

    // Review I3: Delete all while a scan is suspended in its read: it waits for the scan's end, takes the folder's files
    // after it, and no candidate that the scan found comes back.
    @Test
    fun deleteAllDuringAScanWaitsForItAndNothingComesBack() = runTest {
        item(A, onDemand("a", "One."))
        folder.put(D, onDemand("d", "New."))
        val reading = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        folder.onRead = { path -> if (path == D && !reading.isCompleted) { reading.complete(Unit); go.await() } }
        val scan = launch { sync.sync() }
        reading.await()
        var erased = false
        val delete = launch { erased = sync.deletingAll { store.deleteAll() } }
        testScheduler.runCurrent()
        val erasedDuringScan = erased
        go.complete(Unit)
        scan.join()
        delete.join()
        sync.sync()

        assertFalse(erasedDuringScan)
        assertTrue(erased)
        assertTrue(store.view().pending.isEmpty() && store.view().items.isEmpty())
    }

    // Review I3: Delete all while the folder cannot be read erases the store and ignores every fingerprint that Kestrel
    // knows of its items, so that Kestrel's own copy is not offered back when the folder returns.
    @Test
    fun deleteAllWhileTheFolderIsUnavailableIgnoresWhatKestrelKnows() = runTest {
        item(A, onDemand("a", "One."))
        sync.sync()
        assertTrue(A in folder.paths())
        folder.failure = FolderFailure.Unavailable()

        val erased = sync.deletingAll { store.deleteAll() }
        folder.failure = null
        sync.sync()

        assertTrue(erased)
        assertTrue(store.view().items.isEmpty())
        assertTrue(store.view().pending.isEmpty())
    }

    // Review I3: a process that ends between the erasure and the ignored versions leaves the manifest in the folder's
    // setting, outside the erased key; the next sync installs it before it scans, so nothing is offered back.
    @Test
    fun aDeleteAllThatEndedAfterItsErasureIsFinishedByTheNextSync() = runTest {
        item(A, onDemand("a", "One."))
        folder.put(D, onDemand("d", "New."))
        sync.sync()
        sync.sync()
        assertTrue(store.view().pending.isNotEmpty())
        // What a process that ended between the erasure and the ignored versions leaves: the manifest in the folder's
        // setting, outside the erased key, and an erased store; and a provider that reports no metadata, so every file is read.
        settings.value = settings.value.copy(deleting = sync.manifest(RECORD))
        assertTrue(store.deleteAll())
        folder.metadata = false

        sync.sync()

        assertEquals(null, settings.value.deleting)
        assertTrue(store.view().pending.isEmpty())
    }

    // The whole-plan review, I1: a rename in the editor moves the item, and Kestrel never deletes or renames a file in the
    // folder, so the old file stays there with no item. The item leaves its old path by the store's one rule, so a scan
    // that reads every file again (a provider without metadata) offers the old file as nothing; the same for an undo
    // across a rename, which leaves the new path.
    @Test
    fun aRenameAndAnUndoAcrossItLeaveTheOldFileUnoffered() = runTest {
        val text = onDemand("a", "One.")
        val a = item(A, text)
        sync.sync()
        sync.sync()
        val renamed = store.save(OwnEdit(a.item, B, text, a.revision)) as ChangeResult.Done
        sync.sync()
        assertEquals(text, folder.text(A))
        assertEquals(text, folder.text(B))
        folder.metadata = false
        sync.sync()
        val afterRename = store.view().pending

        folder.metadata = true
        assertTrue(store.undo(a.item, renamed.revision) is ChangeResult.Done)
        sync.sync()
        folder.metadata = false
        sync.sync()

        assertEquals(emptyList<String>(), afterRename.map { it.path })
        assertEquals(A, store.view().items.single().path)
        assertEquals(emptyList<String>(), store.view().pending.map { it.path })
    }

    // Plan 8E (the second round of Task 11's review, M2): the owner's file in the folder is evidence of bytes outside the
    // store, kept with its item. A private revision of Kestrel's with the same bytes, as a conversion that merged every
    // route into his lines makes, still leaves his file unoffered at the old path after a rename, also once the folder's
    // revision is pruned.
    @Test
    fun theOwnersFileThatAPrivateRevisionMatchesStaysIgnoredAfterARenameOnceItsFolderRevisionIsPruned() = runTest {
        val own = onDemand("a", "The owner's.")
        folder.put(A, own)
        sync.sync()
        val fromFolder = store.approve(store.review(store.view().pending.single().id)!!.ref) as ChangeResult.Done
        val other = store.commitKestrel(OwnEdit(fromFolder.item, A, onDemand("a", "Kestrel's."), fromFolder.revision), Privacy.PRIVATE, LineOrigin.OWNER) as ChangeResult.Done
        val same = store.commitKestrel(OwnEdit(fromFolder.item, A, own, other.revision), Privacy.PRIVATE, LineOrigin.OWNER) as ChangeResult.Done
        store.commandEnded(store.pin())
        assertEquals(null, store.itemOfRevision(fromFolder.revision))

        assertTrue(store.save(OwnEdit(same.item, B, own, same.revision)) is ChangeResult.Done)
        folder.metadata = false
        sync.sync()

        assertEquals(own, folder.text(A))
        assertEquals(emptyList<String>(), store.view().pending.map { it.path })
    }

    // Plan 8E: a scan that reads a private item's approved bytes in the folder keeps them as the item's evidence, so that a
    // rename leaves that file unoffered, although no revision of the item came from the folder.
    @Test
    fun aPrivateItemsBytesThatAScanReadInTheFolderStayIgnoredAfterARename() = runTest {
        val text = onDemand("a", "Private.")
        val made = store.commitKestrel(OwnEdit(null, A, text, null), Privacy.PRIVATE, LineOrigin.OWNER) as ChangeResult.Done
        folder.put(A, text)
        sync.sync()
        assertEquals(emptyList<String>(), store.view().pending.map { it.path })

        assertTrue(store.save(OwnEdit(made.item, B, text, made.revision)) is ChangeResult.Done)
        folder.metadata = false
        sync.sync()

        assertEquals(emptyList<String>(), store.view().pending.map { it.path })
    }

    // Plan 8E: what Kestrel published for an item is evidence of bytes outside the store: when the item turned private and
    // is deleted, the published file stays unoffered.
    @Test
    fun aPublishedItemThatTurnedPrivateKeepsItsPublishedFileIgnoredWhenItIsDeleted() = runTest {
        val text = onDemand("a", "One.")
        val a = item(A, text)
        sync.sync()
        assertEquals(text, folder.text(A))
        val made = store.commitKestrel(OwnEdit(a.item, A, onDemand("a", "Private."), a.revision), Privacy.PRIVATE, LineOrigin.OWNER) as ChangeResult.Done

        assertTrue(store.delete(made.item, made.revision))
        folder.metadata = false
        sync.sync()

        assertEquals(text, folder.text(A))
        assertEquals(emptyList<String>(), store.view().pending.map { it.path })
    }

    // Review I3 and I4: deleting an item ignores the owner's edit of its copy that the provider named " (1)", so the next
    // scan offers nothing back.
    @Test
    fun deletingAnItemIgnoresItsEditedProviderRenamedCopy() = runTest {
        val a = item(A, onDemand("a", "One."))
        folder.put(A, onDemand("a", "The owner's."))
        folder.put(Layout.copyPath(A), "taken")
        sync.sync()
        sync.sync()
        store.view().pending.forEach { store.ignore(it.ref) }
        val renamed = folder.paths().single { it.endsWith(" (1).md") }
        folder.put(renamed, onDemand("a", "Edited in the copy."))
        sync.sync()
        assertTrue(store.view().pending.any { it.item == a.item })

        val deleted = sync.deletingItems(setOf(a.item)) { ignore -> store.delete(a.item, a.revision, ignore[a.item].orEmpty()) }
        // A provider that reports no metadata makes the next scan read every file again, so the ignored versions matter.
        folder.metadata = false
        sync.sync()

        assertTrue(deleted)
        assertTrue(store.view().pending.none { it.path == A })
    }

    // Review I4: the item's path is taken while Kestrel creates its document there, so the provider names it " (1)": the
    // document stays the item's by its id, the owner's file at the path is a change of the item, nothing is a new item,
    // and nothing is published twice.
    @Test
    fun aPathTakenDuringTheCreateKeepsTheDocumentWithItsItem() = runTest {
        val a = item(A, onDemand("a", "One."))
        val racing = object : FolderPort by folder {
            override suspend fun create(path: String, mime: String): Created {
                if (path == A) folder.put(A, onDemand("a", "The owner's own."))
                return folder.create(path, mime)
            }
        }
        val raced = FolderSync(store, settings, grants, { racing }, { now })

        raced.sync()
        val written = folder.paths().filter { it.startsWith("instructions/") }
        raced.sync()
        raced.sync()

        val document = store.folder.snapshot(RECORD.id).item(a.item)!!.record!!.document!!
        assertEquals(WriteState.WRITTEN, document.state)
        assertTrue(document.name!!.endsWith(" (1).md"))
        assertEquals(written, folder.paths().filter { it.startsWith("instructions/") })
        assertEquals(listOf(a.item), store.view().pending.map { it.item })
        assertEquals(1, store.view().items.size)
    }

    // Review I4: Kestrel's outstanding copy, renamed by the owner to another item's valid name and then edited: it stays the
    // first item's by its id, the edit is that item's candidate, no new item is made, and nothing is published again.
    @Test
    fun aRenamedOutstandingCopyStaysItsItemsAndItsEditIsThatItemsCandidate() = runTest {
        val a = item(A, onDemand("a", "One."))
        folder.put(A, onDemand("a", "The owner's."))
        sync.sync()
        sync.sync()
        store.view().pending.forEach { store.ignore(it.ref) }
        val copy = Layout.copyPath(A)
        assertTrue(copy in folder.paths())
        folder.move(copy, B)
        sync.sync()
        val afterRename = store.view().pending
        folder.put(B, onDemand("a", "Edited after the rename."), keepTime = false)
        sync.sync()

        assertTrue(afterRename.isEmpty())
        assertEquals(B, store.folder.snapshot(RECORD.id).item(a.item)!!.record!!.document!!.name)
        val pending = store.view().pending.single()
        assertEquals(a.item to A, pending.item to pending.path)
        assertEquals(1, store.view().items.size)
        assertFalse(copy in folder.paths())
    }

    // Review round 3, I3: an item whose outstanding copy the owner renamed to another item's valid name is deleted in
    // Kestrel; its document stays ignored by its identity, so a scan that reads every file again offers nothing at the new
    // name; the same after Delete all, also when a process's end left its manifest for the next sync.
    @Test
    fun aDeletedItemsRenamedCopyIsIgnoredByItsIdentityAfterADeletionAndDeleteAll() = runTest {
        suspend fun renamedCopy(): ChangeResult.Done {
            val a = item(A, onDemand("a", "One."))
            folder.put(A, onDemand("a", "The owner's."))
            sync.sync()
            sync.sync()
            store.view().pending.forEach { store.ignore(it.ref) }
            folder.move(Layout.copyPath(A), B)
            sync.sync()
            assertEquals(B, store.folder.snapshot(RECORD.id).item(a.item)!!.record!!.document!!.name)
            return a
        }
        val a = renamedCopy()
        assertTrue(sync.deletingItems(setOf(a.item)) { ignore -> store.delete(a.item, a.revision, ignore[a.item].orEmpty()) })
        folder.metadata = false
        sync.sync()
        val afterDeletion = store.view().pending.map { it.path }

        folder.metadata = true
        folder.delete(A)
        folder.delete(B)
        settings.value = settings.value.copy(ignored = emptyList())
        renamedCopy()
        settings.value = settings.value.copy(deleting = sync.manifest(RECORD))
        assertTrue(store.deleteAll())
        folder.metadata = false
        sync.sync()

        assertEquals(emptyList<String>(), afterDeletion)
        assertTrue(store.view().pending.none { it.path == B })
        assertTrue(settings.value.ignored.any { it.source == B })
    }

    // Plan 8F ("Changes to the design" 18): a scan that starts while a skill's deletion holds the sync's lock waits for it,
    // so it reads nothing of the folder before the deletion, and after it stages none of the members' bytes.
    @Test
    fun aScanThatStartsDuringASkillsDeletionWaitsAndStagesNoneOfItsMembers() = runTest {
        item(SKILL, skill("One."))
        item(STEPS, "Steps.\n")
        sync.sync()
        assertTrue(SKILL in folder.paths() && STEPS in folder.paths())
        val shown = members(SKILL_NAME)
        val inside = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        val deletion = launch {
            sync.deletingItems(shown.keys) { fingerprints ->
                inside.complete(Unit)
                go.await()
                store.skills.deleteSkill(SKILL_NAME, shown, fingerprints)
            }
        }
        inside.await()
        folder.metadata = false
        val reads = folder.reads
        val scan = launch { sync.sync() }
        testScheduler.runCurrent()
        val readDuringDeletion = folder.reads - reads
        go.complete(Unit)
        deletion.join()
        scan.join()
        sync.sync()

        assertEquals(0, readDuringDeletion)
        assertTrue(folder.reads > reads)
        assertTrue(store.view().items.isEmpty())
        assertEquals(emptyList<String>(), store.view().pending.map { it.path })
    }

    // Plan 8F ("Changes to the design" 18) and review round 3, I3: a skill's deletion ignores its members' copies by their
    // identity, a copy that the owner renamed and one that the provider numbered, so the next scan offers neither; a
    // deletion that the store refused puts the setting's ignored documents back as they were.
    @Test
    fun aSkillsDeletionIgnoresItsMembersRenamedAndNumberedCopiesAndARefusalPutsTheSettingBack() = runTest {
        val skill = item(SKILL, skill("One."))
        item(STEPS, "Steps.\n")
        folder.put(SKILL, skill("The owner's."))
        folder.put(STEPS, "The owner's steps.\n")
        folder.put(Layout.copyPath(SKILL), "taken")
        sync.sync()
        sync.sync()
        store.view().pending.forEach { store.ignore(it.ref) }
        val numbered = "skills/$SKILL_NAME/SKILL.kestrel (1).md"
        val renamed = "skills/$SKILL_NAME/references/renamed.md"
        assertTrue(numbered in folder.paths())
        folder.put(numbered, skill("Edited in the copy."))
        folder.move(Layout.copyPath(STEPS), renamed)
        sync.sync()
        val copies = listOf(folder.idOf(numbered), folder.idOf(renamed))
        val shown = members(SKILL_NAME)
        val before = settings.value.ignored

        val refused = sync.deletingItems(shown.keys) { fingerprints -> store.skills.deleteSkill(SKILL_NAME, shown + (skill.item to "r-gone"), fingerprints) }
        val afterRefusal = settings.value.ignored
        val deleted = sync.deletingItems(shown.keys) { fingerprints -> store.skills.deleteSkill(SKILL_NAME, shown, fingerprints) }
        folder.metadata = false
        sync.sync()

        assertFalse(refused)
        assertEquals(before, afterRefusal)
        assertTrue(deleted)
        assertTrue(copies.all { id -> settings.value.ignored.any { it.id == id } })
        assertTrue(numbered in folder.paths() && renamed in folder.paths())
        assertEquals(emptyList<String>(), store.view().pending.map { it.path })
    }

    // Spec 22.9.3's race: an approval during a scan. The scan's findings are staged against the approved revision at the
    // time of their transaction, and the publish reads a new snapshot, so the newly approved revision is published.
    @Test
    fun anApprovalDuringAScanIsStagedAgainstAndPublished() = runTest {
        val first = item(A, onDemand("a", "One."))
        sync.sync()
        folder.put(Layout.copyPath(A), onDemand("a", "The owner's change."))
        sync.sync()
        val candidate = store.view().pending.single()
        folder.onRead = { path -> if (path == A) store.approve(store.review(candidate.id)!!.ref) }
        folder.put(A, onDemand("a", "Another change."))

        sync.sync()

        val approved = store.view().items.single().approved
        assertFalse(approved == first.revision)
        val pending = store.view().pending.single()
        assertEquals(approved, pending.base)
        assertEquals(onDemand("a", "The owner's change."), folder.text(Layout.copyPath(A)))
    }

    // Spec 22.9.3's race: two candidates of one item approved one after the other; the second is shown again against the new base.
    @Test
    fun twoCandidatesOfOneItemApprovedOneAfterTheOtherRefuseTheSecond() = runTest {
        item(A, onDemand("a", "One."))
        sync.sync()
        sync.sync()
        folder.put(A, onDemand("a", "File's change."))
        folder.put(Layout.copyPath(A), onDemand("a", "Copy's change."))
        sync.sync()
        val refs = store.view().pending.map { store.review(it.id)!!.ref }

        val firstResult = store.approve(refs[0])
        val secondResult = store.approve(refs[1])

        assertTrue(firstResult is ChangeResult.Done)
        assertEquals(ChangeResult.Changed, secondResult)
        assertTrue(store.review(refs[1].id)!!.baseOutdated)
    }

    private companion object {
        val RECORD = FolderRecord("folder-1", FolderTree("tree", "provider", "root"))
        const val A = "instructions/a.instructions.md"
        const val B = "instructions/b.instructions.md"
        const val C = "instructions/c.instructions.md"
        const val D = "instructions/d.instructions.md"
        const val E = "instructions/e.instructions.md"
        const val SKILL_NAME = "photos"
        const val SKILL = "skills/photos/SKILL.md"
        const val STEPS = "skills/photos/references/steps.md"

        fun skill(body: String) = "---\nname: $SKILL_NAME\ndescription: Photos.\n---\n$body\n"
    }
}
