package dev.kestrel.app.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.app.R
import dev.kestrel.app.listen.ComparisonProblem
import dev.kestrel.app.listen.ComparisonState
import dev.kestrel.app.listen.FilterNow
import dev.kestrel.app.listen.HearingNow
import dev.kestrel.app.listen.ListeningOptions
import dev.kestrel.app.listen.SoundCase
import dev.kestrel.app.listen.SoundComparing
import dev.kestrel.voice.listen.MicrophoneWay
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Before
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
    private val asked = mutableListOf<SetupAction>()

    private fun text(id: Int, vararg values: Any): String = ApplicationProvider.getApplicationContext<Context>().getString(id, *values)

    private fun switch(id: Int) = compose.onNode(isToggleable() and hasText(text(id), substring = true)).performScrollTo()

    private fun allow() = compose.onAllNodesWithText(text(R.string.over_music_filter_allow)).fetchSemanticsNodes().size

    private val comparison = object : SoundComparing {
        override val state = MutableStateFlow(ComparisonState())
        var starts = 0

        override fun start() {
            starts++
        }

        override fun end() = Unit
    }

    @Before
    fun show() = compose.setContent {
        data.soundComparison = comparison
        MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { OverMusicPage(data, { asked += it }, {}) } }
    }

    @Test
    fun bothSwitchesAreOffAndEachChangesOnlyItsOwnOption() {
        data.listening.value = ListeningOptions(callCommands = true)

        switch(R.string.over_music_call).assertIsOff().performClick()
        switch(R.string.over_music_filter).assertIsOff().performClick()
        compose.waitForIdle()

        assertEquals(ListeningOptions(callCommands = true, callMicrophone = true, filterMedia = true), data.listening.value)
    }

    @Test
    fun turningTheFilterOnWhileKestrelIsOnOpensAndroidsQuestionAndTheButtonDoesAgain() {
        data.kestrelOn.value = true
        switch(R.string.over_music_call).performClick()
        assertEquals("the call microphone needs no question", emptyList<SetupAction>(), asked)
        assertEquals("there is no sharing to allow with the filter off", 0, allow())

        switch(R.string.over_music_filter).performClick()
        assertEquals(listOf(SetupAction.MEDIA_SOUND), asked)
        compose.onNodeWithText(text(R.string.over_music_filter_allow)).performScrollTo().performClick()
        assertEquals(2, asked.size)

        data.soundAllowed.value = true
        compose.waitForIdle()
        assertEquals("nothing is left to allow", 0, allow())
        switch(R.string.over_music_filter).performClick()
        assertEquals("turning it off asks for nothing", 2, asked.size)
    }

    @Test
    fun whileKestrelIsOffThePageSaysThatItMustBeOnFirst() {
        switch(R.string.over_music_filter).performClick()

        compose.onNodeWithText(text(R.string.over_music_filter_kestrel_off)).assertExists()
        assertEquals(0, allow())
        assertEquals(emptyList<SetupAction>(), asked)
    }

    @Test
    fun thePageSaysWhichWayIsInUseRightNow() {
        val plays = HearingNow(recording = true, plays = true)
        val speaker = text(R.string.over_music_plays)
        val usual = text(R.string.over_music_usual)
        data.hearingNow.value = HearingNow(recording = true)
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.over_music_both_off)).assertExists()
        data.listening.value = ListeningOptions(callMicrophone = true)
        for ((now, line) in listOf(
            HearingNow() to text(R.string.over_music_not_recording),
            HearingNow(recording = true) to text(R.string.over_music_nothing_plays),
            plays.copy(way = MicrophoneWay.CALL) to "$speaker ${text(R.string.over_music_call_now)}",
            plays.copy(refused = true) to "$speaker ${text(R.string.over_music_call_refused)}",
            plays.copy(filter = FilterNow.ASKS) to "$speaker ${text(R.string.over_music_filter_needs_yes)} $usual",
            plays.copy(filter = FilterNow.WORKS, reduction = 12) to "$speaker ${text(R.string.over_music_filter_works, 12)}",
            plays.copy(filter = FilterNow.WORKS) to "$speaker ${text(R.string.over_music_filter_searches)}",
            plays.copy(filter = FilterNow.SILENT, way = MicrophoneWay.CALL) to "$speaker ${text(R.string.over_music_filter_silent)} ${text(R.string.over_music_call_now)}",
            plays.copy(filter = FilterNow.FAILED) to "$speaker ${text(R.string.over_music_filter_failed)} $usual",
        )) {
            data.hearingNow.value = now
            compose.waitForIdle()
            compose.onNodeWithText(line).assertExists()
        }
    }

    @Test
    fun theComparisonShowsTheFourCountsSideBySideAndWhatToSayNow() {
        fun row(case: Int, count: String) = compose.onNode(hasText(text(case)) and hasText(count), useUnmergedTree = false).assertExists()
        compose.onNodeWithText(text(R.string.over_music_compare_start)).performScrollTo().performClick()
        assertEquals(1, comparison.starts)

        comparison.state.value = ComparisonState(SoundCase.BOTH_ON, say = 2, heard = mapOf(SoundCase.BOTH_OFF to 1, SoundCase.CALL_MICROPHONE to 3, SoundCase.FILTER to null))
        compose.waitForIdle()

        row(R.string.over_music_case_off, text(R.string.over_music_heard, 1, 5))
        row(R.string.over_music_case_call, text(R.string.over_music_heard, 3, 5))
        row(R.string.over_music_case_filter, text(R.string.over_music_no_help))
        row(R.string.over_music_case_both, text(R.string.over_music_counting))
        compose.onNodeWithText(text(R.string.over_music_say, 2, 5)).assertExists()

        comparison.state.value = ComparisonState(problem = ComparisonProblem.NOTHING_PLAYS)
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.over_music_compare_silent)).assertExists()
    }
}
