package dev.kestrel.app.settings

import android.app.Application
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.app.R
import dev.kestrel.app.update.Release
import dev.kestrel.app.update.UpdatesView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The links of a release's notes on the page About Kestrel (spec 15 and 22.2.5): they ask, and only a browser opens them. */
@RunWith(RobolectricTestRunner::class)
class UpdateNotesLinkTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val data = FakeSettingsData()

    private fun text(id: Int, vararg args: Any): String = compose.activity.getString(id, *args)

    @Test
    fun anAddressInTheNotesAsksAndThenOpensInTheBrowser() {
        val address = "https://example.org/known-gaps"
        val application = shadowOf(ApplicationProvider.getApplicationContext<Application>())
        data.updates.value = UpdatesView(updatable = true, news = Release("1.8.1", "Fixes.\n\n$address", null))
        compose.setContent { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { UpdatesPart(data, installerAllowed = true) {} } } }
        compose.onNodeWithText(text(R.string.updates_new, "1.8.1")).performScrollTo().performClick()

        compose.onNodeWithText(address, substring = true).performScrollTo().performFirstLinkClick()
        compose.onNodeWithText(text(R.string.transcript_open_link, address)).assertExists()
        compose.onNodeWithText(text(R.string.conversation_cancel)).performClick()
        compose.waitForIdle()
        assertNull("Cancel opens nothing", application.nextStartedActivity)

        compose.onNodeWithText(address, substring = true).performFirstLinkClick()
        compose.onNodeWithText(text(R.string.transcript_open)).performClick()
        compose.waitForIdle()
        val opened = application.nextStartedActivity
        assertEquals(address, opened.dataString)
        assertTrue(opened.selector!!.hasCategory(Intent.CATEGORY_APP_BROWSER))
    }
}
