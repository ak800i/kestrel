package dev.kestrel.app.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.app.R
import dev.kestrel.app.listen.HearingNow
import dev.kestrel.app.listen.ListeningOptions
import dev.kestrel.voice.listen.MicrophoneWay
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The page "Hearing you over music" (design spec, sections 8.11 and 15). */
@RunWith(RobolectricTestRunner::class)
class OverMusicPageTest {
    @get:Rule
    val compose = createComposeRule()

    private val data = FakeSettingsData()

    private fun text(id: Int): String = ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun switch(id: Int) = compose.onNode(isToggleable() and hasText(text(id), substring = true))

    @Test
    fun theSwitchIsOffAndChangesOnlyItsOwnOption() {
        data.listening.value = ListeningOptions(callCommands = true)
        compose.setContent { MaterialTheme { Column { OverMusicPage(data, {}, {}) } } }

        switch(R.string.over_music_call).assertIsOff().performClick()
        compose.waitForIdle()

        assertEquals(ListeningOptions(callCommands = true, callMicrophone = true), data.listening.value)
    }

    @Test
    fun thePageSaysWhichWayIsInUseRightNow() {
        compose.setContent { MaterialTheme { Column { OverMusicPage(data, {}, {}) } } }

        val playing = HearingNow(recording = true, plays = true)
        for ((now, line) in listOf(
            HearingNow() to R.string.over_music_not_recording,
            HearingNow(recording = true) to R.string.over_music_nothing_plays,
            playing to R.string.over_music_usual,
            playing.copy(way = MicrophoneWay.CALL) to R.string.over_music_call_now,
            playing.copy(refused = true) to R.string.over_music_call_refused,
        )) {
            data.hearingNow.value = now
            compose.waitForIdle()
            compose.onNodeWithText(text(line)).assertExists()
        }
    }
}
