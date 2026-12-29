package dev.kestrel.app.update

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.agent.SharedFileProvider
import dev.kestrel.datatools.IntentSpecs
import dev.kestrel.datatools.files.FileOffer
import dev.kestrel.safety.AndroidInstaller
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * What Kestrel's update reads through Android (D57): the facts of real APKs, Kestrel's own and the test's, and the way of a
 * file to Android's installer. It opens nothing, and a debug build asks GitHub nothing.
 */
@RunWith(AndroidJUnit4::class)
class UpdateDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val facts = ApkFactsReader(context.packageManager)
    private val folder = File(context.filesDir, "updates")
    private val file = File(folder, "kestrel-0.0.1-check.apk")

    @After
    fun deleteTheFile() {
        file.delete()
    }

    @Test
    fun androidGivesTheFactsOfAnApkFileAsOfTheInstalledApp() {
        val installed = facts.installed(context.packageName)

        assertEquals(installed, facts.read(File(context.applicationInfo.sourceDir)))
        assertEquals("dev.kestrel", installed.packageName)
        assertTrue(installed.signers.single().matches(Regex("[0-9a-f]{64}")))
        assertTrue(installed.abis.containsAll(listOf("arm64-v8a", "x86_64")))
        // The test's own APK is a real other app, and a file that is no APK is none.
        val other = facts.read(File(instrumentation.context.applicationInfo.sourceDir))
        assertEquals(ApkProblem.OTHER_APP, ApkCheck.problem(other, installed, listOf("x86_64")))
        folder.mkdirs()
        file.writeText("no APK")
        assertNull(facts.read(file))
    }

    @Test
    fun aDebugBuildIsUpdatedFromTheComputer() = runBlocking {
        val updates = (context.applicationContext as KestrelApplication).graph.updates

        assertEquals(UpdatesView(), updates.view.first())
        assertNull(updates.checkNow())
        assertFalse(AndroidUpdatePhone(context, { true }, { true }).installed.updatable)
    }

    @Test
    fun onlyAndroidsInstallerGetsTheFileAndCanReadIt() {
        folder.mkdirs()
        File(context.applicationInfo.sourceDir).copyTo(file, overwrite = true)

        val view = FileOffer({ SharedFileProvider.address(context, it) }) { null }.view(file)
        val installer = IntentSpecs.handlers(context.packageManager, view).filter { it in AndroidInstaller.PACKAGES }
        val intent = IntentSpecs.toIntent(view.copy(packageName = installer.single()))

        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val sent = context.contentResolver.openAssetFileDescriptor(checkNotNull(intent.data), "r").use { checkNotNull(it).length }
        assertEquals(file.length(), sent)
    }
}
