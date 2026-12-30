package dev.kestrel.app.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.app.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The settings' home page, whose pages stand in groups under headings (spec 15). */
@RunWith(RobolectricTestRunner::class)
class SettingsHomeTest {
    @get:Rule
    val compose = createComposeRule()

    private val opened = mutableListOf<Any>()

    private fun text(@StringRes id: Int): String = ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun show() {
        val status = SetupStatus(serviceOn = false, microphoneAllowed = false, notificationsAllowed = false, batteryUnrestricted = false, voiceAccessOn = false)
        // It scrolls as in the settings app: in a column that ends at the window's edge, the entries below it have no height.
        compose.setContent { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { HomePage(emptyMap(), status, FakeSettingsData(), { opened += it }) { opened += it } } } }
    }

    // The page from top to bottom: a group's heading with a mark, an entry by its title.
    private fun outline(): List<String> {
        val matcher = SemanticsMatcher("a heading or an entry") { SemanticsProperties.Heading in it.config || SemanticsActions.OnClick in it.config }
        return compose.onAllNodes(matcher).fetchSemanticsNodes().sortedBy { it.positionInRoot.y }.map { node ->
            val title = node.config.getOrNull(SemanticsProperties.Text)?.first()?.text.orEmpty()
            if (SemanticsProperties.Heading in node.config) "# $title" else title
        }
    }

    @Test
    fun eachPageStandsInItsGroup() {
        show()

        val expected = listOf(
            "# ${text(R.string.settings_title)}", text(R.string.settings_checklist),
            "# ${text(R.string.settings_group_talking)}",
            text(R.string.settings_listening), text(R.string.settings_voice), text(R.string.settings_over_music), text(R.string.settings_conversations), text(R.string.settings_commands),
            "# ${text(R.string.settings_group_ai)}", text(R.string.providers_title), text(R.string.customizations_title),
            "# ${text(R.string.settings_group_safety)}",
            text(R.string.settings_safety), text(R.string.settings_network_access), text(R.string.settings_files),
            text(R.string.settings_activity_log), text(R.string.settings_network_log), text(R.string.settings_advanced),
            "# ${text(R.string.settings_group_about)}", text(R.string.settings_about),
        )
        assertEquals(expected, outline())
    }

    @Test
    fun anEntryOpensItsPageAndCustomizationsItsOwnScreen() {
        show()

        for (title in listOf(R.string.settings_network_access, R.string.settings_files, R.string.customizations_title)) {
            compose.onNodeWithText(text(title)).performSemanticsAction(SemanticsActions.OnClick)
        }

        assertEquals(listOf(SettingsPage.NETWORK_ACCESS, SettingsPage.FILES, SetupAction.CUSTOMIZATIONS), opened)
    }
}
