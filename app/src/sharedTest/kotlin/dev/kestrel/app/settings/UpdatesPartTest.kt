package dev.kestrel.app.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.kestrel.app.R
import dev.kestrel.app.update.CheckOutcome
import dev.kestrel.app.update.LastCheck
import dev.kestrel.app.update.Release
import dev.kestrel.app.update.ReleaseFile
import dev.kestrel.app.update.UpdateProblem
import dev.kestrel.app.update.UpdateTexts
import dev.kestrel.app.update.UpdateWork
import dev.kestrel.app.update.UpdatesView
import dev.kestrel.voice.models.DownloadFailure
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Kestrel's updates on the page About Kestrel (spec 15, D57), with the page's fake data. */
@RunWith(AndroidJUnit4::class)
class UpdatesPartTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val data = FakeSettingsData()
    private var allowed = 0
    private val offered = UpdatesView(
        updatable = true,
        last = LastCheck(1_798_550_000_000, CheckOutcome.DONE),
        offer = Release("1.7.0", "- **Louder** sounds.", ReleaseFile("kestrel-1.7.0-arm64-v8a.apk", "https://api.github.com/assets/1", 67_600_000, "")),
    )

    private fun text(id: Int, vararg args: Any): String = compose.activity.getString(id, *args)

    private fun show(view: UpdatesView, installerAllowed: Boolean = true) {
        data.updates.value = view
        compose.setContent {
            MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { UpdatesPart(data, installerAllowed) { allowed++ } } }
        }
    }

    private fun tap(id: Int, vararg args: Any) = compose.onNodeWithText(text(id, *args)).performScrollTo().performClick()

    private fun shows(text: String): Boolean = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aBuildFromTheComputerSaysSoAndHasNoButton() {
        show(UpdatesView())

        assertEquals(true, shows("This build is updated from the computer."))
        assertEquals(false, shows(text(R.string.updates_check)))
        assertEquals(false, shows(text(R.string.updates_automatic)))
    }

    @Test
    fun aNewReleaseShowsItsSizeAndItsNotesAndWaitsForATap() {
        show(offered)
        assertEquals(true, shows("Kestrel 1.7.0, 67.6 MB"))
        assertEquals(true, shows("Kestrel 1.7.0 is available."))
        assertEquals(false, shows("Louder"))

        tap(R.string.updates_new, "1.7.0")
        assertEquals("The notes are drawn, not shown as Markdown", true to false, shows("Louder sounds.") to shows("**"))
        tap(R.string.updates_check)
        tap(R.string.updates_automatic)
        tap(R.string.updates_update)
        tap(R.string.updates_skip)
        compose.waitForIdle()

        assertEquals(listOf("check", "automatic false", "update false", "skip"), data.updateCalls)
    }

    @Test
    fun aDownloadShowsItsProgressAndCancel() {
        show(offered.copy(work = UpdateWork.Downloading(10_000_000, 67_600_000)))

        assertEquals(true, shows("Downloaded 10.0 MB of 67.6 MB"))
        compose.onNodeWithText(text(R.string.updates_check)).performScrollTo().assertIsNotEnabled()
        tap(R.string.updates_cancel)

        assertEquals(listOf("cancel"), data.updateCalls)
    }

    @Test
    fun mobileDataNeedsATapOfItsOwn() {
        show(offered.copy(work = UpdateWork.Stopped(UpdateProblem.Download(DownloadFailure.MeteredNetwork()))))

        assertEquals(false, compose.onAllNodesWithText(text(R.string.updates_update)).fetchSemanticsNodes().isNotEmpty())
        tap(R.string.updates_use_data)

        assertEquals(listOf("update true"), data.updateCalls)
    }

    @Test
    fun withoutAndroidsPermissionTheOneButtonOpensItsPage() {
        show(offered.copy(work = UpdateWork.Stopped(UpdateProblem.InstallerClosed)), installerAllowed = false)

        assertEquals(false, compose.onAllNodesWithText(text(R.string.updates_update)).fetchSemanticsNodes().isNotEmpty())
        tap(R.string.updates_allow)

        assertEquals(1, allowed)
        assertEquals(emptyList<String>(), data.updateCalls)
    }

    @Test
    fun aTaskHoldsTheInstallationBack() {
        show(offered.copy(work = UpdateWork.Ready, taskRuns = true))

        assertEquals(true, shows(UpdateTexts.TASK_RUNS))
        compose.onNodeWithText(text(R.string.updates_install)).performScrollTo().assertIsNotEnabled()
    }
}
