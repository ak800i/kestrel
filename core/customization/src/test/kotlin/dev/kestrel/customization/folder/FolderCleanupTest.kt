package dev.kestrel.customization.folder

import dev.kestrel.customization.testing.MemoryGrants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An evaluation session's folder's cleanup beside the owner's folder (main spec 22.9.1; plan 8D, review I5). */
class FolderCleanupTest {
    private val session = FolderTree("content://s", "external", "primary:Documents/KestrelEval/s1")
    private val grants = MemoryGrants(PersistedGrant(session.uri, read = true, write = true))
    private val ownership = FolderOwnership()
    private var owner: FolderRecord? = FolderRecord("owner-1", FolderTree("content://o", "external", "primary:Documents/Kestrel"))
    private var answer: suspend () -> Boolean? = { false }
    private val relations = object : TreeRelations {
        override suspend fun contains(parent: FolderTree, child: FolderTree): Boolean? = answer()
    }
    private val log = object : CleanupLog {
        var record = CleanupRecord()

        override suspend fun read(): CleanupRecord = record

        override suspend fun write(record: CleanupRecord) {
            this.record = record
        }
    }
    private val folder = object : DisposableFolder {
        var there: Boolean? = true
        var endBeforeDelete = false

        override suspend fun exists(): Boolean? = there

        override suspend fun delete(): Boolean {
            if (endBeforeDelete) {
                endBeforeDelete = false
                throw IllegalStateException("the process ended")
            }
            there = false
            return true
        }
    }
    private val cleanup = FolderCleanup(ownership, grants, relations, log, { owner }, { emptySet() })

    // The evidence of disjointness is recorded before the deletion; after a restart, a provider that no longer answers
    // for the folder still lets the step finish, because the owner's record is the same generation.
    @Test
    fun theEvidenceRecordedBeforeTheDeletionIsReusedForTheSameOwner() = runTest {
        folder.endBeforeDelete = true
        runCatching { cleanup.end(session, folder) }
        assertEquals(DisjointEvidence("owner-1"), log.record.evidence)
        answer = { null }

        val end = cleanup.end(session, folder)

        assertEquals(CleanupEnd.Done, end)
        assertEquals(false, folder.there)
        assertTrue(grants.persisted().isEmpty())
    }

    // An owner's folder chosen since the evidence is asked again; an unanswered check is never disjoint, so the folder and
    // the grant wait; a folder that is gone needs no ancestry at all.
    @Test
    fun anotherOwnerIsAskedAgainAndAnUnansweredCheckWaits() = runTest {
        log.record = CleanupRecord(evidence = DisjointEvidence("owner-1"))
        owner = FolderRecord("owner-2", FolderTree("content://o2", "external", "primary:Documents"))
        answer = { null }

        val waiting = cleanup.end(session, folder)
        folder.there = false
        val gone = cleanup.end(session, folder)

        assertEquals(CleanupEnd.Skipped(listOf(FolderCleanup.FOLDER, FolderCleanup.GRANT)), waiting)
        assertEquals(CleanupEnd.Done, gone)
        assertTrue(grants.persisted().isEmpty())
    }

    // The session's grant is never released while it is the owner's record's address, and the folder is not deleted.
    @Test
    fun aGrantThatIsTheOwnersIsNeverReleased() = runTest {
        owner = FolderRecord("owner-3", session)

        val end = cleanup.end(session, folder)

        assertEquals(CleanupEnd.Skipped(listOf(FolderCleanup.FOLDER, FolderCleanup.GRANT)), end)
        assertEquals(true, folder.there)
        assertEquals(listOf(session.uri), grants.persisted().map { it.uri })
    }

    // A change of the owner's folder waits for a cleanup that is checking it: both take the ownership's one lock.
    @Test
    fun theOwnersChoiceWaitsForACleanupInProgress() = runTest {
        val asked = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Boolean?>()
        answer = { asked.complete(Unit); gate.await() }
        var changed = false
        val ending = launch { cleanup.end(session, folder) }
        asked.await()
        val choosing = launch { ownership.exclusive { changed = true } }
        testScheduler.runCurrent()
        val changedDuringCleanup = changed

        gate.complete(false)
        ending.join()
        choosing.join()

        assertFalse(changedDuringCleanup)
        assertTrue(changed)
        assertEquals(false, folder.there)
    }
}
