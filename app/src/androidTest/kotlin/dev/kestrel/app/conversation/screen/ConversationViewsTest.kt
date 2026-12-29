package dev.kestrel.app.conversation.screen

import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.guidance.MemoryTexts
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.app.R
import dev.kestrel.app.agent.PickerModel
import dev.kestrel.app.agent.PickerProfile
import dev.kestrel.app.clockForm
import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.app.customization.screen.CustomizationTexts
import dev.kestrel.app.customization.screen.OfferDraft
import dev.kestrel.app.goal.GoalTexts
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.engine.ConversationView
import dev.kestrel.conversation.model.GoalHold
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.providers.catalog.ModelEntry
import dev.kestrel.providers.cost.Price
import dev.kestrel.providers.cost.PriceChoice
import dev.kestrel.screen.overlay.CARD_ARMING_MILLIS
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** The conversation screen's views with Compose tests on kestrel-api37 (design 10.1 and 15.2 of sub-project 7; plan 8B). */
class ConversationViewsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val zone = ZoneId.of("Europe/Belgrade")
    private val done = mutableListOf<String>()
    private val actions = ConversationActions(
        send = { done += "send" },
        speak = { done += "speak" },
        stop = { done += "stop" },
        continueGoal = { done += "continue" },
        cancel = { done += "cancel" },
        newConversation = { done += "new" },
        settings = { done += "settings" },
        past = { done += "past" },
        customizations = { done += "customizations" },
        review = { done += "review" },
        setup = { done += "setup" },
        showApp = { done += "show app" },
        choose = { card, choice -> done += "choose ${card.key} $choice" },
        chooseModel = { choice -> done += "model $choice" },
        openPicker = { done += "picker" },
    )
    private val transcriptActions = TranscriptActions(
        toggle = { key -> done += "toggle $key" },
        copy = { text -> done += "copy ${text.length}" },
        openLink = { address -> done += "open $address" },
        nearStart = {},
        nearEnd = {},
        screenshot = { _, _ -> null },
        shown = {},
        nowWall = { 0L },
        openReference = { reference -> done += "reference ${reference.path}" },
    )

    private fun phoneTime(wall: Long): String = compose.activity.clockForm.time(Instant.ofEpochMilli(wall).atZone(zone))

    private fun text(@StringRes id: Int, vararg args: Any): String = compose.activity.getString(id, *args)

    private fun ui(goal: GoalControls = GoalControls.None, stopAndNew: Boolean = false, card: OwnerCard? = null) =
        ScreenUi(null, emptyList(), null, null, goal, stopAndNew, card, ModelChoice.Auto)

    // The card is the transcript's last item, inline (spec 22.2.4).
    private fun inline(card: OwnerCard) = listOf(TranscriptItem.Card("card/${card.key}", card))

    private fun show(
        ui: MutableState<ScreenUi>,
        items: List<TranscriptItem> = emptyList(),
        nextStep: Int? = null,
        visit: MutableState<Int> = mutableStateOf(0),
        total: String? = null,
        choices: PickerChoices = PickerChoices(),
    ) {
        compose.setContent {
            var words by remember { mutableStateOf("") }
            CompositionLocalProvider(LocalScreenVisit provides visit.value) {
                MaterialTheme {
                    ConversationScreen(ui.value, words, { words = it }, nextStep, 0, total, choices, actions, reply = null, onReplied = {}) { modifier, raiseKeyboard ->
                        TranscriptList(items, atConversationEnd = true, zone, transcriptActions, { card -> CardRow(card, onReply = raiseKeyboard, actions = actions) }, modifier)
                    }
                }
            }
        }
    }

    // Spec 22.4.3: "1 change to review" while one candidate waits, which opens the review; nothing while none waits.
    @Test
    fun changesToReviewShowsTheCountAndOpensTheReview() {
        var opened = 0
        var count by mutableStateOf(0)
        compose.setContent { ChangesToReview(count) { opened++ } }
        assertTrue(compose.onAllNodesWithText("1 change to review").fetchSemanticsNodes().isEmpty())

        count = 1
        compose.onNodeWithText("1 change to review").performClick()

        assertEquals(1, opened)
    }

    @Test
    fun theTranscriptShowsEachCommandWithItsChannelAndTimeKestrelsWordsTheFooterAndTheEnd() {
        val at = ZonedDateTime.of(2026, 11, 20, 18, 4, 0, 0, zone).toInstant().toEpochMilli()
        val items = listOf(
            TranscriptItem.OwnerWords("1", OwnerLine.COMMAND, "Read my latest SMS", InputChannel.TEXT, at),
            TranscriptItem.KestrelQuestion("2", "Which one?"),
            TranscriptItem.OwnerWords("3", OwnerLine.ANSWER, "The newest", InputChannel.VOICE),
            TranscriptItem.Checklist("checklist/1", listOf(ChecklistRow("Open Messages", ItemState.DONE)), done = 1),
            TranscriptItem.Answer("4", MarkdownText.of("Mila wrote: **Ambar** at 8.")),
            TranscriptItem.Footer("footer/1", "GPT-6 Luna · 2 steps · 4.0 s · 0.60 credits"),
            TranscriptItem.Ended("ended", at + 60_000),
        )
        show(mutableStateOf(ui()), items, total = "Total: 0.60 credits · 2 steps")

        compose.onNodeWithText("Read my latest SMS").assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.conversation_you_said, "${phoneTime(at)} · ${text(R.string.conversation_typed)}")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conversation_kestrel_asked)).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.conversation_you_said, "${text(R.string.conversation_you_answered)} · ${text(R.string.conversation_spoken)}")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conversation_checklist, 1, 1)).assertIsDisplayed()
        // The answer is Markdown: its marks are drawn, not shown.
        compose.onNodeWithText("Mila wrote: Ambar at 8.").assertIsDisplayed()
        compose.onNodeWithText("GPT-6 Luna · 2 steps · 4.0 s · 0.60 credits").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conversation_ended, phoneTime(at + 60_000))).assertIsDisplayed()
        // What the conversation has cost stands in the menu, with its model.
        compose.onNodeWithText(text(R.string.conversation_more)).performClick()
        compose.onNodeWithText("Total: 0.60 credits · 2 steps", substring = true).assertIsDisplayed()
    }

    // Spec 22.2.1 item 2 (plan 8C): a reference row of the owner's instructions opens its file.
    @Test
    fun aTapOnAReferenceRowOpensItsFile() {
        val path = "instructions/travel.instructions.md"
        show(mutableStateOf(ui()), listOf(TranscriptItem.Reference("input/1/reference-0", GuidanceReference(path, "r1"))))

        compose.onNodeWithText(TranscriptWords.reference(path)).performClick()

        compose.runOnIdle { assertEquals(listOf("reference $path"), done) }
    }

    // Spec 22.2.1 and 22.2.4: a step row names its number, words, time and cost with its status for TalkBack, a tap expands
    // it, and its block's Copy gives the whole block.
    @Test
    fun aStepRowDescribesItselfExpandsOnATapAndItsBlockHasCopy() {
        val row = TranscriptItem.Row("12/0", "Tapped \"Send\"", expanded = true, description = "Step 4, tapped Send, done, collapse", step = 4, status = RowStatus.DONE)
        val items = listOf(
            row,
            TranscriptItem.Block("12/0/observation", TranscriptWords.GOT_BACK, "Observation 2\n[1] Button \"Send\""),
            TranscriptItem.Chunk("12/0/observation/0", "Observation 2\n[1] Button \"Send\""),
        )
        show(mutableStateOf(ui()), items)

        compose.onNodeWithTag(itemTag("12/0")).assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Step 4, tapped Send, done, collapse")))
        compose.onNodeWithTag(itemTag("12/0")).performClick()
        compose.onNodeWithTag(copyTag("12/0/observation")).performClick()

        assertEquals(listOf("toggle 12/0", "copy ${"Observation 2\n[1] Button \"Send\"".length}"), done)
    }

    // Spec 22.2.4: the owner's scroll to the top asks for one page before the window, and the item that he was reading
    // stays in sight, so that the edge, which keeps its key at the top, asks for no more pages by itself.
    @Test
    fun aScrollToTheTopAsksForOnePageAndKeepsTheItemInSight() {
        fun notes(range: IntRange) = range.map { TranscriptItem.Note("note/$it", "Note $it") }
        val edge = TranscriptItem.Edge(TranscriptItems.EDGE_BEFORE)
        // Enough items that the list, at its end, is far from its first item on any screen.
        val first = listOf(edge) + notes(100..199)
        val items = mutableStateOf(first)
        var asked = 0
        val paging = TranscriptActions(
            toggle = {}, copy = {}, openLink = {},
            nearStart = {
                asked++
                items.value = listOf(edge) + notes(0..199)
            },
            nearEnd = {}, screenshot = { _, _ -> null }, shown = {}, nowWall = { 0L }, openReference = {},
        )
        compose.setContent { MaterialTheme { TranscriptList(items.value, atConversationEnd = true, zone, paging, {}, Modifier.fillMaxSize()) } }
        compose.waitForIdle()

        // The precondition, so that the test never passes without its scroll: the list follows its newest item, and none
        // of its first NEAR + 1 items is on the screen, so the edge before is armed.
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        fun onScreen(item: TranscriptItem) =
            compose.onAllNodesWithTag(itemTag(item.key)).fetchSemanticsNodes().any { it.layoutInfo.isPlaced && it.boundsInRoot.overlaps(root) }
        assertTrue(onScreen(first.last()))
        assertTrue(first.take(EdgeWatch.NEAR + 1).none(::onScreen))
        assertEquals(0, asked)

        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToIndex(0)
        compose.waitUntil(5_000) { asked == 1 && compose.onAllNodesWithText("Note 0").fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()

        compose.onNodeWithText("Note 100").assertIsDisplayed()
        assertEquals(1, asked)
    }

    // Plan 8B: when the last page after the window arrives while the owner is at its "later" marker, the item that he was
    // reading stays where it is, and the list does not jump to the conversation's end (review I1 of Task 8).
    @Test
    fun theLastPageAfterTheWindowKeepsTheItemThatTheOwnerWasReading() {
        fun notes(range: IntRange) = range.map { TranscriptItem.Note("note/$it", "Note $it") }
        val first = notes(0..59) + TranscriptItem.Edge(TranscriptItems.EDGE_AFTER)
        val items = mutableStateOf<List<TranscriptItem>>(first)
        val atEnd = mutableStateOf(false)
        var asked = 0
        val paging = TranscriptActions(
            toggle = {}, copy = {}, openLink = {}, nearStart = {}, nearEnd = { asked++ }, screenshot = { _, _ -> null }, shown = {}, nowWall = { 0L },
            openReference = {},
        )
        compose.setContent { MaterialTheme { TranscriptList(items.value, atEnd.value, zone, paging, {}, Modifier.fillMaxSize()) } }
        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToIndex(first.lastIndex)
        compose.waitUntil(5_000) { asked == 1 }
        compose.onNodeWithText("Note 59").assertIsDisplayed()

        compose.runOnIdle {
            items.value = notes(0..159)
            atEnd.value = true
        }
        compose.waitForIdle()

        compose.onNodeWithText("Note 59").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Note 159").fetchSemanticsNodes().isEmpty())
    }

    // Spec 22.2.6: the top bar's picker shows the conversation's choice and offers Auto and each profile's models.
    @Test
    fun theModelPickerShowsTheChoiceAndOffersAutoAndEachProfilesModels() {
        val luna = ModelChoice.Pinned("profile-1", "gpt-6-luna")
        val choices = listOf(PickerProfile("profile-1", "Copilot", listOf(PickerModel(luna, ModelEntry("gpt-6-luna", "GPT-6 Luna"), PriceChoice(Price.FREE, known = true)))))
        show(mutableStateOf(ui()), choices = PickerChoices(choices))

        compose.onNodeWithText(text(R.string.conversation_more)).performClick()
        compose.onNodeWithTag(MODEL_PICKER_TAG).assertIsDisplayed().performClick()
        compose.onNodeWithText("Copilot").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText(text(R.string.model_picker_failed)).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag(modelTag(luna)).performClick()

        assertEquals(listOf("picker", "model $luna"), done)
    }

    // Review M5 of plan 8B: a read of the models that failed says so in the picker, above the models of the last read.
    @Test
    fun thePickerSaysWhenItsNewestReadFailedAndKeepsTheLastModels() {
        val luna = ModelChoice.Pinned("profile-1", "gpt-6-luna")
        val choices = listOf(PickerProfile("profile-1", "Copilot", listOf(PickerModel(luna, ModelEntry("gpt-6-luna", "GPT-6 Luna"), PriceChoice(Price.FREE, known = true)))))
        show(mutableStateOf(ui()), choices = PickerChoices(choices, failed = true))

        compose.onNodeWithText(text(R.string.conversation_more)).performClick()
        compose.onNodeWithTag(MODEL_PICKER_TAG).performClick()

        compose.onNodeWithText(text(R.string.model_picker_failed)).assertIsDisplayed()
        compose.onNodeWithTag(modelTag(luna)).assertIsDisplayed()
        compose.onNodeWithTag(modelTag(ModelChoice.Auto)).assertIsDisplayed()
    }

    @Test
    fun aWorkingTaskHasStopAndAPausedOneSaysWhyWithContinueAndStop() {
        val ui = mutableStateOf(ui(GoalControls.Working(GoalTexts.BEHIND_COMMAND), stopAndNew = true))
        show(ui)

        compose.onNodeWithText(GoalTexts.BEHIND_COMMAND).assertIsDisplayed()

        compose.onNodeWithText(text(R.string.conversation_stop_and_new)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conversation_stop)).performClick()
        ui.value = ui(GoalControls.Held(TaskWords.paused(GoalHold.TOUCH)), stopAndNew = true)
        compose.onNodeWithText(TaskWords.paused(GoalHold.TOUCH)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conversation_continue)).performClick()
        compose.onNodeWithText(text(R.string.conversation_stop)).performClick()
        ui.value = ui()
        compose.onNodeWithText(text(R.string.conversation_new)).performClick()

        assertEquals(listOf("stop", "continue", "stop", "new"), done)
    }

    @Test
    fun theOpenQuestionShowsItsButtonsInlineAndReplyPutsTheKeyboardOnTheField() {
        val card = OwnerCard(4, "Send it to Mila?", listOf(CardChoice.Yes, CardChoice.No, CardChoice.Reply), question = 4, kind = QuestionKind.YES_NO)
        // A tap in the card's first 600 ms may have been aimed at the card before it (design D32 item 21 of sub-project 5),
        // so the test's clock stands still until that tap is done.
        compose.mainClock.autoAdvance = false
        show(mutableStateOf(ui(GoalControls.Working(TaskWords.GOES_ON_AFTER_ANSWER), stopAndNew = true, card = card)), inline(card))
        compose.mainClock.advanceTimeByFrame()

        compose.onNodeWithText("Send it to Mila?").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.card_no)).performClick()
        compose.mainClock.advanceTimeBy(CARD_ARMING_MILLIS)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(text(R.string.card_yes)).performClick()
        compose.onNodeWithText(text(R.string.conversation_card_type)).performClick()

        compose.onNodeWithTag(FIELD_TAG).assertIsFocused()
        assertEquals(listOf("choose 4 Yes", "choose 4 Reply"), done)
    }

    // Review M4 of Task 8 of plan 7F: the card's buttons arm again on each visit of the screen, so that a tap that the owner
    // aimed at the app that was in front, as the screen comes back, answers nothing.
    @Test
    fun theCardsButtonsArmAgainOnEachVisit() {
        val card = OwnerCard(7, "Send it to Mila?", listOf(CardChoice.Yes, CardChoice.No), question = 7, kind = QuestionKind.YES_NO)
        val visit = mutableStateOf(1)
        compose.mainClock.autoAdvance = false
        show(mutableStateOf(ui(GoalControls.Working(TaskWords.GOES_ON_AFTER_ANSWER), stopAndNew = true, card = card)), inline(card), visit = visit)
        compose.mainClock.advanceTimeBy(CARD_ARMING_MILLIS)
        compose.mainClock.advanceTimeByFrame()

        visit.value = 2
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText(text(R.string.card_yes)).performClick()
        compose.mainClock.advanceTimeBy(CARD_ARMING_MILLIS)
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText(text(R.string.card_no)).performClick()

        assertEquals(listOf("choose 7 No"), done)
    }

    @Test
    fun aHeldGoalsCardHasStopThenContinue() {
        val card = OwnerCard(5, "Continue the task?", listOf(CardChoice.Stop, CardChoice.Continue), question = 5, kind = QuestionKind.CONTINUE_GOAL)
        val view = ConversationView(goal = GoalPhase.ACTING, asking = QuestionKind.CONTINUE_GOAL)
        show(mutableStateOf(ConversationScreenRules.ui(ScreenState(), view, card)), inline(card))
        compose.mainClock.advanceTimeBy(CARD_ARMING_MILLIS)

        // The card carries the goal's buttons (review I1 of Task 7 of plan 7F): one Stop, then one Continue.
        compose.onAllNodesWithText(text(R.string.card_stop)).assertCountEquals(1)
        compose.onAllNodesWithText(text(R.string.card_continue)).assertCountEquals(1)
        val stop = compose.onNodeWithText(text(R.string.card_stop)).assertIsDisplayed().getBoundsInRoot()
        val goOn = compose.onNodeWithText(text(R.string.card_continue)).assertIsDisplayed().getBoundsInRoot()
        assertTrue(stop.right <= goOn.left)
        compose.onNodeWithText(text(R.string.card_continue)).performClick()

        assertEquals(listOf("choose 5 Continue"), done)
    }

    // Design 12.2 and 12.3 of sub-project 7: only the card over the app answers a confirmation; the screen offers to show
    // the app.
    @Test
    fun aConfirmationsCopyOnlyShowsTheApp() {
        val card = OwnerCard(6, "Send it to Mila?", listOf(CardChoice.Confirm, CardChoice.Cancel), question = 6, kind = QuestionKind.CONFIRM)
        show(mutableStateOf(ui(GoalControls.Working(TaskWords.GOES_ON_AFTER_ANSWER), stopAndNew = true, card = card)), inline(card))
        compose.mainClock.advanceTimeBy(CARD_ARMING_MILLIS)

        compose.onNodeWithText("Send it to Mila?").assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.card_confirm)).assertCountEquals(0)
        compose.onNodeWithText(text(R.string.conversation_show_app, text(R.string.conversation_card_other_app))).performClick()

        assertEquals(listOf("show app"), done)
    }

    @Test
    fun sendWaitsForWordsAndTheBannerOpensTheChecklist() {
        show(mutableStateOf(ui()), nextStep = R.string.setup_provider_title)

        compose.onNodeWithText(text(R.string.conversation_empty)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conversation_send)).assertIsNotEnabled()
        compose.onNodeWithTag(FIELD_TAG).performTextInput("Open Viber")
        compose.onNodeWithText(text(R.string.conversation_send)).assertIsEnabled().performClick()
        compose.onNodeWithText(text(R.string.conversation_speak)).performClick()
        compose.onNodeWithText(text(R.string.conversation_setup, text(R.string.setup_provider_title))).performClick()
        compose.onNodeWithText(text(R.string.conversation_more)).performClick()
        compose.onNodeWithText(text(R.string.conversation_settings)).performClick()

        assertEquals(listOf("send", "speak", "setup", "settings"), done)
    }

    // Design 9.5 of sub-project 7: the top bar's menu opens "Past conversations".
    @Test
    fun theMenuOpensThePastConversations() {
        show(mutableStateOf(ui()))

        compose.onNodeWithText(text(R.string.conversation_more)).performClick()
        compose.onNodeWithText(text(R.string.past_title)).performClick()

        assertEquals(listOf("past"), done)
    }

    // Spec 22.3.7 (plan 8C): the top bar's menu opens "Customizations".
    @Test
    fun theMenuOpensTheCustomizations() {
        show(mutableStateOf(ui()))

        compose.onNodeWithText(text(R.string.conversation_more)).performClick()
        compose.onNodeWithText(text(R.string.customizations_title)).performClick()

        assertEquals(listOf("customizations"), done)
    }

    // Spec 22.8.1 (plan 8H, Task 9, behaviour 12): the turn's Suggestions card asks a memory entry's question with Accept,
    // Edit and Reject, and a skill offer's fixed question with "Draft it" and Reject; after "Draft it", the card says that
    // the draft waits on the Review tab, which a tap opens.
    @Test
    fun theSuggestionsCardAsksEachKindsQuestionAndADraftWaitsOnTheReviewTab() {
        val memory = SuggestionRef.Memory("m-1", "memory/owner.md", "- mom → contact Mama")
        val offer = SuggestionRef.SkillOffer("s-1")
        val waiting = MutableStateFlow<List<SuggestionRef>?>(listOf(memory, offer))
        val drafts = MutableStateFlow<Map<String, OfferDraft>>(emptyMap())
        val suggestions = TranscriptSuggestions(
            waiting, drafts, read = {},
            accept = { id -> done += "accept $id" },
            edit = { id -> done += "edit $id" },
            reject = { id -> done += "reject $id" },
            draft = { id ->
                done += "draft $id"
                drafts.value = mapOf(id to OfferDraft.WAITS)
                waiting.value = listOf(memory)
            },
            openReview = { done += "review" },
        )
        val actions = TranscriptActions({}, {}, {}, {}, {}, { _, _ -> null }, {}, { 0L }, {}, suggestions)
        compose.setContent {
            MaterialTheme {
                TranscriptList(listOf(TranscriptItem.Suggestions("suggestions/1", listOf("m-1", "s-1"))), atConversationEnd = true, zone, actions, { }, Modifier.fillMaxSize())
            }
        }

        compose.onNodeWithText(MemoryTexts.suggestion(memory)).assertIsDisplayed()
        compose.onNodeWithText(MemoryTexts.suggestion(offer)).assertIsDisplayed()
        compose.onAllNodesWithText(CustomizationTexts.ACCEPT).assertCountEquals(1)
        compose.onAllNodesWithText(CustomizationTexts.EDIT).assertCountEquals(1)
        compose.onAllNodesWithText(CustomizationTexts.REJECT).assertCountEquals(2)
        compose.onNodeWithText(CustomizationTexts.ACCEPT).performClick()
        compose.onNodeWithText(CustomizationTexts.EDIT).performClick()
        compose.onNodeWithText(CustomizationTexts.DRAFT_IT).performClick()

        compose.onNodeWithText(CustomizationTexts.DRAFT_WAITS).performClick()
        compose.onAllNodesWithText(MemoryTexts.suggestion(offer)).assertCountEquals(0)
        assertEquals(listOf("accept m-1", "edit m-1", "draft s-1", "review"), done)
    }
}
