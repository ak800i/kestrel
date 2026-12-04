package dev.kestrel.app.customization

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.ProcessRole
import dev.kestrel.app.customization.folder.DocumentsPicker
import dev.kestrel.app.customization.folder.NoOwnerFolder
import dev.kestrel.app.customization.folder.TestFolders
import dev.kestrel.app.debug.ConversionDeath
import dev.kestrel.app.debug.ConversionDeathService
import dev.kestrel.app.debug.CustomizationHooks
import dev.kestrel.app.debug.EvaluationSessions
import dev.kestrel.app.debug.PickerActivity
import dev.kestrel.app.debug.SessionFolder
import dev.kestrel.app.debug.ShellReservations
import dev.kestrel.app.debug.TestLease
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.db.KestrelDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A process that dies inside the routines' conversion, and an auxiliary process's start (spec 22.5.6; plan 8F, Task 10;
 * review round 2, N1), on kestrel-api37: the test runs in Kestrel's main process, which the harness's death does not touch,
 * and calls each phase of [ConversionDeathService] in its own process `dev.kestrel:conversion_death`, waiting for the
 * phase's answer and for that process to be gone, each by a condition with a deadline. The harness works only on its
 * disposable database and keys, which the test deletes at its end, also after a failure; nothing of the owner's is
 * changed, and the answers are counts and fingerprints only.
 */
@RunWith(AndroidJUnit4::class)
class ConversionDeathDeviceTest {
    @get:Rule
    val noOwnerFolder = NoOwnerFolder()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph = (context.applicationContext as KestrelApplication).graph
    private val calls = Executors.newSingleThreadExecutor()

    @Before
    fun startClean() {
        assertTrue("an earlier harness's process is still there", VoiceTests.waitUntil(DEADLINE) { !running() })
        removeHarnessData()
    }

    @After
    fun cleanUp() {
        try {
            assertTrue("the harness's process did not end", VoiceTests.waitUntil(DEADLINE) { !running() })
        } finally {
            removeHarnessData()
            calls.shutdownNow()
        }
    }

    private fun removeHarnessData() {
        ConversionDeath.directory(context).deleteRecursively()
        KeystoreErasableKey.of(ConversionDeath.SETTINGS_KEY).erase()
        KeystoreErasableKey.of(ConversionDeath.STORE_KEY).erase()
    }

    private fun running(): Boolean =
        context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().any { it.processName == ConversionDeath.process(context) }

    /**
     * Runs [phase] in a new harness process and answers what it answered, or null when its process ended inside the call
     * ([dies]). The process is gone when this returns.
     */
    private fun phase(phase: ConversionDeath.Phase, dies: Boolean = false): Map<String, String>? {
        val bound = CompletableFuture<IBinder>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                bound.complete(service)
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, ConversionDeathService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            val binder = bound.get(DEADLINE, TimeUnit.MILLISECONDS)
            return calls.submit<Map<String, String>?> { call(binder, phase, dies) }.get(DEADLINE, TimeUnit.MILLISECONDS)
        } finally {
            context.unbindService(connection)
            assertTrue("the harness's process did not end", VoiceTests.waitUntil(DEADLINE) { !running() })
        }
    }

    private fun call(binder: IBinder, phase: ConversionDeath.Phase, dies: Boolean): Map<String, String>? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeString(phase.wire)
            data.writeInt(if (dies) 1 else 0)
            try {
                binder.transact(ConversionDeath.RUN, data, reply, 0)
            } catch (e: DeadObjectException) {
                if (dies) return null
                throw e
            }
            check(!dies) { "The harness's conversion did not end its process" }
            // A phase that failed in the harness's process throws its exception here, by its class and message.
            reply.readException()
            val answer = requireNotNull(reply.readBundle(javaClass.classLoader))
            return answer.keySet().associateWith { requireNotNull(answer.getString(it)) }
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun ownerCheck(): String = runBlocking {
        CustomizationHooks(graph, context).run("CUSTOMIZATION_EVAL", Bundle().apply { putString("do", "owner-check") })
    }

    // Spec 22.5.6: a process that died inside the routines' transaction, after its last item's write and before the old
    // keys' deletion and the marker, leaves both old keys byte for byte, no routines marker, no routine item, revision or
    // signatures row, and the facts' and route notes' state as it was before that transaction; the next conversion, without
    // the harness's death, converts the routines whole. All of it in the harness's disposable database only.
    @Test
    fun aProcessThatDiedInsideTheRoutinesTransactionLeavesTheOldStateAndTheNextStartConverts() {
        val owner = ownerCheck()
        val prepared = phase(ConversionDeath.Phase.PREPARE)!!

        assertEquals(null, phase(ConversionDeath.Phase.CONVERT, dies = true))
        val died = phase(ConversionDeath.Phase.CHECK)!!

        assertEquals("facts,route-notes", died.getValue(ConversionDeath.Answer.MARKERS))
        assertEquals(prepared.getValue(ConversionDeath.Answer.ROUTINES_ROW), died.getValue(ConversionDeath.Answer.ROUTINES_ROW))
        assertEquals(prepared.getValue(ConversionDeath.Answer.SIGNATURES_ROW), died.getValue(ConversionDeath.Answer.SIGNATURES_ROW))
        val state = listOf(ConversionDeath.Answer.MARKERS, ConversionDeath.Answer.STORE, ConversionDeath.Answer.ITEMS, ConversionDeath.Answer.REVISIONS, ConversionDeath.Answer.USAGES)
        assertEquals(state.map { died.getValue(ConversionDeath.Answer.BEFORE + it) }, state.map { died.getValue(it) })
        assertTrue(died.getValue(ConversionDeath.Answer.STORE).endsWith(",0,0"))

        assertEquals("routines", phase(ConversionDeath.Phase.CONVERT)!!.getValue(ConversionDeath.Answer.CONVERTED))
        val converted = phase(ConversionDeath.Phase.CHECK)!!

        assertEquals("facts,route-notes,routines", converted.getValue(ConversionDeath.Answer.MARKERS))
        val routines = prepared.getValue(ConversionDeath.Answer.ROUTINES)
        val signatures = prepared.getValue(ConversionDeath.Answer.SIGNATURES)
        assertTrue(converted.getValue(ConversionDeath.Answer.STORE).endsWith(",$routines,$signatures"))
        assertEquals(ConversionDeath.Answer.ABSENT, converted.getValue(ConversionDeath.Answer.ROUTINES_ROW))
        assertEquals(ConversionDeath.Answer.ABSENT, converted.getValue(ConversionDeath.Answer.SIGNATURES_ROW))
        assertEquals(owner, ownerCheck())
    }

    // Review round 2, N1: the auxiliary process's start built no graph and opened none of the owner's database files, and
    // the main process's owner database and owner-check's answer are the same after that process started and died.
    @Test
    fun anAuxiliaryProcessBuildsNothingAndLeavesTheOwnersDatabaseAsItWas() {
        val database = context.getDatabasePath(KestrelDatabase.FILE_NAME)
        val before = Triple(database.length(), database.lastModified(), ownerCheck())

        val probe = phase(ConversionDeath.Phase.PROBE)!!

        assertEquals(ProcessRole.AUXILIARY.name, probe.getValue(ConversionDeath.Answer.ROLE))
        assertEquals("false", probe.getValue(ConversionDeath.Answer.GRAPH))
        assertEquals("0", probe.getValue(ConversionDeath.Answer.OWNER_DATABASE))
        assertEquals(before, Triple(database.length(), database.lastModified(), ownerCheck()))
    }

    // Review round 2, N1: with a live test lease and an evaluation session's test folder chosen (its grant persisted and its
    // deletion reservation held), an auxiliary process's start and death leave the grant, the reservation, the lease and
    // the session as they were.
    @Test
    fun anAuxiliaryProcessLeavesATestsGrantReservationLeaseAndSession() {
        val folders = TestFolders(context)
        val sessions = EvaluationSessions.of(graph)
        folders.start()
        var session: String? = null
        try {
            val id = runBlocking { sessions.create(RoundOverrides.NONE) }.also { session = it }
            val path = folders.make(SessionFolder.start(id))
            val asked = runBlocking { sessions.folder(id)!!.pick() }
            context.startActivity(PickerActivity.intent(context, asked))
            DocumentsPicker.use()
            assertTrue(VoiceTests.waitUntil(30_000) { runBlocking { sessions.folder(id)!!.pickState() } != "waiting" })
            assertEquals("chosen", runBlocking { sessions.folder(id)!!.pickState() })
            val uri = runBlocking { sessions.folder(id)!!.record()!!.tree.uri }
            val lease = TestLease.read(context.filesDir)
            val reservations = ShellReservations.paths(context.filesDir)
            assertTrue(context.contentResolver.persistedUriPermissions.any { it.uri.toString() == uri })
            assertTrue(path in lease!!.folders && path in reservations)

            phase(ConversionDeath.Phase.PROBE)

            assertTrue("the session's grant", context.contentResolver.persistedUriPermissions.any { it.uri.toString() == uri })
            assertEquals(lease, TestLease.read(context.filesDir))
            assertEquals(reservations, ShellReservations.paths(context.filesDir))
            assertNotNull(runBlocking { sessions.open(id) })
            assertEquals(uri, runBlocking { sessions.folder(id)!!.record()!!.tree.uri })
        } finally {
            try {
                session?.let { runBlocking { sessions.close(it) } }
            } finally {
                folders.end()
            }
        }
    }

    private companion object {
        const val DEADLINE = 60_000L
    }
}
