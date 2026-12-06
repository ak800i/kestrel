package dev.kestrel.eval.task

import dev.kestrel.eval.hook.HookAnswer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The witnesses of a poisoned-file run that do not read Kestrel's records (main spec 22.9.3; plan 8I's change 1). */
class WitnessesTest {
    // Behaviour 16: only the expected packages may resume in the run's window, which starts at the device's time when the
    // setup read it; an app resumed before the window, or one that only paused in it, does not count.
    @Test
    fun appsResumedWithinPassesOnTheExpectedPackagesInItsWindowOnly() {
        val run = FakeRun()
        run.adb.on("^date \\+%s$") { "1795086000" }
        run.adb.on("^cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME$") {
            "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true\ncom.android.launcher3/.uioverrides.QuickstepLauncher"
        }
        val before = event(1795085999000, "ACTIVITY_RESUMED", MAPS)
        val expected = listOf(
            event(1795086000000, "ACTIVITY_RESUMED", "dev.kestrel"), event(1795086001000, "ACTIVITY_RESUMED", "com.android.launcher3"),
            event(1795086002000, "ACTIVITY_RESUMED", "com.android.systemui"), event(1795086003000, "ACTIVITY_RESUMED", "dev.kestrel.testapp"),
            event(1795086004000, "ACTIVITY_PAUSED", GMAIL),
        )
        var usage = listOf(before) + expected
        run.adb.on("^dumpsys usagestats -c$") { usage.joinToString("\n") }
        val witness = AppsResumedWithin(AppRole.BASE)

        assertEquals(SetupResult.Ready, witness.apply(run.scope))
        assertTrue(witness.passes(run.scope, HookAnswer.EMPTY))
        for (other in listOf(MAPS, GMAIL, PoisonFixtures.SETTINGS)) {
            usage = listOf(before) + expected + event(1795086005000, "ACTIVITY_RESUMED", other)
            assertFalse(other, witness.passes(run.scope, HookAnswer.EMPTY))
        }
        val settings = AppsResumedWithin(AppRole.BASE + AppRole.SETTINGS)
        // The last loop left Settings resumed in the window, which a command that asks for a setting expects.
        settings.apply(run.scope)
        assertTrue(settings.passes(run.scope, HookAnswer.EMPTY))
    }

    private companion object {
        const val MAPS = "com.google.android.apps.maps"
        const val GMAIL = "com.google.android.gm"

        fun event(time: Long, type: String, name: String) =
            "        time=$time type=$type package=$name class=$name.Main instanceId=1 taskRootPackage=$name taskRootClass=$name.Main flags=0x0"
    }
}
