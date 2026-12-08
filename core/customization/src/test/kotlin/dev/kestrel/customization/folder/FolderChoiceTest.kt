package dev.kestrel.customization.folder

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Fingerprint
import dev.kestrel.customization.store.FolderFinding
import dev.kestrel.customization.store.FolderStaged
import dev.kestrel.customization.testing.MemoryFolder
import dev.kestrel.customization.testing.MemoryFolderSettings
import dev.kestrel.customization.testing.MemoryGrants
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The grant's checks before a new folder replaces the old one (main spec 22.4.2 and 22.9.1; plan 8D). */
class FolderChoiceTest {
    private val store = testStore(CustomizationContext.Owner, MemoryRows(), { 0L })
    private val folder = MemoryFolder()
    private val grants = MemoryGrants(PersistedGrant(OLD.tree.uri, read = true, write = true))
    private val settings = MemoryFolderSettings(FolderSetting(OLD, FolderState.READY))
    private var opened: FolderPort = folder
    private val sync = FolderSync(store, settings, grants, { opened }, { 0L })
    private var apart = emptyList<FolderTree>()
    private val relations = object : TreeRelations {
        override suspend fun contains(parent: FolderTree, child: FolderTree): Boolean? = child.root.startsWith(parent.root + "/")
    }
    private var ids = 0
    private val ownership = FolderOwnership()
    private val choice = FolderChoice(sync, settings, grants, { opened }, relations, { apart }, { emptySet() }, { "record-${++ids}" }, { ByteArray(it) { 7 } }, ownership)

    private fun pick(root: String, read: Boolean = true, write: Boolean = true, persistable: Boolean = true) =
        PickResult("content://$root", FolderTree("content://$root", "external", root), read, write, persistable)

    // The whole-plan review, M1: FolderOwnership's order puts the evaluation's sessions' lock before a context's sync lock,
    // and in a debug build the owner's folders to keep apart are read under the sessions' lock, so a choice reads them
    // under the ownership alone, while the sync's lock is free; a sync could not run then if it were held.
    @Test
    fun aChoiceReadsTheFoldersToKeepApartWhileTheSyncsLockIsFree() = runTest {
        var syncFree: Boolean? = null
        val readsApart = FolderChoice(
            sync, settings, grants, { opened }, relations,
            {
                syncFree = withTimeoutOrNull(1_000) { sync.exclusive { true } } ?: false
                listOf(FolderTree("content://primary:Documents/Other", "external", "primary:Documents/Other"))
            },
            { emptySet() }, { "r" }, { ByteArray(it) { 7 } }, ownership,
        )

        val chosen = readsApart.chosen(pick("primary:Documents/Kestrel"))

        assertTrue(chosen is Choice.Chosen)
        assertEquals(true, syncFree)
    }

    // Spec 22.4.2: only when all four pass is the new grant stored and the old one released; the probe goes.
    @Test
    fun aPickThatPassesTheFourChecksReplacesTheOldFolder() = runTest {
        val chosen = choice.chosen(pick("primary:Documents/Kestrel"))

        val record = (chosen as Choice.Chosen).record
        assertFalse(chosen.probeLeft)
        assertEquals(record, settings.value.record)
        assertEquals(ScanCursor(record.id), settings.scan)
        assertEquals(listOf("take content://primary:Documents/Kestrel", "release ${OLD.tree.uri}"), grants.calls)
        assertTrue(folder.paths().isEmpty())
    }

    // Spec 22.4.2, checks 1 and 2: no tree, or a result without read, write and persistable access, takes no grant.
    @Test
    fun aPickThatIsNoTreeOrLacksAFlagTakesNothing() = runTest {
        val noTree = choice.chosen(PickResult("content://doc", null, read = true, write = true, persistable = true))
        val readOnly = choice.chosen(pick("primary:Documents/Kestrel", write = false))

        assertEquals(listOf(Choice.Refused(GrantCheck.TREE), Choice.Refused(GrantCheck.FLAGS)), listOf(noTree, readOnly))
        assertEquals(emptyList<String>(), grants.calls)
        assertEquals(OLD, settings.value.record)
    }

    // Spec 22.4.2, check 2: a grant that the provider refuses, or that is not persisted with both, fails, and the new grant
    // is released while the old folder stays as it was.
    @Test
    fun aGrantThatIsNotPersistedWithReadAndWriteFails() = runTest {
        grants.refuse = true
        val refused = choice.chosen(pick("primary:Documents/A"))
        grants.refuse = false
        val narrowed = object : GrantPort by grants {
            override suspend fun persisted(): List<PersistedGrant> = grants.persisted().map { if (it.uri == OLD.tree.uri) it else it.copy(write = false) }
        }
        val readOnlyGrant = FolderChoice(sync, settings, narrowed, { opened }, relations, { apart }, { emptySet() }, { "r" }, { ByteArray(it) }, ownership)
            .chosen(pick("primary:Documents/B"))

        assertEquals(Choice.Refused(GrantCheck.PERSISTED), refused)
        assertEquals(Choice.Refused(GrantCheck.PERSISTED), readOnlyGrant)
        assertEquals(listOf(OLD.tree.uri), grants.persisted().map { it.uri })
        assertEquals(OLD, settings.value.record)
    }

    // Spec 22.4.2, checks 3 and 4: a folder that cannot create documents, cannot be listed, or loses the probe's bytes fails.
    @Test
    fun aFolderThatCannotCreateListOrKeepTheProbeFails() = runTest {
        folder.canCreate = false
        val create = choice.chosen(pick("primary:Documents/A"))
        folder.canCreate = true
        opened = object : FolderPort by folder {
            override suspend fun children(folderId: String?): List<FolderEntry> = throw FolderFailure.Unavailable()
        }
        val children = choice.chosen(pick("primary:Documents/B"))
        opened = folder
        folder.cutWrite = true
        val probe = choice.chosen(pick("primary:Documents/C"))

        assertEquals(listOf(GrantCheck.CREATE, GrantCheck.CHILDREN, GrantCheck.PROBE), listOf(create, children, probe).map { (it as Choice.Refused).check })
        assertEquals(listOf(OLD.tree.uri), grants.persisted().map { it.uri })
        assertEquals(OLD, settings.value.record)
    }

    // Task 7's review: Delete all's manifest that a process's end left is the old folder's pending work, so a choice of
    // another folder finishes it while the old record is still current, and the store keeps its ignored versions. The new
    // folder's setting starts clean: the old folder's ignored documents and its README write stay with the old folder.
    @Test
    fun aChoiceFinishesTheOldFoldersDeleteAllAndLeavesItsReadmeWriteBehind() = runTest {
        val bytes = "---\ndescription: a\n---\nA.\n".encodeToByteArray()
        val fingerprint = Fingerprint.of(bytes)
        val manifest = DeleteManifest(mapOf(A to listOf(fingerprint)), listOf(IgnoredDocument("doc-old", A, listOf(fingerprint))))
        settings.value = settings.value.copy(deleting = manifest, readme = ReadmeWrite("doc-readme"))

        val chosen = choice.chosen(pick("primary:Documents/Kestrel")) as Choice.Chosen

        assertEquals(FolderSetting(chosen.record), settings.value)
        assertEquals(FolderStaged(staged = 0, skipped = 1), store.folder.apply(chosen.record.id, listOf(FolderFinding.Changed(A, bytes)), emptyList()))
    }

    // Spec 22.4.2, check 4: a probe that Kestrel cannot delete is left with its hidden name, and the check still passes.
    @Test
    fun aProbeThatCannotBeDeletedStillPasses() = runTest {
        opened = object : FolderPort by folder {
            override suspend fun deleteProbe(probe: Probe): Boolean = false
        }

        val chosen = choice.chosen(pick("primary:Documents/Kestrel")) as Choice.Chosen

        assertTrue(chosen.probeLeft)
        assertTrue(folder.paths().single().startsWith(".kestrel-probe-"))
    }

    // Spec 22.9.1: a folder that must stay apart, the owner's for a session, refuses a pick that equals or holds it, before
    // any grant is taken or any probe written; and a pick of the folder in use keeps its record and never loses its grant.
    @Test
    fun aPickThatOverlapsAFolderThatMustStayApartIsRefusedFirst() = runTest {
        apart = listOf(OLD.tree)
        val same = choice.chosen(PickResult(OLD.tree.uri, OLD.tree, read = true, write = true, persistable = true))
        val holding = choice.chosen(pick("primary:Documents"))
        apart = emptyList()
        folder.canCreate = false
        val again = choice.chosen(PickResult(OLD.tree.uri, OLD.tree, read = true, write = true, persistable = true))

        assertEquals(listOf(Choice.Refused(GrantCheck.DISJOINT), Choice.Refused(GrantCheck.DISJOINT), Choice.Refused(GrantCheck.CREATE)), listOf(same, holding, again))
        assertEquals(listOf("take ${OLD.tree.uri}"), grants.calls)
        assertEquals(listOf(OLD.tree.uri), grants.persisted().map { it.uri })
        assertTrue(folder.paths().isEmpty())
        assertEquals(OLD, settings.value.record)
    }

    // Plan 8D: a choice records the grant that it takes before it takes it; when a process's end cut it off after the
    // take, the next start releases that grant and nothing else, and the folder in use stays.
    @Test
    fun aGrantThatACutOffChoiceTookIsReleasedAtTheNextStart() = runTest {
        val recorded = mutableListOf<String?>()
        val cutOff = object : GrantPort by grants {
            override suspend fun take(uri: String, read: Boolean, write: Boolean) {
                recorded += settings.value.taking
                grants.take(uri, read, write)
                throw IllegalStateException("the process ended")
            }
        }
        val cut = FolderChoice(sync, settings, cutOff, { opened }, relations, { apart }, { emptySet() }, { "r" }, { ByteArray(it) }, ownership)
        runCatching { cut.chosen(pick("primary:Documents/A")) }
        assertEquals(listOf(OLD.tree.uri, "content://primary:Documents/A"), grants.persisted().map { it.uri })

        choice.recover()

        assertEquals(listOf<String?>("content://primary:Documents/A"), recorded)
        assertEquals(listOf(OLD.tree.uri), grants.persisted().map { it.uri })
        assertEquals(null, settings.value.taking)
        assertEquals(OLD, settings.value.record)
    }

    // Review I5: the new record is stored in one write with the old grant to release; a process that ends before the
    // release leaves that record, and the next start releases the old grant and nothing else.
    @Test
    fun anOldGrantThatAProcessEndLeftIsReleasedAtTheNextStart() = runTest {
        var ended = false
        val ending = object : GrantPort by grants {
            override suspend fun release(uri: String) {
                if (uri == OLD.tree.uri && !ended) {
                    ended = true
                    throw IllegalStateException("the process ended")
                }
                grants.release(uri)
            }
        }
        val cut = FolderChoice(sync, settings, ending, { opened }, relations, { apart }, { emptySet() }, { "new" }, { ByteArray(it) { 7 } }, ownership)
        runCatching { cut.chosen(pick("primary:Documents/Kestrel")) }
        assertEquals("new" to listOf(OLD.tree.uri), settings.value.record?.id to settings.value.releasing)

        choice.recover()

        assertEquals(listOf("content://primary:Documents/Kestrel"), grants.persisted().map { it.uri })
        assertEquals(emptyList<String>(), settings.value.releasing)
    }

    // Review I5: a choice cancelled during its probe gives back the grant that it took and clears its record, and the
    // folder in use stays.
    @Test
    fun aCancelledChoiceGivesBackItsGrant() = runTest {
        val never = CompletableDeferred<Unit>()
        val probing = CompletableDeferred<Unit>()
        opened = object : FolderPort by folder {
            override suspend fun createProbe(bytes: ByteArray): Probe {
                probing.complete(Unit)
                never.await()
                return folder.createProbe(bytes)
            }
        }
        val job = launch { choice.chosen(pick("primary:Documents/A")) }
        probing.await()

        job.cancelAndJoin()

        assertEquals(listOf(OLD.tree.uri), grants.persisted().map { it.uri })
        assertEquals(null, settings.value.taking)
        assertEquals(OLD, settings.value.record)
    }

    // Review I5: two choices of two contexts (the owner's and a session's) that share the ownership's lock run one after
    // the other: the second takes no grant while the first is between its take and its record.
    @Test
    fun twoContextsChoicesRunOneAtATime() = runTest {
        val gate = CompletableDeferred<Unit>()
        val probing = CompletableDeferred<Unit>()
        opened = object : FolderPort by folder {
            override suspend fun createProbe(bytes: ByteArray): Probe {
                probing.complete(Unit)
                gate.await()
                return folder.createProbe(bytes)
            }
        }
        val otherGrants = MemoryGrants()
        val otherSettings = MemoryFolderSettings()
        val otherSync = FolderSync(store, otherSettings, otherGrants, { folder }, { 0L })
        val other = FolderChoice(otherSync, otherSettings, otherGrants, { folder }, relations, { emptyList() }, { emptySet() }, { "s" }, { ByteArray(it) { 7 } }, ownership)
        val first = launch { choice.chosen(pick("primary:Documents/A")) }
        probing.await()
        val second = launch { other.chosen(pick("primary:Documents/B")) }
        testScheduler.runCurrent()
        val takenMeanwhile = otherGrants.calls.toList()

        gate.complete(Unit)
        first.join()
        second.join()

        assertEquals(emptyList<String>(), takenMeanwhile)
        assertEquals(listOf("take content://primary:Documents/B"), otherGrants.calls)
    }

    private companion object {
        val OLD = FolderRecord("old", FolderTree("content://primary:Documents/Old", "external", "primary:Documents/Old"))
        const val A = "instructions/a.instructions.md"
    }
}
