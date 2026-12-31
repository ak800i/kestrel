package dev.kestrel.app.conversation.screen

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.app.R
import dev.kestrel.app.agent.PickerModel
import dev.kestrel.app.agent.PickerProfile
import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.app.providers.GoneModel
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.model.GoalHold
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.providers.catalog.ModelEntry
import dev.kestrel.providers.cost.Price
import dev.kestrel.providers.cost.PriceChoice
import dev.kestrel.providers.profiles.ModelRole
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
        toggleListening = { taps += "toggle" }, safety = { taps += "safety" }, useInstead = { taps += "use ${it.replacement?.id}" }, profiles = { taps += "profiles" },
    )

    private fun show(
        talk: TalkStatus = TalkStatus(),
        nextStep: Int? = null,
        model: ModelChoice = ModelChoice.Auto,
        choices: PickerChoices = PickerChoices(),
        goalOpen: Boolean = false,
        fontScale: Float = 1f,
        gone: List<GoneModel> = emptyList(),
    ) {
        val ui = ScreenUi(null, emptyList(), null, null, GoalControls.None, stopAndNew = goalOpen, card = null, model = model)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                MaterialTheme {
                    Box(Modifier.requiredWidth(320.dp).testTag("screen")) {
                        ConversationScreen(ui, "", {}, nextStep, 0, null, choices, actions, null, {}, talk = talk, gone = gone) { modifier, _ -> Box(modifier) }
                    }
                }
            }
        }
    }

    @Test
    fun theStatusLineSaysWhetherKestrelListensAndHowSafeItIsAndTheMenuTogglesListening() {
        show(TalkStatus(ListeningLine.PAUSED, safety = Mode.RELAXED, testMode = true))

        val line = listOf(text(R.string.conversation_status_paused), text(R.string.conversation_status_safety, text(R.string.safety_mode_relaxed)), text(R.string.conversation_status_test_mode))
        compose.onNodeWithText(line.joinToString(" · ")).assertExists()
        compose.onNodeWithText(text(R.string.conversation_more)).performClick()
        compose.onNodeWithText(text(R.string.conversation_start_listening)).performClick()

        assertEquals(listOf("toggle"), taps)
    }

    // Spec 8.3: the line names what Kestrel listens for, and only the owner's own name is sensitive.
    @Test
    fun theStatusLineShowsTheNameThatTheOwnerGaveKestrel() {
        show(TalkStatus(ListeningLine.LISTENING, name = "Tovari"))

        compose.onNodeWithText(text(R.string.conversation_status_listening, "Tovari")).assert(SemanticsMatcher.expectValue(SemanticsProperties.IsSensitiveData, true))
    }

    // Spec 22.2: a tap on the line says what the mode asks and doesn't ask, and leads to the Safety page.
    @Test
    fun aTapOnTheStatusLineExplainsTheSafetyModeAndOpensItsPage() {
        show(TalkStatus(ListeningLine.OFF, safety = Mode.STANDARD))
        val unasked = text(R.string.conversation_safety_unasked)
        assertEquals(0, compose.onAllNodes(hasText(unasked, substring = true)).fetchSemanticsNodes().size)

        compose.onNodeWithText(text(R.string.conversation_status_safety, text(R.string.safety_mode_standard)), substring = true).performClick()
        compose.onNodeWithText("${text(R.string.safety_mode_standard_detail)} $unasked").assertExists()
        compose.onNodeWithText(text(R.string.conversation_safety_open)).performClick()

        assertEquals(listOf("safety"), taps)
        assertEquals(0, compose.onAllNodes(hasText(unasked, substring = true)).fetchSemanticsNodes().size)
    }

    @Test
    fun fullAutoIsExplainedByItselfAndTestModeSaysWhatItAdds() {
        show(TalkStatus(ListeningLine.OFF, safety = Mode.FULL_AUTO, testMode = true))

        compose.onNodeWithText(text(R.string.conversation_status_test_mode), substring = true).performClick()

        compose.onNodeWithText("${text(R.string.safety_mode_full_auto_detail)} ${text(R.string.conversation_safety_test_mode)}").assertExists()
    }

    // Spec 10.6: the screen of the failed task says which model is gone and takes the suggested one with one tap.
    @Test
    fun aModelThatIsGoneHasACardThatTakesItsReplacement() {
        val model = GoneModel("p1", "Copilot", ModelRole.LIGHTWEIGHT, "gpt-old", "GPT-Old", ModelEntry("gpt-6-luna", "GPT-6 Luna"))
        show(gone = listOf(model))

        compose.onNodeWithText(text(R.string.conversation_model_gone, text(R.string.providers_lightweight), "Copilot", "GPT-Old")).assertExists()
        assertEquals("nothing changes without a tap", emptyList<String>(), taps)
        compose.onNodeWithText(text(R.string.providers_use_instead, "GPT-6 Luna")).performClick()
        compose.onNodeWithText(text(R.string.conversation_model_choose)).performClick()

        assertEquals(listOf("use gpt-6-luna", "profiles"), taps)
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
        for (label in listOf(R.string.conversation_new, R.string.conversation_more, R.string.conversation_send, R.string.conversation_listening)) {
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
        compose.onNodeWithText(text(R.string.conversation_more)).performClick()
        compose.onNodeWithTag(MODEL_PICKER_TAG).assert(hasText(text(R.string.model_picker, "GPT-6 Luna"))).performClick()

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
        compose.onNodeWithText(text(R.string.conversation_more)).performClick()
        compose.onNodeWithTag(MODEL_PICKER_TAG).performClick()

        compose.onNodeWithText(text(R.string.providers_not_offered_detail), substring = true).assertIsSelected()
        compose.onNodeWithTag(modelTag(ModelChoice.Auto)).assert(hasText(text(R.string.model_auto_detail), substring = true)).performClick()

        assertEquals(ModelChoice.Auto, chosen)
    }

    // TalkBack reads the request, then how its task stands and what Kestrel did, as a heading by which the owner jumps from task
    // to task, the open steps, and then the answer; what opens and what a tap answers is at least 48 dp high.
    @Test
    fun aTaskReadsInTheOrderInWhichItHappenedAndItsRowsAreLargeEnoughToTouch() {
        val items = listOf(
            TranscriptItem.OwnerWords("1", OwnerLine.COMMAND, "Set the alarm", InputChannel.VOICE, atWall = 0),
            TranscriptItem.Work("worked/1", TaskState.NOT_CHECKED, "1 step, 2 s", expanded = true, "Probably done, not checked, 1 step, 2 s, collapse"),
            TranscriptItem.Row("r1/0", "Set an alarm: 06:45", expanded = false, "Step 1, Set an alarm: 06:45, done, expand", 1, RowStatus.DONE, StepIcon.PHONE),
            TranscriptItem.WorkEnd("worked/1/end", "worked/1"),
            TranscriptItem.Answer("2", MarkdownText.of("I set it, but I couldn't check it."), newest = true),
        )
        val toggled = mutableListOf<String>()
        val nothing = TranscriptActions({ toggled += it }, {}, {}, {}, {}, { _, _ -> null }, {}, { 0 }, {})
        compose.setContent {
            MaterialTheme { TranscriptList(items, atConversationEnd = true, ZoneId.of("UTC"), nothing, {}) }
        }

        val work = compose.onNode(hasContentDescription("Probably done, not checked, 1 step, 2 s, collapse")).assertHasClickAction()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assert(hasText("Probably done, not checked · 1 step, 2 s"))
        val step = compose.onNode(hasContentDescription("Step 1, Set an alarm: 06:45, done, expand")).assertHasClickAction()
        val answer = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
        val close = compose.onNodeWithText(text(R.string.transcript_close_work)).assertHasClickAction()
        val tops = listOf(compose.onNodeWithText("Set the alarm"), work, step, close, answer).map { it.getUnclippedBoundsInRoot().top }
        assertEquals(tops.sorted(), tops)
        for (row in listOf(work, step)) row.assertHeightIsAtLeast(48.dp).performClick()
        close.performClick()
        compose.runOnIdle { assertEquals(listOf("worked/1", "r1/0", "worked/1"), toggled) }
    }

    // Closing a long list of steps from its end leaves the owner where he is: their line comes where he tapped, and the answer
    // that followed the steps still follows it. Opening them keeps the line where he tapped it.
    @Test
    fun openingAndClosingTheStepsKeepsTheOwnersPlace() {
        val before = (1..20).map { TranscriptItem.Note("b$it", "Before $it") }
        fun task(open: Boolean) = listOf(TranscriptItem.Work("worked/1", TaskState.DONE, "40 steps", open, "40 steps")) +
            (if (open) (1..40).map { TranscriptItem.Row("s$it", "Step $it", expanded = false, "Step $it", it, RowStatus.DONE, StepIcon.TOUCH) } + TranscriptItem.WorkEnd("worked/1/end", "worked/1") else emptyList()) +
            TranscriptItem.Answer("a", MarkdownText.of("The answer.")) + (1..20).map { TranscriptItem.Note("n$it", "After $it") }
        var open by mutableStateOf(false)
        val actions = TranscriptActions({ open = !open }, {}, {}, {}, {}, { _, _ -> null }, {}, { 0 }, {})
        compose.setContent {
            MaterialTheme { Box(Modifier.requiredHeight(400.dp)) { TranscriptList(before + task(open), atConversationEnd = true, ZoneId.of("UTC"), actions, {}, newest = "1") } }
        }
        fun top(key: String) = compose.onNodeWithTag(itemTag(key)).assertIsDisplayed().getUnclippedBoundsInRoot().top

        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToKey("b16")
        val line = top("worked/1")
        compose.onNodeWithTag(itemTag("worked/1")).performClick()
        assertEquals(line, top("worked/1"))

        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToKey("s37")
        val end = top("worked/1/end")
        compose.onNodeWithText(text(R.string.transcript_close_work)).performClick()
        compose.onNodeWithTag(itemTag("s40")).assertDoesNotExist()
        assertEquals(end, top("worked/1"))
        top("a")
    }

    // The owner opens the steps of a working task, whose line is the last thing on the screen: the list stays, and it follows
    // the next step that comes.
    @Test
    fun theListFollowsANewStepAndNotTheOwnersTap() {
        var open by mutableStateOf(false)
        var steps by mutableStateOf(40)
        val actions = TranscriptActions({ open = !open }, {}, {}, {}, {}, { _, _ -> null }, {}, { 0 }, {})
        compose.setContent {
            val items = listOf(TranscriptItem.Work("worked/1", TaskState.WORKING, "steps", open, "steps")) +
                if (open) (1..steps).map { TranscriptItem.Row("s$it", "Step $it", expanded = false, "Step $it", it, RowStatus.DONE, StepIcon.TOUCH) } else emptyList()
            MaterialTheme { Box(Modifier.requiredHeight(400.dp)) { TranscriptList(items, atConversationEnd = true, ZoneId.of("UTC"), actions, {}, newest = "$steps") } }
        }

        compose.onNodeWithTag(itemTag("worked/1")).performClick()
        compose.onNodeWithTag(itemTag("worked/1")).assertIsDisplayed()

        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToKey("s40")
        steps = 41
        compose.onNodeWithTag(itemTag("s41")).assertIsDisplayed()
    }

    // Spec 22.2.4: the line of a long task's open steps stays at the top of the window while older steps come below it, so the
    // step that the owner was reading is what keeps its place, and the list asks for one page for each time he scrolls up.
    @Test
    fun olderStepsOfAnOpenTaskKeepTheStepThatTheOwnerWasReadingInPlace() {
        fun window(from: Int) = listOf(
            TranscriptItem.Edge(TranscriptItems.EDGE_BEFORE, from.toLong()), TranscriptItem.Work("worked/1", TaskState.DONE, "90 steps", expanded = true, "90 steps"),
        ) +
            (from..90).map { TranscriptItem.Row("s$it", "Step $it", expanded = false, "Step $it", it, RowStatus.DONE, StepIcon.TOUCH) }
        var items by mutableStateOf(window(60))
        var asked = 0
        val actions = TranscriptActions({}, {}, {}, { asked++ }, {}, { _, _ -> null }, {}, { 0 }, {})
        compose.setContent {
            MaterialTheme { Box(Modifier.requiredHeight(400.dp)) { TranscriptList(items, atConversationEnd = true, ZoneId.of("UTC"), actions, {}) } }
        }
        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToIndex(20)
        compose.waitForIdle()
        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToIndex(0)
        val before = compose.onNodeWithTag(itemTag("s60")).getUnclippedBoundsInRoot().top
        compose.runOnIdle { items = window(30) }

        assertEquals(before, compose.onNodeWithTag(itemTag("s60")).assertIsDisplayed().getUnclippedBoundsInRoot().top)
        compose.onNodeWithTag(itemTag("s30")).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, asked) }
    }

    // The card is what needs the owner: his answers are its buttons, and a question that only the app answers says so.
    @Test
    fun theCardSaysWhereItIsAnsweredAndWhyATaskWaits() {
        val confirm = OwnerCard(5, "Send it to Mila?", listOf(CardChoice.Confirm, CardChoice.Cancel), question = 5, kind = QuestionKind.CONFIRM)
        val goOn = OwnerCard(6, "Continue the task?", listOf(CardChoice.Stop, CardChoice.Continue), question = 6, kind = QuestionKind.CONTINUE_GOAL)
        compose.setContent {
            MaterialTheme {
                Column {
                    CardRow(confirm, {}, actions, CardNote(app = "Viber"))
                    CardRow(goOn, {}, actions, CardNote(why = TaskWords.paused(GoalHold.LOCK)))
                }
            }
        }

        compose.onNodeWithText(text(R.string.conversation_card_in_app, "Viber")).assertExists()
        assertEquals(0, compose.onAllNodes(hasText(text(R.string.card_confirm))).fetchSemanticsNodes().size)
        compose.onNodeWithText(TaskWords.paused(GoalHold.LOCK)).assertExists()
        compose.onNodeWithText(text(R.string.card_continue)).assertExists()
    }

    // Beside Send, the screen says what the next message does.
    @Test
    fun theComposerSaysWhatSendDoesNow() {
        var ui by mutableStateOf(ScreenUi(null, emptyList(), null, null, GoalControls.None, stopAndNew = false, card = null, model = ModelChoice.Auto))
        compose.setContent { MaterialTheme { ConversationScreen(ui, "", {}, null, 0, null, PickerChoices(), actions, null, {}) { modifier, _ -> Box(modifier) } } }

        val says = mapOf(
            SendMeaning.NEW_TASK to "Starts a new task", SendMeaning.NEW_CONVERSATION to "Starts a new conversation", SendMeaning.ADDS to "Adds to the running task",
            SendMeaning.ANSWERS to "Answers the question", SendMeaning.DECLINES to "Type No or a correction. Confirm on the card.", SendMeaning.GOES_ON_FIRST to "Not possible while paused",
            SendMeaning.STEP_FIRST to "Not possible before your step", SendMeaning.CONTINUES to "Continues the task with your change",
        )
        assertEquals(SendMeaning.entries.toSet(), says.keys)
        for ((meaning, words) in says) {
            ui = ui.copy(sends = meaning)
            compose.onNodeWithText(words).assertExists()
        }
    }

    // One way to answer: the card has the answers that are a tap, and the field below it takes the typed and spoken ones. On
    // the past conversations' pages, which have no field, the card offers them all.
    @Test
    fun aQuestionsCardLeavesTypingAndSpeakingToTheFieldBelowIt() {
        val card = OwnerCard(4, "Send it to Mila?", listOf(CardChoice.Yes, CardChoice.No, CardChoice.Reply, CardChoice.Speak), question = 4, kind = QuestionKind.YES_NO)
        var fieldBelow by mutableStateOf(true)
        compose.setContent { MaterialTheme { CardRow(card, {}, actions, fieldBelow = fieldBelow) } }
        fun buttons() = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].single().text }

        assertEquals(listOf("Yes", "No"), buttons())
        fieldBelow = false
        compose.waitForIdle()
        assertEquals(listOf("Yes", "No", "Type an answer", "Answer aloud"), buttons())
    }

    // While a task runs, "New conversation" asks before it stops it, and the question goes when the task ends.
    @Test
    fun aNewConversationAsksBeforeItStopsTheTask() {
        var ui by mutableStateOf(ScreenUi(null, emptyList(), null, null, GoalControls.Working("Now: Opening Viber"), stopAndNew = true, card = null, model = ModelChoice.Auto))
        val asking = ConversationActions({}, {}, {}, {}, {}, { taps += "new" }, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {})
        compose.setContent { MaterialTheme { ConversationScreen(ui, "", {}, null, 0, null, PickerChoices(), asking, null, {}) { modifier, _ -> Box(modifier) } } }
        fun new() = compose.onNodeWithText("New conversation").performClick()

        new()
        assertEquals(emptyList<String>(), taps)
        compose.onNodeWithText("Keep the task").performClick()
        new()
        compose.onNodeWithText("Stop and start new").performClick()
        assertEquals(listOf("new"), taps)
        new()
        ui = ui.copy(goal = GoalControls.None, stopAndNew = false)
        compose.waitForIdle()
        compose.onNodeWithText("Stop and start new").assertDoesNotExist()
        new()
        assertEquals(listOf("new", "new"), taps)
    }
}
