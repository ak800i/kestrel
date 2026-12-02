package dev.kestrel.devicetest

import android.app.UiAutomation
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.runner.Description
import org.junit.runner.notification.RunListener
import java.io.FileInputStream

/**
 * Runs `sync` in Android before the first test, so that the APKs that Gradle installed for the run, Kestrel's among them,
 * are on the device's disk. Gradle installs them and starts the tests at once, and Android writes an install's files
 * without waiting for the disk: on 1 December 2026 kestrel-api37 crashed 7 s after Gradle's install, and after the next
 * boot Kestrel's package had no APK (docs/testing.md, the emulator). The convention plugins pass this class to the runner
 * as its `listener` argument in every module with device tests; scripts\connected-test.ps1 runs sync again after the run.
 */
class SyncAtRunStart : RunListener() {
    override fun testRunStarted(description: Description) {
        // The flag keeps the accessibility services on, as in the tests' own shell commands.
        val automation = InstrumentationRegistry.getInstrumentation().getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        // The command's output ends when the command has ended, so the tests start only after the sync.
        automation.executeShellCommand("sync").use { descriptor -> FileInputStream(descriptor.fileDescriptor).use { it.readBytes() } }
    }
}
