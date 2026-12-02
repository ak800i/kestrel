package dev.kestrel.app.debug

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.app.customization.folder.DocumentsPicker
import dev.kestrel.app.customization.folder.NoOwnerFolder
import dev.kestrel.app.customization.folder.TestFolders
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.customization.folder.Choice
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.folder.GrantCheck
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.privacy.SessionStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The evaluation's disposable folder beside an owner's folder (main spec 22.9.1's tests; plan 8D), on kestrel-api37 with
 * the picker tapped by the test. Where spec 22.9.1 says "with an owner's folder chosen", a second evaluation session stands
 * in for the owner (review round 3): its folder is a test folder that it chose through the production choice, and the
 * test's sessions keep it apart as they keep the owner's (`OwnerFolderAccess`). The owner's real folder, grants and store
 * are only read: their evidence is the same after each test as before it. A "restart" is a new [EvaluationSessions] over
 * the same files, as Kestrel's next process makes it. Every folder that a test makes is in its lease ([TestFolders]).
 */
@RunWith(AndroidJUnit4::class)
class EvaluationFoldersTest {
    // Review round 5, 1: the owner's folder unchosen, before anything else runs; his real folder is then only compared.
    @get:Rule(order = 0)
    val noOwnerFolder = NoOwnerFolder()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph = (context.applicationContext as KestrelApplication).graph
    private val folders = TestFolders(context)
    private val standIns = EvaluationSessions(context, EvaluationSessions.of(graph).owner)
    private var standIn: SessionFolder? = null
    private val owner = OwnerFolderAccess(graph.folderOwnership) { standIn?.record() }
    private var sessions = EvaluationSessions(context, owner)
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
                folders.shell("mkdir -p /sdcard/$path/instructions && echo 'The owner wrote this.' > /sdcard/$path/$OWN")
            }
            folder.sync.sync()
        }
        standIn = folder
        return path
    }

    private fun session(): String = runBlocking { sessions.create(RoundOverrides.NONE) }.also { opened += it }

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
        assertTrue(folders.shell("cat /sdcard/${SessionFolder.start(session)}/instructions/eval.instructions.md").contains("Eval."))
        val sessionUri = runBlocking { sessions.folder(session)!!.record()!!.tree.uri }
        val closed = runBlocking { sessions.close(session) }
        opened -= session

        assertEquals(SessionClose.Closed, closed)
        assertEquals("", folders.shell("ls -d /sdcard/${SessionFolder.start(session)} 2>/dev/null").trim())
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

        sessions = EvaluationSessions(context, owner)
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
        runBlocking { SessionStore.open(context, session).markClosing() }
        standInFolder(SessionFolder.start(session))
        val before = standInState()

        sessions = EvaluationSessions(context, owner)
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
    // DebugKestrelApplication runs it, resumes from the stored checkpoint and ends the session. The documents provider
    // revokes every grant on a document that it deletes, so the session's grant went with its folder, and the resumed
    // folder step finds no grant to reach the folder with (plan 8D, Task 10's device run).
    @Test
    fun aCleanupThatStoppedBetweenItsStepsIsFinishedAtTheNextStart() {
        val session = session()
        assertEquals("chosen", pickSessionFolder(session))
        val folder = runBlocking { sessions.folder(session)!! }
        val uri = runBlocking { folder.record()!!.tree.uri }
        folder.endAfter = SessionFolder.FOLDER

        val ended = runCatching { runBlocking { sessions.close(session) } }
        assertTrue(ended.isFailure)
        assertEquals("", folders.shell("ls -d /sdcard/${SessionFolder.start(session)} 2>/dev/null").trim())
        assertTrue(context.contentResolver.persistedUriPermissions.none { it.uri.toString() == uri })
        assertTrue(session in SessionStore.sessions(context))

        sessions = EvaluationSessions(context, owner)
        val finished = runBlocking { sessions.finishClosing() }
        opened -= session

        assertEquals(1, finished)
        assertTrue(context.contentResolver.persistedUriPermissions.none { it.uri.toString() == uri })
        assertTrue(session !in SessionStore.sessions(context))
    }

    private companion object {
        const val OWN = "instructions/own-kestrel-test.instructions.md"
    }
}
