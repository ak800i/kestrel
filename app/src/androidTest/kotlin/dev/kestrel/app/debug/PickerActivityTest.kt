package dev.kestrel.app.debug

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.kestrel.app.customization.folder.DocumentsPicker
import dev.kestrel.app.customization.folder.NoOwnerFolder
import dev.kestrel.app.customization.folder.TestFolders
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.devicetest.DeviceAutomation
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.UUID

/**
 * The starts of [PickerActivity] (plan 8D; gate 8H-3): each pick's start opens a PickerActivity of its own, also while
 * the previous pick's activity still exists, as when a test's next pick starts once the previous pick's consumer has run
 * and before that activity has finished. Android takes a start with FLAG_ACTIVITY_NEW_TASK whose intent equals the root
 * intent of an existing task (`Intent.filterEquals`, which ignores the extras) for a start of that task, and only brings
 * it to the front; a task that is finishing then ends with the start in it.
 */
@RunWith(AndroidJUnit4::class)
class PickerActivityTest {
    @get:Rule(order = 0)
    val noOwnerFolder = NoOwnerFolder()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val folders = TestFolders(context)

    @Before
    fun start() = folders.start()

    @After
    fun end() = folders.end()

    @Test
    fun aPickStartedWhileThePreviousPicksActivityStillExistsOpensItsOwn() =
        secondStartOpensItsOwn { second -> context.startActivity(PickerActivity.intent(context, second)) }

    // The evaluation's sessions start the picker through adb's shell (:tools:eval's SessionFolders.pickerCommand), and so
    // did spike S11: the start gets its own activity whoever starts it, because the activity's entry in the manifest says so.
    @Test
    fun aPickStartedThroughAdbsShellWhileThePreviousPicksActivityStillExistsOpensItsOwn() = secondStartOpensItsOwn { second ->
        DeviceAutomation.shell(
            "am start -n ${context.packageName}/${PickerActivity::class.java.name} " +
                "--es ${PickerActivity.EXTRA_REQUEST} ${second.request} --es ${PickerActivity.EXTRA_GENERATION} ${second.generation}",
        )
    }

    // Starts a first pick, waits until its PickerActivity stays stopped under Android's picker, which it opened, as a
    // finishing one stays for a moment, starts a second pick with [start], and checks that the second got a PickerActivity
    // of its own.
    private fun secondStartOpensItsOwn(start: (DebugPicks.Asked) -> Unit) {
        val first = DebugPicks.expect(request(), folders.make()) {}
        val second = DebugPicks.expect(request(), folders.make()) {}
        try {
            context.startActivity(PickerActivity.intent(context, first))
            assertTrue("The first pick's picker did not open over its activity", VoiceTests.waitUntil(20_000) { stageOf(first) == Stage.STOPPED })
            val since = String.format(Locale.ROOT, "%.3f", System.currentTimeMillis() / 1000.0)

            start(second)

            assertTrue(
                "The second pick's start opened no PickerActivity of its own; the window manager's events since then: ${windowEvents(since)}",
                VoiceTests.waitUntil(10_000) { stageOf(second) != null },
            )
        } finally {
            DebugPicks.forget(first.request)
            DebugPicks.forget(second.request)
            // Each picker that opened is left with Back; a start that opened none leaves nothing to close.
            repeat(2) { runCatching { DocumentsPicker.cancel(5_000) } }
        }
    }
    private fun request(): String = "picker-test:" + UUID.randomUUID().toString().replace("-", "")

    // The stage of the PickerActivity that a start for [asked] created, or null when no start created one that still exists.
    private fun stageOf(asked: DebugPicks.Asked): Stage? {
        var found: Stage? = null
        instrumentation.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            found = Stage.values().filter { it != Stage.DESTROYED }.firstOrNull { stage ->
                monitor.getActivitiesInStage(stage).any {
                    it is PickerActivity && it.intent.getStringExtra(PickerActivity.EXTRA_GENERATION) == asked.generation
                }
            }
        }
        return found
    }

    // The window manager's events since [since] (seconds since the epoch), which say whether a start created an activity
    // (wm_create_activity) or only brought a task to the front (wm_task_to_front); they name components, never a screen's text.
    private fun windowEvents(since: String): String =
        DeviceAutomation.shell("logcat -b events -d -v epoch -T $since").lines().filter { " wm_" in it }.joinToString(" | ") { it.trim() }
}
