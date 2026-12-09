package dev.kestrel.app.screen

import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.screen.ScreenServiceRule.Companion.FIXTURES
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The fixture app's entry that the upgrade test turns on (scripts\upgrade-test.ps1): its one launcher entry then lands on
 * the Views page, so that the routine that 1.1.0 records opens no activity by a tap, and Android's window list names the
 * Views page as the upgrade test reads it. The fixture list is the entry again afterwards, as every other test needs.
 */
@RunWith(AndroidJUnit4::class)
class FixtureEntryTest {
    @get:Rule
    val screen = ScreenServiceRule()

    private val packages get() = InstrumentationRegistry.getInstrumentation().targetContext.packageManager

    @Test
    fun theViewsEntryIsTheAppsOneLauncherEntryAndLandsOnTheViewsPage() = runBlocking {
        try {
            switchEntry("views")
            assertEquals(listOf("$FIXTURES.ViewsEntry" to "Kestrel fixtures"), launcherEntries())
            screen.shell("am force-stop $FIXTURES")
            val launch = packages.getLaunchIntentForPackage(FIXTURES)!!.component!!
            screen.shell("am start -W -n ${launch.flattenToShortString()}")

            screen.awaitElement { it.packageName == FIXTURES && it.label == "Views fixture" }
            assertEquals("$FIXTURES/$FIXTURES.ViewsEntry", focused())
        } finally {
            switchEntry("fixtures")
        }
        assertEquals(listOf("$FIXTURES.FixturesEntry" to "Kestrel fixtures"), launcherEntries())
    }

    private fun switchEntry(entry: String) {
        screen.shell("am start -W -n $FIXTURES/.EntryActivity --es entry $entry")
    }

    private fun launcherEntries(): List<Pair<String, String>> =
        packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(FIXTURES), PackageManager.ResolveInfoFlags.of(0))
            .map { it.activityInfo.name to it.loadLabel(packages).toString() }

    // The window in front, as the upgrade test reads it: the part of mCurrentFocus's window between "u0 " and "}".
    private fun focused(): String =
        Regex("""mCurrentFocus=Window\{\S+ u0 ([^}]+)\}""").find(screen.shell("dumpsys window"))?.groupValues?.get(1).orEmpty()
}
