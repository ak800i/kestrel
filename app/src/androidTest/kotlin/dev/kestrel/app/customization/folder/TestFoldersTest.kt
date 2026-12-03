package dev.kestrel.app.customization.folder

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.debug.ShellFolders
import dev.kestrel.app.debug.ShellReservations
import dev.kestrel.app.debug.TestLease
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The device tests' lease (plan 8D, Global Constraints): what a run that died left is put back, and only that. */
@RunWith(AndroidJUnit4::class)
class TestFoldersTest {
    // Review round 5, 1: the owner's folder unchosen, before anything else runs.
    @get:Rule(order = 0)
    val noOwnerFolder = NoOwnerFolder()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph = (context.applicationContext as KestrelApplication).graph
    private val folders = TestFolders(context)

    @Before
    fun startClean() = folders.start()

    @After
    fun cleanUp() = folders.end()

    // A run that died after it made a folder and took its grant, with the lease as that run left it: Kestrel's next start
    // releases the grant, and the next test's start deletes the folder, gives back its reservation, and deletes the lease.
    // The lease is never changed by hand, so no folder or grant of the test's is ever outside it (review round 3, C3); that
    // only the lease's folders' grants go is ShellFoldersTest's `owns` case.
    @Test
    fun whatADeadRunLeftIsPutBackAtTheNextStart() {
        val path = folders.make()
        val taken = folders.pick(path) { pick -> pick!!.also { runBlocking { SafGrants(context.contentResolver).take(it.uri, it.read, it.write) } } }
        assertTrue(context.contentResolver.persistedUriPermissions.any { it.uri.toString() == taken.uri })
        assertEquals(TestLease(listOf(path)), TestLease.read(context.filesDir))
        // Review round 5, 2: the folder and its rename destination are reserved from before the folder was made.
        assertEquals(listOf(path, "$path-moved"), ShellReservations.paths(context.filesDir).filter { it.startsWith(path) })

        runBlocking { TestLease.recover(graph, context.filesDir, context.contentResolver).join() }
        // Kestrel's start alone releases the grant, before any test's start (fix round after Task 9, B).
        assertTrue(context.contentResolver.persistedUriPermissions.none { it.uri.toString() == taken.uri })
        TestFolders(context).start()

        assertEquals("", folders.shell("ls -d ${ShellFolders.quoted(path)} 2>/dev/null").trim())
        assertNull(TestLease.read(context.filesDir))
        assertTrue(ShellReservations.paths(context.filesDir).none { it.startsWith(path) })
    }

    // Review round 6, 2: a folder that is there already is never the test's: make fails, the folder stays as it was, and
    // neither the lease nor a reservation names it. The folder is planted inside one of the test's own, which the test's
    // end then deletes with everything in it.
    @Test
    fun aFolderThatIsThereAlreadyIsNeverTheTests() {
        val own = folders.make()
        folders.shell("mkdir ${ShellFolders.quoted("$own/inner")} && echo planted > ${ShellFolders.quoted("$own/inner/f.txt")}")

        assertThrows(AssertionError::class.java) { folders.make("$own/inner") }

        assertEquals("planted", folders.shell("cat ${ShellFolders.quoted("$own/inner/f.txt")}").trim())
        assertEquals(TestLease(listOf(own)), TestLease.read(context.filesDir))
        assertTrue(ShellReservations.paths(context.filesDir).none { it.startsWith("$own/inner") })
    }

    // Review round 6, 2: a run that died after it prepared a folder and before it made it leaves nothing at the next start;
    // one that died after the mkdir and before its confirmation leaves a folder whose result the lease never recorded,
    // which no cleanup deletes: it stays, prepared and reserved, and the start fails until the operator adopts it.
    @Test
    fun aDeadRunsPreparedFolderIsNeverDeleted() {
        val unmade = folders.make(until = TestFolders.Stage.PREPARED)
        TestFolders(context).start()
        assertNull(TestLease.read(context.filesDir))
        assertTrue(ShellReservations.paths(context.filesDir).none { it.startsWith(unmade) })

        val made = folders.make(until = TestFolders.Stage.CREATED)
        assertThrows(AssertionError::class.java) { TestFolders(context).start() }

        assertEquals("/sdcard/$made", folders.shell("ls -d ${ShellFolders.quoted(made)} 2>/dev/null").trim())
        assertEquals(TestLease(prepared = listOf(made)), TestLease.read(context.filesDir))
        assertEquals(listOf(made, "$made-moved"), ShellReservations.paths(context.filesDir).filter { it.startsWith(made) })
        // The operator's resolution: the folder is the test's, so the test's end deletes it.
        folders.adopt(made)
    }

    // Fix round after Task 9, B: a damaged lease neither stops Kestrel's start nor crashes it. Its recovery runs in the
    // graph's scope, reports the failure by its class (a serialization failure), and keeps the lease byte for byte, so that
    // the next test's start fails on it instead of taking it for none.
    @Test
    fun aDamagedLeaseIsReportedAndKeptAndTheNextStartFailsOnIt() {
        val file = File(context.filesDir, "test-lease.json")
        val damaged = "{ not a lease".encodeToByteArray()
        file.writeBytes(damaged)
        val reports = mutableListOf<Pair<String, Throwable>>()
        try {
            val recovery = TestLease.recover(graph, context.filesDir, context.contentResolver) { what, error -> synchronized(reports) { reports += what to error } }
            runBlocking { recovery.join() }

            assertFalse(recovery.isCancelled)
            assertEquals(listOf(TestLease.RECOVERY), synchronized(reports) { reports.map { it.first } })
            assertTrue(synchronized(reports) { reports.single().second } is SerializationException)
            assertArrayEquals(damaged, file.readBytes())
            assertThrows(SerializationException::class.java) { TestFolders(context).start() }
        } finally {
            file.delete()
        }
    }
}
