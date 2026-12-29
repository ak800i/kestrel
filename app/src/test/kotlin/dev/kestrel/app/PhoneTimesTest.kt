package dev.kestrel.app

import android.content.Context
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.agent.port.ClockForm
import dev.kestrel.app.agent.AndroidAgentClock
import dev.kestrel.app.conversation.screen.OwnerLine
import dev.kestrel.app.conversation.screen.TranscriptActions
import dev.kestrel.app.conversation.screen.TranscriptItem
import dev.kestrel.app.conversation.screen.TranscriptList
import dev.kestrel.conversation.model.InputChannel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.ZoneId
import java.time.ZonedDateTime

/** The times on Kestrel's screens follow the phone's 12/24-hour setting (spec 15). */
@RunWith(RobolectricTestRunner::class)
class PhoneTimesTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val zone = ZoneId.of("Europe/Belgrade")
    private val evening = ZonedDateTime.of(2026, 12, 29, 18, 4, 9, 0, zone).toInstant().toEpochMilli()

    private fun phoneShows(hours: String) = Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, hours)

    @Test
    fun theFormFollowsThePhonesSetting() {
        phoneShows("12")
        assertEquals(ClockForm.TWELVE, context.clockForm)
        assertEquals(ClockForm.TWELVE, AndroidAgentClock(context).form)
        assertEquals("29 Dec 2026, 6:04:09 PM", context.clockForm.dateAndTime(evening, zone))

        phoneShows("24")
        assertEquals(ClockForm.TWENTY_FOUR, context.clockForm)
        assertEquals("29 Dec 2026, 18:04:09", context.clockForm.dateAndTime(evening, zone))
    }

    private fun showACommand() = compose.setContent {
        val words = TranscriptItem.OwnerWords("1", OwnerLine.COMMAND, "Read my latest SMS", InputChannel.TEXT, evening)
        val actions = TranscriptActions({}, {}, {}, {}, {}, { _, _ -> null }, {}, { 0L }, {})
        MaterialTheme { TranscriptList(listOf(words), atConversationEnd = true, zone, actions, {}, Modifier) }
    }

    @Test
    fun aCommandsTimeInTheTranscriptIsInThe12HourForm() {
        phoneShows("12")
        showACommand()

        compose.onNodeWithText("6:04 PM", substring = true).assertExists()
    }

    @Test
    fun aCommandsTimeInTheTranscriptIsInThe24HourForm() {
        phoneShows("24")
        showACommand()

        compose.onNodeWithText("18:04", substring = true).assertExists()
    }
}
