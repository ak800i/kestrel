package dev.kestrel.app.customization.folder

import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.debug.DebugPicks
import dev.kestrel.app.debug.OwnerFolderPrecondition
import dev.kestrel.app.debug.PickerActivity
import dev.kestrel.app.debug.ShellFolders
import dev.kestrel.app.debug.ShellReservations
import dev.kestrel.app.debug.TestLease
import dev.kestrel.customization.folder.PickResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.util.UUID

/**
 * The device tests' own folders on kestrel-api37 (plan 8D, Global Constraints). The tests never choose, change or restore
 * the owner's folder, his grants or his store (review round 3); they work in evaluation contexts, in these folders:
 * - a folder and its `-moved` name are checked apart from the owner's folder, recorded in Kestrel's [TestLease] as
 *   prepared and reserved, in one step inside the process's one lock of folders' ownership; the shell then makes the
 *   folder exclusively, as a PC over USB would make it, and only that mkdir's success records it as the test's
 *   ([TestLease.folders], [make]); the reservations stay until [end] verified both names gone;
 * - a pick is the test's only when it is the folder that the picker was opened at, by the provider's identity and the
 *   tree document id ([pick]); any other pick fails the test before anything uses it, and its transient grant is never taken;
 * - a folder is deleted with the shell only under a deletion reservation that is taken inside the process's one lock of
 *   folders' ownership after the check, at that moment, that it is apart from the owner's folder ([ShellFolders.deletable]),
 *   and given back once it is gone; the owner's choice keeps away from a reserved folder.
 * [end] releases the lease's grants ([TestLease.releaseGrants]) and deletes each folder that the test made and its
 * `-moved` name so; a prepared folder, whose mkdir's result a run that died never recorded, is never deleted: it leaves
 * the lease with its reservations only when neither name is there, else it stays and the test fails, for the operator to
 * check it ([adopt]). The lease goes only when everything is done, else the test fails and the next start tries again
 * ([start]).
 */
internal class TestFolders(private val context: Context) {
    private val graph = (context.applicationContext as KestrelApplication).graph
    private val dir = context.filesDir

    /** Finishes what a run that died left in its lease, before this test changes anything. */
    fun start() {
        if (TestLease.read(dir) != null) end()
    }

    /** How far [make] goes; `TestFoldersTest` stops it after a stage, as a process that died there. */
    enum class Stage { PREPARED, CREATED, CONFIRMED }

    /**
     * A new empty folder, by its path below the primary storage: `Documents/KestrelTest-<8 hex>` unless [path] names another
     * shell path ([ShellFolders.isShellPath]) whose parent is `Documents`, `Documents/KestrelEval` or a folder that this test made. Review
     * rounds 5 and 6, 2: inside the process's one lock of folders' ownership, the folder and its `-moved` name, the one
     * rename destination of the tests, are checked apart from the owner's folder as recorded at that moment, recorded in
     * the lease as prepared and reserved ([ShellReservations]); the owner's choice keeps away from both until [end]
     * verified them gone. Then one shell command makes the folder exclusively: it answers `there` when either name is
     * there already (then neither is the test's: the prepared line and the reservations go, and the test fails), `made`
     * when its `mkdir` without `-p` made the folder, and anything else when the result is unknown (then the folder stays
     * prepared and reserved, is never deleted, and the test fails). Only `made` records the folder as the test's.
     */
    fun make(path: String = "Documents/KestrelTest-${UUID.randomUUID().toString().take(8)}", until: Stage = Stage.CONFIRMED): String {
        val parent = path.substringBeforeLast('/')
        require(ShellFolders.isShellPath(path) && !path.endsWith("-moved")) { "A test makes only folders of its own kinds" }
        require(parent in SHARED_PARENTS || parent in lease().folders) { "A test makes a folder only below Documents, Documents/KestrelEval or a folder that it made" }
        val names = listOf(path, "$path-moved")
        val leased = runBlocking {
            graph.folderOwnership.exclusive {
                val owner = OwnerFolderPrecondition.ownerRecord(graph.settings)?.tree
                names.all { ShellFolders.apart(it, owner) }.also { apart ->
                    if (apart) {
                        update { it.copy(prepared = (it.prepared + path).distinct()) }
                        names.forEach { ShellReservations.add(dir, it) }
                    }
                }
            }
        }
        assertTrue("The test's folder $path is not apart from the owner's folder; nothing was made", leased)
        if (until == Stage.PREPARED) return path
        if (parent in SHARED_PARENTS) shell("mkdir -p ${ShellFolders.quoted(parent)}")
        val made = shell(
            "if [ -e ${ShellFolders.quoted(path)} ] || [ -e ${ShellFolders.quoted("$path-moved")} ]; then echo there; elif mkdir ${ShellFolders.quoted(path)}; then echo made; else echo failed; fi",
        ).trim()
        when (made) {
            "made" -> Unit
            "there" -> {
                // Not the test's: neither name is ever deleted, so the prepared line goes and both reservations go.
                runBlocking { graph.folderOwnership.exclusive { forget(path) } }
                throw AssertionError("The test's folder $path or its -moved name was there already; the test does not use them")
            }
            else -> throw AssertionError("The mkdir of $path gave no result; the folder stays prepared and reserved and is never deleted")
        }
        if (until == Stage.CREATED) return path
        update { it.copy(prepared = it.prepared - path, folders = (it.folders + path).distinct()) }
        return path
    }

    /**
     * The operator's resolution of a prepared folder that a run that died left (review round 6, 2): after he checked that
     * [path] is the test's, it becomes a folder that the test made, which [end] then deletes.
     */
    fun adopt(path: String) {
        assertTrue("Only a prepared folder can be adopted", path in lease().prepared)
        update { it.copy(prepared = it.prepared - path, folders = (it.folders + path).distinct()) }
    }

    /**
     * [path], a folder that this test made, picked with the picker's taps, or cancelled with [cancel], and [chosen] run with
     * the result while the picker's receiving activity still holds the pick's transient grant (B76), as the Customizations
     * screen does. A pick of any other folder fails the test, and [chosen] never sees it.
     */
    fun <T> pick(path: String, cancel: Boolean = false, chosen: suspend (PickResult?) -> T): T {
        assertTrue("A test picks only a folder that it made", path in lease().folders)
        val request = UUID.randomUUID().toString()
        val result = CompletableDeferred<T>()
        DebugPicks.expect(request) { pick ->
            when {
                pick == null -> result.complete(chosen(null))
                pick.tree?.let { ShellFolders.owns(listOf(path), it) } != true ->
                    result.completeExceptionally(AssertionError("The picker returned another folder than the test's; nothing of it was used"))
                else -> result.complete(chosen(pick))
            }
        }
        context.startActivity(
            Intent(context, PickerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(PickerActivity.EXTRA_REQUEST, request).putExtra(PickerActivity.EXTRA_INITIAL, path),
        )
        if (cancel) DocumentsPicker.cancel() else DocumentsPicker.use()
        return runBlocking { withTimeout(30_000) { result.await() } }
    }

    /**
     * Releases the grant on [path], a folder that this test made, through the lease's checked path ([TestLease.releaseGrants]):
     * inside the ownership's lock, by the tree document id, never while it is the owner's folder's address (review round 4,
     * C1). The device tests never release a grant otherwise.
     */
    fun release(path: String) {
        assertTrue("A test releases only a grant on a folder that it made", path in lease().folders)
        runBlocking { TestLease.releaseGrants(graph, context.contentResolver, TestLease(listOf(path))) }
    }

    /** Deletes [path], a folder that this test made, with the shell, as a PC would, under a deletion reservation. */
    fun delete(path: String) {
        assertTrue("A test deletes only a folder that it made", path in lease().folders)
        assertTrue("The test's folder could not be deleted apart from the owner's folder", shellDelete(path))
    }

    /** [command] through the device's shell, as `adb shell` runs it, with its redirections and loops. */
    fun shell(command: String): String {
        val (output, input) = automation.executeShellCommandRw("sh")
        ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write("$command\nexit\n".encodeToByteArray()) }
        return ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readText() }
    }

    /** Puts back everything that the lease names, and deletes the lease when nothing is left; else the test fails. */
    fun end() {
        var left = TestLease.read(dir) ?: return
        // A prepared folder whose names are both absent was never made: its line and its reservations go; one that is
        // there stays prepared and reserved, and is never deleted (review round 6, 2).
        for (path in left.prepared) {
            if (shell("ls -d ${ShellFolders.quoted(path)} ${ShellFolders.quoted("$path-moved")} 2>/dev/null").isBlank()) {
                runBlocking { graph.folderOwnership.exclusive { forget(path) } }
            }
        }
        left = lease()
        runBlocking { TestLease.releaseGrants(graph, context.contentResolver, left) }
        for (path in left.folders.sortedByDescending { it.length }) {
            if (shellDelete("$path-moved") && shellDelete(path)) left = left.copy(folders = left.folders - path)
            TestLease.write(dir, left)
        }
        if (left == TestLease()) TestLease.write(dir, null)
        assertTrue(
            "Prepared folders whose mkdir's result is unknown are kept, reserved and never deleted: ${left.prepared.size}; check each by hand and adopt it",
            left.prepared.isEmpty(),
        )
        assertEquals("The folders of the test's lease could not all be deleted", TestLease(), left)
    }

    // A prepared folder that is not the test's, or was never made: its line and the reservations of both its names go;
    // the caller holds the ownership's lock.
    private fun forget(path: String) {
        update { it.copy(prepared = it.prepared - path) }
        listOf(path, "$path-moved").forEach { ShellReservations.remove(dir, it) }
    }

    // One shell deletion (review round 3, C1): the command is given, and the reservation taken, inside the ownership's lock,
    // only after the check there that the folder is a shell path apart from the owner's folder as recorded at that moment
    // ([ShellFolders.deletion]); the shell deletes; the reservation is given back only once the folder is gone, so a
    // deletion that did not finish keeps the owner's choice away from it.
    private fun shellDelete(path: String): Boolean {
        val command = runBlocking {
            graph.folderOwnership.exclusive {
                val owner = OwnerFolderPrecondition.ownerRecord(graph.settings)?.tree
                ShellFolders.deletion(path, owner)?.also { ShellReservations.add(dir, path) }
            }
        } ?: return false
        shell(command)
        if (shell("ls -d ${ShellFolders.quoted(path)} 2>/dev/null").isNotBlank()) return false
        ShellReservations.remove(dir, path)
        return true
    }

    private fun lease(): TestLease = TestLease.read(dir) ?: TestLease()

    private fun update(change: (TestLease) -> TestLease) = TestLease.write(dir, change(lease()))

    private val automation: UiAutomation
        get() = InstrumentationRegistry.getInstrumentation().getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    private companion object {
        // The shared folders that a test's folder may be made in; they are never the test's, and never deleted.
        val SHARED_PARENTS = setOf("Documents", "Documents/KestrelEval")
    }
}
