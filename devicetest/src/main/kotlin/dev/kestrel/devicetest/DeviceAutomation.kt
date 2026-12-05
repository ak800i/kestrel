package dev.kestrel.devicetest

import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry

/**
 * The device tests' one way to the instrumentation's [UiAutomation] (plan 8F's gate 94). An instrumentation has one
 * UiAutomation, and `Instrumentation.getUiAutomation` connects it again whenever a caller asks for other flags. Without
 * [UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES], that connect turns off every accessibility service, Kestrel's
 * included, and every connect drops the flags that a test gave its service info, such as the interactive windows that
 * `ScreenServiceRule` reads Kestrel's overlays from. One test that asked for the instrumentation's own UiAutomation, with no
 * flags, made the next tests' screen service never connect and the cards' buttons unreadable for the rest of the run. So
 * every device test takes the UiAutomation here, always with that flag, and never from the instrumentation itself.
 */
object DeviceAutomation {
    val automation: UiAutomation
        get() = InstrumentationRegistry.getInstrumentation().getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    /**
     * Runs [command] as the shell user and returns its output once the command has ended. Android splits the command at
     * spaces, and quotes do not group.
     */
    fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader().use { it.readText() }
}
