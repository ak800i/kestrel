package dev.kestrel.app.customization.folder

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.voice.VoiceTests
import org.junit.Assert.assertTrue
import org.junit.Assert.fail

/**
 * Android's folder picker, tapped by the device tests (main spec 18.8, "The owner"; plan 8D): through the
 * instrumentation's UiAutomation, which keeps Kestrel's accessibility service on, by the ids and labels of its two
 * buttons that spike S11 recorded in spec 19.1, by the same rule as `scripts\lib\Picker.ps1`'s and `:tools:eval`'s: a
 * button is the node that has one of its step's ids and one of its labels, in any letter case; only when no node has
 * both, the label alone finds it. The id alone is never enough, because "Use this folder" and the dialog's "Allow" share
 * the id `android:id/button1`.
 */
internal object DocumentsPicker {
    private class Step(val ids: List<String>, val labels: List<String>)

    private val USE = Step(listOf("android:id/button1"), listOf("Use this folder"))
    private val ALLOW = Step(listOf("android:id/button1"), listOf("Allow"))
    private const val MAX_BACKS = 8
    private const val BACK_MILLIS = 2_000L

    private val automation: UiAutomation
        get() = InstrumentationRegistry.getInstrumentation().getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).apply {
            // The nodes' ids are reported only with this flag, as UiAutomator sets it.
            serviceInfo = serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS }
        }

    /** Taps "Use this folder" and then "Allow", each when it shows within [timeoutMillis]. */
    fun use(timeoutMillis: Long = 20_000) {
        tap(USE, timeoutMillis)
        tap(ALLOW, timeoutMillis)
    }

    /**
     * Leaves the picker with Back, as the owner's cancel does. Back first goes up one folder for each folder that the
     * picker opened below its storage's root (plan 8D, Task 10's device run: three presses from `Documents/KestrelEval`),
     * so it is pressed until the picker's window is gone, at most [MAX_BACKS] times.
     */
    fun cancel(timeoutMillis: Long = 20_000) {
        var shown: AccessibilityNodeInfo? = null
        assertTrue("The picker did not show", VoiceTests.waitUntil(timeoutMillis) { find(USE).also { shown = it } != null })
        val picker = shown!!.packageName
        repeat(MAX_BACKS) {
            automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            if (VoiceTests.waitUntil(BACK_MILLIS) { automation.rootInActiveWindow?.let { it.packageName != picker } == true }) return
        }
        fail("The picker did not close after $MAX_BACKS presses of Back")
    }

    private fun tap(step: Step, timeoutMillis: Long) {
        var node: AccessibilityNodeInfo? = null
        assertTrue("The picker showed no ${step.labels.first()}", VoiceTests.waitUntil(timeoutMillis) { find(step).also { node = it } != null })
        assertTrue("${step.labels.first()} took no tap", node!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun find(step: Step): AccessibilityNodeInfo? {
        val root = automation.rootInActiveWindow ?: return null
        val labelled = step.labels.flatMap { label ->
            root.findAccessibilityNodeInfosByText(label).filter { it.text?.toString().equals(label, ignoreCase = true) }
        }
        return labelled.firstOrNull { it.viewIdResourceName in step.ids } ?: labelled.firstOrNull()
    }
}
