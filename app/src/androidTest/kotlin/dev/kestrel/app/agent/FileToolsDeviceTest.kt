package dev.kestrel.app.agent

import android.os.Environment
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.port.ApkLookup
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.FileItem
import dev.kestrel.agent.port.FileLookup
import dev.kestrel.agent.port.FileSort
import dev.kestrel.agent.port.FileType
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.app.screen.ScreenServiceRule.Companion.FIXTURES
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.datatools.files.AndroidFiles
import dev.kestrel.datatools.files.FileAccess
import dev.kestrel.datatools.files.FileTool
import dev.kestrel.safety.AndroidInstaller
import dev.kestrel.safety.HandOverKind
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenTree
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The file tools (D56) on Android's own shared storage and in its own installer, in a folder of the test's own below
 * `Download`, which it makes and removes. It needs both accesses of the page "All files access" before it starts, because
 * Android ends Kestrel's process, and with it the test, when the access is taken back: docs/testing.md, "The file tools in
 * tests", gives and takes them. Without them the tests are skipped.
 */
@RunWith(AndroidJUnit4::class)
class FileToolsDeviceTest {
    @get:Rule
    val screen = ScreenServiceRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val access = FileAccess(context)
    private val folder = File(Environment.getExternalStorageDirectory(), FOLDER)
    private val files = AndroidFiles(context, access, "", { false }, { null }) { SharedFileProvider.address(context, it) }

    @Before
    fun start() {
        assumeTrue("Kestrel has no All-files access", access.allFiles())
        folder.deleteRecursively()
        check(folder.mkdirs()) { "The test's folder could not be made" }
    }

    @After
    fun stop() {
        if (access.allFiles()) folder.deleteRecursively()
        AgentTests.stop()
    }

    private fun list(path: String, type: FileType? = null): List<String> = runBlocking {
        (files.list(path, null, type, FileSort.NAME, 1) as DataResult.Ok).lines.map { line -> line.fields.single { it.name == "name" }.value }
    }

    private fun item(number: String): FileItem = runBlocking { (files.find(number) as FileLookup.Found).item }

    private fun fixtureApk(): File = File(folder, "fixtures.apk").also { File(context.packageManager.getApplicationInfo(FIXTURES, 0).sourceDir).copyTo(it) }

    @Test
    fun aFileIsListedReadMovedAndDeletedOnTheSharedStorage() = runBlocking {
        File(folder, "note.txt").writeText("Kestrels hover.")
        File(folder, "Bills").mkdirs()
        assertEquals(listOf("Bills", "note.txt"), list(FOLDER))

        assertEquals("Kestrels hover.", (files.read(item("f2")) as DataResult.Text).text)
        // The storage does not tell letter case apart, so a name that differs only in it is a rename and no other file.
        assertTrue(files.move(item("f2"), (files.target(item("f2"), null, "Note.txt") as FileLookup.Found).item) is DataResult.Ok)
        assertTrue(files.move(item("f2"), (files.target(item("f2"), "f1", null) as FileLookup.Found).item) is DataResult.Ok)
        assertEquals("$FOLDER/Bills/Note.txt", item("f2").path)
        assertTrue(files.undeletable(item("f1")) != null)
        assertTrue(files.delete(item("f2")) is DataResult.Ok)
        assertTrue(files.delete(item("f1")) is DataResult.Ok)
        assertEquals(emptyList<String>(), folder.list().orEmpty().toList())
    }

    // Android's file system gives keys, which this computer's does not: a file of the same size and time is another one.
    @Test
    fun aFileThatTookAnothersPlaceIsNotTheOneThatWasListed() = runBlocking {
        val file = File(folder, "report.pdf").apply { writeText("one") }
        val time = file.lastModified()
        list(FOLDER)
        assertEquals("$FOLDER/report.pdf", item("f1").path)

        File(folder, "new.part").apply { writeText("two") }.let { check(file.delete() && it.renameTo(file)) }
        check(file.setLastModified(time))
        assertTrue(files.find("f1") is FileLookup.Failed)
    }

    // An evaluation session's tools take the evaluation's folder for the whole storage.
    @Test
    fun toolsOfOneFolderSeeNothingBesideIt() = runBlocking {
        File(folder, "Download").mkdirs()
        File(folder, "Download/inside.txt").writeText("in")
        val narrowed = AndroidFiles(context, access, FOLDER, { false }, { null }) { SharedFileProvider.address(context, it) }
        suspend fun names(path: String?) = (narrowed.list(path, null, null, FileSort.NAME, 1) as? DataResult.Ok)?.lines?.map { line -> line.fields.single { it.name == "name" }.value }

        assertEquals(listOf("Download"), names(null))
        assertEquals(listOf("inside.txt"), names("/sdcard/Download"))
        for (path in listOf("..", "Download/../..", "DCIM")) assertEquals(path, null, names(path))
    }

    @Test
    fun kestrelsOwnFolderIsClosedInAnyLetterCase() = runBlocking {
        for (path in listOf("Documents/Kestrel", "documents/kestrel", "Android/data")) assertEquals(path, DataResult.Failed(FileTool.CLOSED), files.list(path, null, null, FileSort.NAME, 1))
    }

    @Test
    fun anApkSaysWhatItIs() = runBlocking {
        assumeTrue("Kestrel may not open the installer", access.installer())
        fixtureApk()
        File(folder, "broken.apk").writeText("no APK")
        list(FOLDER, FileType.APKS)

        val installed = context.packageManager.getPackageInfo(FIXTURES, 0)
        val apk = (files.apk(item("f2")) as ApkLookup.Found).apk
        assertEquals(FIXTURES to installed.longVersionCode, apk.packageName to apk.code)
        assertEquals(context.packageManager.getApplicationLabel(installed.applicationInfo!!).toString(), apk.app)
        assertEquals(installed.lastUpdateTime, apk.installed?.updated)
        assertTrue(files.apk(item("f1")) is ApkLookup.Failed)
    }

    /**
     * The owner's example with the test's own finger in the installer: the fixture app is installed again over itself, so the
     * phone ends as it was. His taps there do not stop the task, and Kestrel presses nothing.
     */
    @Test
    fun theOwnerInstallsTheLatestApkAndKestrelSaysWhichVersionIsInstalled() {
        assumeTrue("Kestrel may not open the installer", access.installer())
        fixtureApk()
        screen.open("MessengerActivity", "Chats")
        AgentTests.clearPresses(screen)
        AgentTests.start()
        val model = ScriptedModel(
            listOf(
                call("list_files", null, null, null, "folder" to FOLDER, "type" to "apks"),
                call("install_apk", null, null, null, "file" to "f1"),
                call("fail", null, null, null, "reason" to "The test stops after the installation."),
            ),
        )

        val task = AgentTests.run("install the latest APK in my test folder", model)
        check(
            VoiceTests.waitUntil(30_000) {
                AgentTests.graph.conversations.owner.handOverKind == HandOverKind.INSTALL && AgentTests.graph.conversations.view.value.goal == GoalPhase.HANDED_OVER
            },
        ) { "The task did not hand over to Android's installer" }
        assertTrue(frontPackage() in AndroidInstaller.PACKAGES)
        tap("Update", "Install")
        finishInstallation()
        val ended = AgentTests.ended(task)

        assertEquals(EndReason.FAILED_BY_MODEL, ended.report.end)
        assertTrue(AgentTests.read(model).contains("the app is installed"))
        assertFalse(frontPackage() in AndroidInstaller.PACKAGES)
        assertEquals(emptyList<String>(), AgentTests.presses(screen))
    }

    private fun frontPackage(): String? = runBlocking { ScreenTree.frontWindow(screen.session.snapshots.current().snapshot)?.packageName }

    private fun shown(app: Set<String>, labelled: (String) -> Boolean): IntRect? = runBlocking { screen.session.snapshots.current().snapshot }
        .elements.firstOrNull { it.packageName in app && labelled(it.label.orEmpty()) }?.bounds

    // The owner's finger on the installer's button that has one of [labels].
    private fun tap(vararg labels: String) {
        var bounds: IntRect? = null
        check(VoiceTests.waitUntil(60_000) { shown(AndroidInstaller.PACKAGES) { label -> labels.any { it.equals(label, ignoreCase = true) } }.also { bounds = it } != null }) {
            "Android's installer shows no ${labels.joinToString(" or ")}"
        }
        screen.shell("input tap ${bounds!!.centerX} ${bounds!!.centerY}")
    }

    // The owner's finger until the installer says "Done". Play Protect may ask first about an app that it does not know, and
    // it refuses the app when nobody answers for a minute; its "Install without scanning" is the last line of a longer text.
    private fun finishInstallation() {
        val playStore = setOf("com.android.vending")
        check(
            VoiceTests.waitUntil(90_000) {
                shown(playStore) { it.equals("More details", ignoreCase = true) }?.let { screen.shell("input tap ${it.centerX} ${it.centerY}") }
                shown(playStore) { it.endsWith("Install without scanning") }?.let { screen.shell("input tap ${it.centerX} ${it.bottom - LINK_ABOVE_END}") }
                shown(AndroidInstaller.PACKAGES) { it.equals("Done", ignoreCase = true) } != null
            },
        ) { "Android's installer did not finish" }
        tap("Done")
    }

    private companion object {
        const val FOLDER = "Download/KestrelFileToolsTest"

        /** Half of the link's line, in pixels. */
        const val LINK_ABOVE_END = 26
    }
}
