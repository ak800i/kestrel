package dev.kestrel.app.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.app.R
import dev.kestrel.conversation.model.ConversationSettings
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The section "Talking back" of the page "Voice and speech", and the checklist's done steps (spec 15). */
@RunWith(RobolectricTestRunner::class)
class TalkingBackTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun switch(id: Int) = compose.onNode(isToggleable() and hasText(context.getString(id), substring = true))

    @Test
    fun typedRequestsAreAnsweredAloudByDefaultAndProgressIsNotAndEachChangeKeepsTheOther() {
        val written = mutableListOf<ConversationSettings>()
        val stored = ConversationSettings(retentionDays = 30)
        compose.setContent { MaterialTheme { Column { TalkingBack(flowOf(stored), bluetoothAllowed = true, {}) { written += it } } } }

        switch(R.string.voice_speak_typed).assertIsOn().performClick()
        switch(R.string.voice_speak_progress).assertIsOff().performClick()
        compose.waitForIdle()

        assertEquals(listOf(stored.copy(speakTypedReplies = false), stored.copy(speakTypedReplies = false, speakProgress = true)), written)
    }

    @Test
    fun theSoundsForSpokenRequestsAreOnByDefaultAndHaveOneSwitch() {
        val written = mutableListOf<ConversationSettings>()
        compose.setContent { MaterialTheme { Column { TalkingBack(flowOf(ConversationSettings()), bluetoothAllowed = true, {}) { written += it } } } }

        switch(R.string.voice_sounds).assertIsOn().performClick()
        compose.waitForIdle()

        assertEquals(listOf(ConversationSettings(sounds = false)), written)
    }

    private fun allowButtons() = compose.onAllNodesWithText(context.getString(R.string.voice_allow_nearby)).fetchSemanticsNodes().size

    @Test
    fun turningTypedRepliesOnAsksOnceForTheEarbudsPermissionAndTheHintAsksAgain() {
        val asked = mutableListOf<SetupAction>()
        val stored = ConversationSettings(speakTypedReplies = false)
        compose.setContent { MaterialTheme { Column { TalkingBack(flowOf(stored), bluetoothAllowed = false, { asked += it }) {} } } }
        assertEquals("the hint while the switch is off", 0, allowButtons())

        switch(R.string.voice_speak_typed).assertIsOff().performClick()
        assertEquals(listOf(SetupAction.EARBUDS_PERMISSION_ONCE), asked)

        compose.onNodeWithText(context.getString(R.string.voice_earbuds_hint)).assertExists()
        compose.onNodeWithText(context.getString(R.string.voice_allow_nearby)).performClick()
        assertEquals(listOf(SetupAction.EARBUDS_PERMISSION_ONCE, SetupAction.EARBUDS_PERMISSION), asked)

        switch(R.string.voice_speak_typed).assertIsOn().performClick()
        assertEquals("turning it off asks for nothing", 2, asked.size)
        assertEquals("the hint after the switch went off", 0, allowButtons())
    }

    @Test
    fun withTheEarbudsPermissionNothingIsAskedAndTheHintIsGone() {
        val asked = mutableListOf<SetupAction>()
        val allowed = mutableStateOf(false)
        compose.setContent { MaterialTheme { Column { TalkingBack(flowOf(ConversationSettings()), allowed.value, { asked += it }) {} } } }
        compose.waitForIdle()
        assertEquals("the hint without the permission", 1, allowButtons())

        allowed.value = true
        compose.waitForIdle()
        assertEquals("the hint with the permission", 0, allowButtons())

        switch(R.string.voice_speak_typed).performClick()
        switch(R.string.voice_speak_typed).performClick()
        assertEquals(emptyList<SetupAction>(), asked)
    }

    @Test
    fun aDoneStepIsOneLineThatATapOpens() {
        compose.setContent { MaterialTheme { Column { StepCard(SetupStep.COPY_MODELS, StepState.DONE, samsung = false, {}) {} } } }
        val detail = context.getString(R.string.setup_models_detail)
        assertEquals(0, compose.onAllNodes(hasText(detail)).fetchSemanticsNodes().size)

        compose.onNodeWithText("✓ " + context.getString(R.string.setup_models_title)).performClick()

        compose.onNodeWithText(detail).assertExists()
    }
}
