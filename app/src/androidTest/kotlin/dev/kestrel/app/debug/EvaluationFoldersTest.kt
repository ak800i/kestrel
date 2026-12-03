package dev.kestrel.app.debug

import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.app.customization.folder.DocumentsPicker
import dev.kestrel.app.customization.folder.NoOwnerFolder
import dev.kestrel.app.customization.folder.TestFolders
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.customization.folder.Choice
import dev.kestrel.customization.folder.ExternalStorageIds
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.folder.GrantCheck
import dev.kestrel.customization.folder.PickResult
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.privacy.SessionStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * The evaluation's disposable folder beside an owner's folder (main spec 22.9.1's tests; plan 8D), on kestrel-api37 with
 * the picker tapped by the test. Where spec 22.9.1 says "with an owner's folder chosen", a second evaluation session stands
 * in for the owner (review round 3): its folder is a test folder that it chose through the production choice, and the
 * test's sessions keep it apart as they keep the owner's (`OwnerFolderAccess`). The owner's real folder, grants and store
 * are only read: their evidence is the same after each test as before it. A "restart" is a new [EvaluationSessions] over
 * the same files, as Kestrel's next process makes it, after the old registry let its storages go
 * ([EvaluationSessions.release]), as the process's end does. Every folder that a test makes is in its lease ([TestFolders]).
 */
@RunWith(AndroidJUnit4::class)
class EvaluationFoldersTest {
    // Review round 5, 1: the owner's folder unchosen, before anything else runs; his real folder is then only compared.
    @get:Rule(order = 0)
    val noOwnerFolder = NoOwnerFolder()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph = (context.applicationContext as KestrelApplication).graph
    private val folders = TestFolders(context)
    private val reports = mutableListOf<Pair<String, Throwable>>()
    private val report: (String, Throwable) -> Unit = { what, error -> synchronized(reports) { reports += what to error } }
    private val standIns = EvaluationSessions(context, EvaluationSessions.of(graph).owner, report)
    private var standIn: SessionFolder? = null
    private val owner = OwnerFolderAccess(graph.folderOwnership) { standIn?.record() }
    private var sessions = EvaluationSessions(context, owner, report)
    private val opened = mutableListOf<String>()
    private val standInIds = mutableListOf<String>()
    private lateinit var realOwner: OwnerFolderEvidence

    @Before
    fun startClean() {
        folders.start()
        realOwner = runBlocking { OwnerFolderEvidence.read(graph, context.contentResolver) }
        // Evidence that could not read the owner's whole folder proves nothing (review round 4, I3).
        assertTrue("the owner's real folder could not be read whole", realOwner.complete)
    }

    // Every close is tried, the stand-ins' too, and the lease's end runs whatever failed (review round 3, C3); the first
    // failure is reported after them all. The owner's real folder must be as it was.
    @After
    fun cleanUp() {
        val failures = mutableListOf<Throwable>()
        fun attempt(step: () -> Unit) = try {
            step()
        } catch (e: Throwable) {
            failures += e
        }
        try {
            opened.forEach { session -> attempt { runBlocking { sessions.close(session) } } }
            standInIds.forEach { session -> attempt { runBlocking { standIns.close(session) } } }
        } finally {
            attempt { folders.end() }
        }
        attempt {
            val after = runBlocking { OwnerFolderEvidence.read(graph, context.contentResolver) }
            assertTrue("the owner's real folder could not be read whole afterwards", after.complete)
            assertEquals(realOwner, after)
        }
        failures.firstOrNull()?.let { throw it }
    }

    // The stand-in owner's folder as the evaluation compares an owner's: complete, holding its record and "his" file.
    private fun standInState(): OwnerFolderEvidence = runBlocking { OwnerFolderEvidence.of(standIn!!.setting(), context.contentResolver) }.also {
        assertTrue(it.complete && it.record != null && it.grant == "rw" && it.files.any { file -> file.startsWith("$OWN ") })
    }

    // A test folder chosen by a second evaluation session, the stand-in owner, through the production choice, with a file
    // of "his", written while its sync is held, and then synced, so that the folder is settled before the test reads it.
    private fun standInFolder(path: String = folders.make()): String {
        val id = runBlocking { standIns.create(RoundOverrides.NONE) }.also { standInIds += it }
        val folder = runBlocking { standIns.folder(id)!! }
        val chosen = folders.pick(path) { pick -> folder.choice.chosen(pick!!) }
        assertTrue("$chosen", chosen is Choice.Chosen)
        runBlocking {
            folder.sync.exclusive {
                folders.shell("mkdir -p ${ShellFolders.quoted("$path/instructions")} && echo 'The owner wrote this.' > ${ShellFolders.quoted("$path/$OWN")}")
            }
            folder.sync.sync()
        }
        standIn = folder
        return path
    }

    private fun session(): String = runBlocking { sessions.create(RoundOverrides.NONE) }.also { opened += it }

    // A restart as Kestrel's next process makes it: this process's instances of the sessions' storages go first, as the
    // process's end takes them, and a new registry opens the same files.
    private fun restart() {
        runBlocking { sessions.release() }
        sessions = EvaluationSessions(context, owner, report)
    }

    // The session's own pick, by the script's way: the folder made by the shell, the hook's request, the picker started
    // for that request (adb's shell in the series, the test's own process here), and the picker's taps.
    private fun pickSessionFolder(session: String, cancel: Boolean = false): String {
        folders.make(SessionFolder.start(session))
        val asked = runBlocking { sessions.folder(session)!!.pick() }
        context.startActivity(PickerActivity.intent(context, asked))
        if (cancel) DocumentsPicker.cancel() else DocumentsPicker.use()
        assertTrue(VoiceTests.waitUntil(30_000) { runBlocking { sessions.folder(session)!!.pickState() } != "waiting" })
        return runBlocking { sessions.folder(session)!!.pickState() }
    }

    // Spec 22.9.1: with an owner's folder chosen, the session's picker runs, its folder is synced and published into, and
    // its end deletes its folder and releases its grant; the owner's folder, files and grant are unchanged.
    @Test
    fun aSessionsFolderBesideTheOwnersIsUsedAndEndedAlone() {
        standInFolder()
        val before = standInState()
        val session = session()
        runBlocking { sessions.open(session)!!.store.save(OwnEdit(null, "instructions/eval.instructions.md", "---\ndescription: e\n---\nEval.\n", null)) as ChangeResult.Done }

        assertEquals("chosen", pickSessionFolder(session))
        runBlocking { sessions.folder(session)!!.sync.sync() }
        assertTrue(folders.shell("cat ${ShellFolders.quoted("${SessionFolder.start(session)}/instructions/eval.instructions.md")}").contains("Eval."))
        val sessionUri = runBlocking { sessions.folder(session)!!.record()!!.tree.uri }
        val closed = runBlocking { sessions.close(session) }
        opened -= session

        assertEquals(SessionClose.Closed, closed)
        assertEquals("", folders.shell("ls -d ${ShellFolders.quoted(SessionFolder.start(session))} 2>/dev/null").trim())
        assertTrue(context.contentResolver.persistedUriPermissions.none { it.uri.toString() == sessionUri })
        assertEquals(before, standInState())
    }

    // Spec 22.9.1: a session's picker that is cancelled leaves the session without a folder, and nothing of the owner's changes.
    @Test
    fun aCancelledPickLeavesTheSessionWithoutAFolder() {
        standInFolder()
        val before = standInState()
        val session = session()

        assertEquals("cancelled", pickSessionFolder(session, cancel = true))
        assertEquals(null, runBlocking { sessions.folder(session)!!.record() })
        assertEquals(before, standInState())
    }

    // Spec 22.9.1: a restart with a session open keeps the session's folder, which the next process syncs and ends.
    @Test
    fun aRestartWithASessionOpenKeepsItsFolder() {
        standInFolder()
        val session = session()
        assertEquals("chosen", pickSessionFolder(session))

        restart()
        val record = runBlocking { sessions.folder(session)!!.record() }
        val state = runBlocking { sessions.folder(session)!!.sync.sync().state }

        assertTrue(record != null)
        assertEquals(FolderState.READY, state)
    }

    // Spec 22.9.1: an owner's folder under Documents/KestrelEval/ and a session's folder there too: the session runs and
    // cleans up, and the owner's folder, files and grant are unchanged, because a path proves nothing about who owns it.
    @Test
    fun anOwnersFolderUnderKestrelEvalIsTheOwnersLikeAnyOther() {
        standInFolder(folders.make("Documents/KestrelEval/KestrelTest-" + java.util.UUID.randomUUID().toString().take(8)))
        val before = standInState()
        val session = session()

        assertEquals("chosen", pickSessionFolder(session))
        assertEquals(SessionClose.Closed, runBlocking { sessions.close(session) })
        opened -= session

        assertEquals(before, standInState())
    }

    // Spec 22.9.1: a session's pick that contains the owner's folder, and one equal to it, are refused, and nothing of the
    // owner's is released or deleted.
    @Test
    fun aSessionsPickThatHoldsOrEqualsTheOwnersFolderIsRefused() {
        val outer = folders.make()
        val ownerPath = standInFolder(folders.make("$outer/owner"))
        val before = standInState()
        val holding = session()
        val equal = session()

        val holdingPick = folders.pick(outer) { pick -> sessions.folder(holding)!!.choice.chosen(pick!!) }
        val equalPick = folders.pick(ownerPath) { pick -> sessions.folder(equal)!!.choice.chosen(pick!!) }

        assertEquals(Choice.Refused(GrantCheck.DISJOINT), holdingPick)
        assertEquals(Choice.Refused(GrantCheck.DISJOINT), equalPick)
        assertEquals(before, standInState())
    }

    // Spec 22.9.1: a cleanup ended between its steps, and an owner's folder chosen meanwhile that overlaps the session's,
    // here the session's own folder, which the stand-in owner chose: after the restart, the overlapping steps are skipped
    // and reported, and the owner's grant and files are unchanged; once the stand-in is no longer the owner, the close ends.
    @Test
    fun anOverlappingOwnersFolderChosenDuringACleanupSkipsItsSteps() {
        val session = session()
        assertEquals("chosen", pickSessionFolder(session))
        // The close stopped right after its mark: the process ended before the folder's steps.
        runBlocking { sessions.kept(session)!!.markClosing() }
        standInFolder(SessionFolder.start(session))
        val before = standInState()

        restart()
        val finished = runBlocking { sessions.finishClosing() }
        val again = runBlocking { sessions.close(session) }

        assertEquals(0, finished)
        assertEquals(SessionClose.Partial(listOf(SessionFolder.FOLDER, SessionFolder.GRANT)), again)
        assertEquals(before, standInState())
        assertTrue(session in SessionStore.sessions(context))
        standIn = null
        assertEquals(SessionClose.Closed, runBlocking { sessions.close(session) })
        opened -= session
    }

    // Spec 22.9.1 (review I6): a close that ended right after the folder's deletion, before its checkpoint was stored: the
    // real close ran, through the session's own seam, and the next start's code path, finishClosing on a new registry as
    // DebugKestrelApplication runs it, ends the session. What it proves on the real provider: the provider revoked the
    // session's grant with the document that it deleted, so the resumed folder step finds no grant to reach the folder
    // with, and the close still ends (plan 8D, Task 10's device run). The reuse of the evidence of disjointness after a
    // restart is FolderCleanup's own rule, which its JVM test proves (FolderCleanupTest's
    // theEvidenceRecordedBeforeTheDeletionIsReusedForTheSameOwner).
    @Test
    fun aCleanupThatStoppedBetweenItsStepsIsFinishedAtTheNextStart() {
        val session = session()
        assertEquals("chosen", pickSessionFolder(session))
        val folder = runBlocking { sessions.folder(session)!! }
        val uri = runBlocking { folder.record()!!.tree.uri }
        runBlocking { folder.endAfter(SessionFolder.FOLDER) }

        val ended = runCatching { runBlocking { sessions.close(session) } }
        assertTrue(ended.isFailure)
        assertEquals("", folders.shell("ls -d ${ShellFolders.quoted(SessionFolder.start(session))} 2>/dev/null").trim())
        assertTrue(context.contentResolver.persistedUriPermissions.none { it.uri.toString() == uri })
        assertTrue(session in SessionStore.sessions(context))

        restart()
        val finished = runBlocking { sessions.finishClosing() }
        opened -= session

        assertEquals(1, finished)
        assertTrue(context.contentResolver.persistedUriPermissions.none { it.uri.toString() == uri })
        assertTrue(session !in SessionStore.sessions(context))
    }

    // The fix round after Task 11, I1 and M1, and plan 8D's final fix round: a partial close keeps the session's one
    // storage, and folderTrees still lists its folder, read through that storage; the close that ends the session, started
    // while a use holds that storage (it forgot the session's pick request, its first step, before the use is released),
    // ends after the use; then the session gate refuses that storage's next use. That the gate waits for the uses in flight
    // is SessionGateTest's proof on the JVM, not this test's.
    @Test
    fun aPartialCloseKeepsItsOneStorageAndTheCloseThatEndsItEndsAfterTheUseAndTheGateRefusesTheNext() {
        val session = session()
        assertEquals("chosen", pickSessionFolder(session))
        val folder = runBlocking { sessions.folder(session)!! }
        val tree = runBlocking { folder.record()!!.tree }
        val storage = runBlocking { sessions.kept(session)!! }
        standInFolder(SessionFolder.start(session))

        assertEquals(SessionClose.Partial(listOf(SessionFolder.FOLDER, SessionFolder.GRANT)), runBlocking { sessions.close(session) })
        assertSame(storage, runBlocking { sessions.kept(session) })
        assertTrue(tree in runBlocking { sessions.folderTrees() })
        assertSame(storage, runBlocking { sessions.kept(session) })

        val asked = runBlocking { folder.pick() }
        assertEquals(SessionFolder.start(session), DebugPicks.pending(asked.request, asked.generation))
        val order = mutableListOf<String>()
        val inUse = CountDownLatch(1)
        val release = CountDownLatch(1)
        val use = thread { runBlocking { storage.customizations.read { inUse.countDown(); release.await(); synchronized(order) { order += "use" } } } }
        assertTrue(inUse.await(30, TimeUnit.SECONDS))
        standIn = null
        val closed = AtomicReference<SessionClose?>()
        val ending = thread { closed.set(runBlocking { sessions.close(session) }.also { synchronized(order) { order += "close" } }) }
        assertTrue(VoiceTests.waitUntil(30_000) { DebugPicks.pending(asked.request, asked.generation) == null })
        release.countDown()
        ending.join(60_000)
        use.join(60_000)
        opened -= session

        assertEquals(SessionClose.Closed, closed.get())
        assertEquals(listOf("use", "close"), synchronized(order) { order.toList() })
        val refused = assertThrows(IllegalStateException::class.java) { runBlocking { storage.customizations.read { } } }
        assertEquals("This evaluation session's storage is closed", refused.message)
        assertFalse(session in SessionStore.sessions(context))
    }

    // The fix round after Task 11, M2, and plan 8D's final fix round: the start's own path, a new registry over the
    // sessions' files as DebugKestrelApplication builds it, finishes every close that a mark left, reports one that fails
    // by its classes, and still runs the next session's close: both sessions' folders went, each close stopped after its
    // deletion by the seam that its session's own storage holds, which the new registry's storage reads, and both failures
    // are reported.
    @Test
    fun theStartFinishesEveryCloseAndReportsOneThatFails() {
        val first = session()
        val second = session()
        assertEquals("chosen", pickSessionFolder(first))
        assertEquals("chosen", pickSessionFolder(second))
        for (session in listOf(first, second)) {
            runBlocking {
                sessions.folder(session)!!.endAfter(SessionFolder.FOLDER)
                sessions.kept(session)!!.markClosing()
            }
        }

        restart()
        val finished = runBlocking { sessions.finishClosing() }

        assertEquals(0, finished)
        for (session in listOf(first, second)) assertEquals("", folders.shell("ls -d ${ShellFolders.quoted(SessionFolder.start(session))} 2>/dev/null").trim())
        val reported = synchronized(reports) { reports.toList() }
        assertEquals(listOf(EvaluationSessions.FINISH, EvaluationSessions.FINISH), reported.map { it.first })
        assertTrue(reported.all { it.second is IllegalStateException })
        assertEquals(SessionClose.Closed, runBlocking { sessions.close(first) })
        assertEquals(SessionClose.Closed, runBlocking { sessions.close(second) })
        opened -= listOf(first, second)
    }

    // The fix round after Task 11, M3: a session's close forgets its pick's request, so the picker no longer opens for it
    // and a result that returns later is taken by nothing.
    @Test
    fun aSessionsCloseForgetsItsPicksRequest() {
        val session = session()
        val asked = runBlocking { sessions.folder(session)!!.pick() }
        assertEquals(SessionFolder.start(session), DebugPicks.pending(asked.request, asked.generation))

        assertEquals(SessionClose.Closed, runBlocking { sessions.close(session) })
        opened -= session

        assertNull(DebugPicks.pending(asked.request, asked.generation))
    }

    // The fix round after Task 11, M3: a pick's result that waited for the session's close, which began first and stopped
    // part-way, is refused as closed inside the ownership's lock; it takes no grant and runs no choice.
    @Test
    fun aPicksResultThatWaitedForAPartialCloseIsRefusedAsClosed() {
        val session = session()
        assertEquals("chosen", pickSessionFolder(session))
        val folder = runBlocking { sessions.folder(session)!! }
        val tree = runBlocking { folder.record()!!.tree }
        standInFolder(SessionFolder.start(session))
        val asked = runBlocking { folder.pick() }
        assertEquals("waiting", runBlocking { folder.pickState() })

        val closed = runBlocking {
            val hold = CompletableDeferred<Unit>()
            val holder = launch(start = CoroutineStart.UNDISPATCHED) { owner.ownership.exclusive { hold.await() } }
            // In this order on the ownership's fair lock: the close first, then the pick's result.
            val closing = async(start = CoroutineStart.UNDISPATCHED) { sessions.close(session) }
            val delivered = launch(start = CoroutineStart.UNDISPATCHED) {
                DebugPicks.deliver(asked.request, asked.generation, PickResult(tree.uri, tree, read = true, write = true, persistable = true)) { throw AssertionError("the pick failed", it) }
            }
            hold.complete(Unit)
            holder.join()
            closing.await().also { delivered.join() }
        }

        assertEquals(SessionClose.Partial(listOf(SessionFolder.FOLDER, SessionFolder.GRANT)), closed)
        assertEquals("refused:${SessionFolder.CLOSED}", runBlocking { folder.pickState() })
        standIn = null
        assertEquals(SessionClose.Closed, runBlocking { sessions.close(session) })
        opened -= session
    }

    // The fix round after Task 11, M5: the session's pick returns another folder than the session's, a second test folder
    // that the picker was opened at through TestFolders: it is refused:elsewhere, and no grant is persisted for it.
    @Test
    fun aPickOfAnotherFolderIsRefusedAsElsewhereAndTakesNoGrant() {
        val session = session()
        folders.make(SessionFolder.start(session))
        val other = folders.make()
        val asked = runBlocking { sessions.folder(session)!!.pick() }

        folders.pick(other) { pick -> DebugPicks.deliver(asked.request, asked.generation, pick) { throw AssertionError("the pick failed", it) } }

        assertEquals("refused:${SessionFolder.ELSEWHERE}", runBlocking { sessions.folder(session)!!.pickState() })
        assertEquals(null, runBlocking { sessions.folder(session)!!.record() })
        assertTrue(context.contentResolver.persistedUriPermissions.none { DocumentsContract.getTreeDocumentId(it.uri) == ExternalStorageIds.primaryId(other) })
    }

    private companion object {
        const val OWN = "instructions/own-kestrel-test.instructions.md"
    }
}
