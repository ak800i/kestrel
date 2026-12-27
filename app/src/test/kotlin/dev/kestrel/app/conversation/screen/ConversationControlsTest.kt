package dev.kestrel.app.conversation.screen

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.app.R
import dev.kestrel.app.agent.PickerModel
import dev.kestrel.app.agent.PickerProfile
import dev.kestrel.conversation.model.TaskOutcome
import dev.kestrel.providers.catalog.ModelEntry
import dev.kestrel.providers.cost.Price
import dev.kestrel.providers.cost.PriceChoice
import dev.kestrel.safety.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.ZoneId

/** The conversation screen's status, buttons, banner, model picker and outcome (spec 22.2). */
@RunWith(RobolectricTestRunner::class)
class ConversationControlsTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val taps = mutableListOf<String>()
    private var chosen: ModelChoice? = null

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    private val actions = ConversationActions(
        send = {}, speak = { taps += "speak" }, stop = {}, continueGoal = {}, cancel = {}, newConversation = {}, settings = { taps += "settings" }, past = {},
        customizations = {}, review = {}, setup = { taps += "setup" }, showApp = {}, choose = { _, _ -> }, chooseModel = { chosen = it }, openPicker = { taps += "read" },
        toggleListening = { taps += "toggle" },
    )

    private fun show(
        talk: TalkStatus = TalkStatus(),
        nextStep: Int? = null,
        model: ModelChoice = ModelChoice.Auto,
        choices: PickerChoices = PickerChoices(),
        goalOpen: Boolean = false,
        fontScale: Float = 1f,
    ) {
        val ui = ScreenUi(null, emptyList(), null, null, GoalControls.None, stopAndNew = goalOpen, card = null, model = model)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                MaterialTheme {
                    Box(Modifier.requiredWidth(320.dp).testTag("screen")) {
                        ConversationScreen(ui, "", {}, nextStep, 0, null, choices, actions, null, {}, talk = talk) { modifier, _ -> Box(modifier) }
                    }
                }
            }
        }
    }

    @Test
    fun theStatusLineSaysWhetherKestrelListensAndHowSafeItIsAndItsTapTogglesListening() {
        show(TalkStatus(ListeningLine.PAUSED, safety = Mode.RELAXED, testMode = true))

        val line = listOf(text(R.string.conversation_status_paused), text(R.string.conversation_status_safety, text(R.string.safety_mode_relaxed)), text(R.string.conversation_status_test_mode))
        compose.onNodeWithText(line.joinToString(" · ")).performClick()

        assertEquals(listOf("toggle"), taps)
    }

    @Test
    fun speakSaysThatItStartsAndThenThatItListens() {
        show(TalkStatus(ListeningLine.LISTENING, SpeakState.LISTENING))
        compose.onNodeWithText(text(R.string.conversation_listening)).performClick()
        assertEquals(listOf("speak"), taps)
    }

    @Test
    fun speakShowsThatTheEnginesLoad() {
        show(TalkStatus(ListeningLine.STARTING, SpeakState.STARTING))
        compose.onNodeWithText(text(R.string.conversation_starting)).assertExists()
    }

    @Test
    fun theBannerNamesTheNextStepAndTheMenuHoldsTheSettings() {
        show(nextStep = R.string.setup_provider_title)

        compose.onNodeWithText(text(R.string.conversation_setup, text(R.string.setup_provider_title))).performClick()
        compose.onNodeWithText(text(R.string.conversation_more)).performClick()
        compose.onNodeWithText(text(R.string.conversation_settings)).performClick()

        assertEquals(listOf("setup", "settings"), taps)
    }

    @Test
    fun largeTextKeepsEveryButtonOnANarrowScreenAndTheFieldWide() {
        show(goalOpen = true, fontScale = 2f, talk = TalkStatus(speak = SpeakState.LISTENING))

        val screen = compose.onNodeWithTag("screen").getUnclippedBoundsInRoot()
        for (label in listOf(R.string.conversation_stop_and_new, R.string.conversation_more, R.string.conversation_send, R.string.conversation_listening)) {
            val button = compose.onNodeWithText(text(label)).getUnclippedBoundsInRoot()
            assertTrue(text(label), button.left >= screen.left && button.right <= screen.right && button.right - button.left >= 48.dp)
        }
        compose.onNodeWithTag(FIELD_TAG).assertWidthIsAtLeast(250.dp)
    }

    private val price = PriceChoice(Price(0.1, 0.5), known = true)
    private val luna = ModelChoice.Pinned("p1", "gpt-6-luna")
    private val opus = ModelChoice.Pinned("p2", "claude-opus-5.6")
    private val profiles = PickerChoices(
        listOf(
            PickerProfile("p1", "Copilot", listOf(PickerModel(luna, ModelEntry("gpt-6-luna", "GPT-6 Luna", contextWindow = 400_000), price))),
            PickerProfile("p2", "Anthropic", listOf(PickerModel(opus, ModelEntry("claude-opus-5.6", "Claude Opus 5.6"), price))),
        ),
    )

    @Test
    fun theModelPickerIsTheSettingsPickerWithAutoAndASectionPerProfile() {
        show(choices = profiles, model = luna)
        compose.onNodeWithTag(MODEL_PICKER_TAG).performClick()

        compose.onNodeWithTag(modelTag(luna)).assertIsSelected()
            .assert(hasText(listOf(text(R.string.providers_hint_context, "400K"), text(R.string.providers_hint_price, "0.10", "0.50")).joinToString(" · "), substring = true))
        compose.onNodeWithText("Copilot").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNode(hasSetTextAction() and hasText(text(R.string.providers_search_models))).performTextInput("opus")
        assertEquals(0, compose.onAllNodes(hasText("Copilot")).fetchSemanticsNodes().size)
        compose.onNodeWithTag(modelTag(opus)).performClick()

        assertEquals(opus, chosen)
        assertEquals(listOf("read"), taps)
    }

    @Test
    fun autoSaysWhatItDoesAndAPinnedModelThatIsGoneSaysSo() {
        show(choices = profiles, model = ModelChoice.Pinned("p1", "gpt-old"))
        compose.onNodeWithTag(MODEL_PICKER_TAG).performClick()

        compose.onNodeWithText(text(R.string.providers_not_offered_detail), substring = true).assertIsSelected()
        compose.onNodeWithTag(modelTag(ModelChoice.Auto)).assert(hasText(text(R.string.model_auto_detail), substring = true)).performClick()

        assertEquals(ModelChoice.Auto, chosen)
    }

    @Test
    fun anUnverifiedAnswerCarriesItsLabelAsAHeading() {
        val items = listOf(
            TranscriptItem.OwnerWords("1", OwnerLine.COMMAND, "Set the alarm", null),
            TranscriptItem.Answer("2", MarkdownText.of("I set it, but I couldn't check it."), TaskOutcome.NOT_VERIFIED, newest = true),
        )
        val nothing = TranscriptActions({}, {}, {}, {}, {}, { _, _ -> null }, {}, { 0 }, {})
        compose.setContent { MaterialTheme { TranscriptList(items, atConversationEnd = true, ZoneId.of("UTC"), nothing, {}) } }

        compose.onNodeWithText("Not verified").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(text(R.string.conversation_kestrel_outcome, "Not verified"))))
        compose.onNodeWithTag(itemTag("2")).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
    }
}
