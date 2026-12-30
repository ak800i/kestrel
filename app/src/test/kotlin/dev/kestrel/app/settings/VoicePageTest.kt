package dev.kestrel.app.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.app.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VoicePageTest {
    @get:Rule
    val compose = createComposeRule()

    private val data = FakeSettingsData()
    private val status = SetupStatus(serviceOn = true, microphoneAllowed = true, notificationsAllowed = true, batteryUnrestricted = true, voiceAccessOn = false)

    // Section 15: while a call or a task needs the session, the page says that the new voice waits, and that it comes by itself.
    @Test
    fun aNewVoiceThatWaitsSaysSoUntilItCounts() {
        val soon = ApplicationProvider.getApplicationContext<Context>().getString(R.string.voice_soon)
        compose.setContent {
            MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { VoicePage(data, status, {}, {}) } }
        }
        compose.onNodeWithText(soon).assertDoesNotExist()

        data.voicePending.value = true
        compose.onNodeWithText(soon).assertExists()

        data.voicePending.value = false
        compose.onNodeWithText(soon).assertDoesNotExist()
    }
}
