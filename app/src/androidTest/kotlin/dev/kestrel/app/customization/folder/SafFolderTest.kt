package dev.kestrel.app.customization.folder

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.debug.EvaluationSessions
import dev.kestrel.app.debug.OwnerFolderPrecondition
import dev.kestrel.app.debug.ShellFolders
import dev.kestrel.customization.folder.Choice
import dev.kestrel.customization.folder.FolderChoice
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.folder.FolderSync
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.testing.MemoryFolderSettings
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom

/**
 * Kestrel's folder on kestrel-api37's external storage provider (main spec 22.4; plan 8D), with the picker tapped by the
 * test: the grant's checks, publishing and scanning, more than 500 new files, and revoking, renaming and deleting the
 * folder. Each test works in its own `Documents/KestrelTest-…` folder, in a store and settings of its own; nothing of the
 * owner's is read or changed.
 */
@RunWith(AndroidJUnit4::class)
class SafFolderTest {
    // Review round 5, 1: the owner's folder unchosen, before anything else runs.
    @get:Rule(order = 0)
    val noOwnerFolder = NoOwnerFolder()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folders = TestFolders(context)
    private val resolver = context.contentResolver

    // An evaluation context of the test's own, never the owner's (review round 3).
    private val store = testStore(CustomizationContext.Evaluation(EvaluationSessions.newId()), MemoryRows(), System::currentTimeMillis)
    private val settings = MemoryFolderSettings()
    private val grants = SafGrants(resolver)
    private val sync = FolderSync(store, settings, grants, { SafFolder(resolver, it.tree) }, System::currentTimeMillis)
    private val graph = (context.applicationContext as KestrelApplication).graph
    private val ownerRecord = suspend { OwnerFolderPrecondition.ownerRecord(graph.settings) }

    // The owner's folder kept apart and its grant kept, read at the moment of each choice (review round 4, C1), as every
    // context's choice does; the test's folders are in its lease, which the owner's choice keeps apart in its turn.
    private val choice = FolderChoice(
        sync, settings, grants, { SafFolder(resolver, it.tree) }, SafTreeRelations(resolver),
        apart = { listOfNotNull(ownerRecord()?.tree) },
        keep = { setOfNotNull(ownerRecord()?.tree?.uri) },
        newId = { "test-record" },
        random = { ByteArray(it).also(SecureRandom()::nextBytes) },
        ownership = graph.folderOwnership,
    )

    @Before
    fun startClean() = folders.start()

    @After
    fun cleanUp() = folders.end()

    private fun chosen(): String {
        val path = folders.make()
        val chosen = folders.pick(path) { pick -> choice.chosen(pick!!) }
        assertTrue("$chosen", chosen is Choice.Chosen && !chosen.probeLeft)
        return path
    }

    // Spec 22.4.2: a folder picked by the picker's taps passes the four checks, and its grant is persisted with both.
    @Test
    fun aPickedFolderPassesTheFourChecks() = runBlocking {
        val path = chosen()

        val grant = grants.persisted().single { it.uri == settings.value.record!!.tree.uri }
        assertTrue(grant.read && grant.write)
        assertEquals("", folders.shell("ls -A ${ShellFolders.quoted(path)}").trim())
    }

    // Spec 22.4.5 and S11 (3): Kestrel publishes into a new document, records the name that the provider gave a taken name,
    // and the provider reports a size and a time for every child.
    @Test
    fun publishingAndScanningOnTheRealProvider() = runBlocking {
        val path = chosen()
        val first = store.save(OwnEdit(null, "instructions/a.instructions.md", "---\ndescription: a\n---\nOne.\n", null)) as ChangeResult.Done
        sync.sync()
        folders.shell("echo 'the owner wrote this' > ${ShellFolders.quoted("$path/instructions/a.instructions.kestrel.md")}")
        store.save(OwnEdit(first.item, "instructions/a.instructions.md", "---\ndescription: a\n---\nTwo.\n", first.revision))

        val report = sync.sync()

        assertEquals(FolderState.READY, report.state)
        val names = folders.shell("ls ${ShellFolders.quoted("$path/instructions")}").lines().filter { it.isNotBlank() }.toSet()
        val copy = store.folder.snapshot(settings.value.record!!.id).items.single().record!!.document!!.name!!
        assertTrue("$names", copy.substringAfterLast('/') in names && copy != "instructions/a.instructions.kestrel.md")
        assertEquals("---\ndescription: a\n---\nOne.\n", folders.shell("cat ${ShellFolders.quoted("$path/instructions/a.instructions.md")}"))
        // S11 (3), by the provider's own listing: the cursor also keeps the write's read-back, which knows no time until
        // the next scan lists the document (fix round after Task 9, D).
        val port = SafFolder(resolver, settings.value.record!!.tree)
        val instructions = port.children(null).single { it.directory && it.name == "instructions" }
        assertTrue((port.children(null) + port.children(instructions.id)).all { it.directory || (it.size != null && it.modifiedMillis != null) })
    }

    // Spec 22.3.6 and 22.4.3: more than 500 new files on the real provider: 500 a scan, the rest at the next.
    @Test
    fun moreThanFiveHundredNewFilesAreStagedOverTwoScans() = runBlocking {
        val path = chosen()
        folders.shell("mkdir -p ${ShellFolders.quoted("$path/instructions")} && cd ${ShellFolders.quoted("$path/instructions")} && for i in \$(seq 1 600); do echo \"New \$i.\" > n\$i.instructions.md; done")

        val first = sync.sync()
        val second = sync.sync()

        assertEquals(500 to 100, first.staged to first.left)
        assertEquals(100 to 0, second.staged to second.left)
        assertEquals(600, store.view().pending.size)
    }

    // Spec 22.4.2: a grant that is no longer persisted is Revoked; Kestrel works from the store.
    @Test
    fun aReleasedGrantIsRevoked() = runBlocking {
        val path = chosen()
        // Through the lease's checked release (review round 4, C1): inside the ownership's lock, never the owner's address.
        folders.release(path)

        assertEquals(FolderState.REVOKED, sync.sync().state)
    }

    // Spec 22.4.2: a renamed folder is Missing (a grant does not follow a moved folder, B76), and it is Ready again once it is back.
    @Test
    fun aRenamedFolderIsMissingUntilItIsBack() = runBlocking {
        val path = chosen()
        folders.shell("mv ${ShellFolders.quoted(path)} ${ShellFolders.quoted("$path-moved")}")
        val moved = sync.sync()
        folders.shell("mv ${ShellFolders.quoted("$path-moved")} ${ShellFolders.quoted(path)}")

        assertEquals(FolderState.MISSING, moved.state)
        assertEquals(FolderState.READY, sync.sync().state)
    }

    // Spec 22.4.2: a deleted folder is Missing; the store's approved files still work, and nothing is published.
    @Test
    fun aDeletedFolderIsMissing() = runBlocking {
        val path = chosen()
        store.save(OwnEdit(null, "instructions/a.instructions.md", "---\ndescription: a\n---\nOne.\n", null))
        folders.delete(path)

        assertEquals(FolderState.MISSING, sync.sync().state)
        assertEquals(1, store.view().items.size)
        assertEquals("", folders.shell("ls -d ${ShellFolders.quoted(path)} 2>/dev/null").trim())
    }
}
