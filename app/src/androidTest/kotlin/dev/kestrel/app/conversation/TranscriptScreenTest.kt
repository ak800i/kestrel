package dev.kestrel.app.conversation

import android.content.ClipDescription
import android.content.ClipboardManager
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.ModelCall
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.ThinkingKind
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.app.R
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.agent.AgentTests
import dev.kestrel.app.agent.HeldModel
import dev.kestrel.app.conversation.screen.CARD_BELOW_TAG
import dev.kestrel.app.conversation.screen.Chunks
import dev.kestrel.app.conversation.screen.ConversationActivity
import dev.kestrel.app.conversation.screen.FIELD_TAG
import dev.kestrel.app.conversation.screen.MODEL_PICKER_TAG
import dev.kestrel.app.conversation.screen.PAST_READING_TAG
import dev.kestrel.app.conversation.screen.PAST_SEARCH_TAG
import dev.kestrel.app.conversation.screen.SensitiveClip
import dev.kestrel.app.conversation.screen.TRANSCRIPT_TAG
import dev.kestrel.app.conversation.screen.TranscriptItems
import dev.kestrel.app.conversation.screen.TranscriptWords
import dev.kestrel.app.conversation.screen.copyTag
import dev.kestrel.app.conversation.screen.itemTag
import dev.kestrel.app.conversation.screen.modelTag
import dev.kestrel.app.conversation.screen.pastRowTag
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.app.screen.ScreenServiceRule.Companion.FIXTURES
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.ConversationSnapshot
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.LineKind
import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.OwnerLineKind
import dev.kestrel.conversation.transcript.PendingEvent
import dev.kestrel.conversation.transcript.TranscriptEvent
import dev.kestrel.devicetest.OwnerOnly
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.profiles.ModelRole
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * The transcript screen on kestrel-api37 (spec 22.2 and 22.9.4; plan 8B): a goal of 6 steps whose question is answered
 * inline and whose rows expand to what the model sent and got back; a typed goal's waiting request and steps as
 * they come, a row that stays open while new rows arrive, a model's link that asks first; the model picker's choice in
 * the run; a conversation of 2,000 steps that pages back to its request within its window; a fully expanded block of
 * 256 KB with Copy marked sensitive; and the owner's switch for screenshots of the screen. Each test reads only its own conversations and prints
 * no event's text and no model's id; `TypedTests.finish` deletes them.
 */
@RunWith(AndroidJUnit4::class)
class TranscriptScreenTest {
    @get:Rule(order = 0)
    val screen = ScreenServiceRule()

    @get:Rule(order = 1)
    val keyboard = ScreenKeyboard.rule

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<ConversationActivity>()

    private val graph get() = TypedTests.graph
    private val conversations get() = graph.conversations
    private val onIt = call("say", null, null, null, "text" to "On it.")
    private val fail = call("fail", null, null, null, "reason" to "I stop here.")

    @After
    fun stop() {
        try {
            TypedTests.finish()
        } finally {
            screen.shell("am force-stop $FIXTURES")
        }
    }

    // Spec 22.9.4: a typed goal of 6 steps whose question the owner answers in the field below its card, and whose rows
    // expand to what the model sent and what it got back. The observation that the row shows is exactly the stored one, which the model got
    // after redaction and marking (review M7).
    @Test
    fun aSixStepGoalsQuestionIsAnsweredInlineAndItsRowsExpandToWhatTheModelSentAndGotBack() {
        val wait = call("wait", null, null, null, "seconds" to 1, "reason" to "the screen settles")
        val ask = call("ask_user", null, null, null, "question" to "Which time?")
        val model = ScriptedModel(listOf(wait, onIt, ask, wait, onIt, fail))
        screen.open("ViewsActivity", "Views fixture")
        TypedTests.bringScreen(screen, compose)
        TypedTests.prepare(model)
        val command = TypedTests.send(compose, "Set a reminder")
        check(VoiceTests.waitUntil(30_000) { conversations.view.value.asking != null }) { "The question did not open" }

        // The screen in front takes the card from the overlay, and shows it once the owner has closed the keyboard, which the
        // field's focus brought back with the screen: below the transcript, or as its last item where the list has room for it.
        TypedTests.bringScreen(screen, compose)
        ScreenKeyboard.close(compose, screen)
        val question = hasText("Which time?") and hasAnyAncestor(hasTestTag(CARD_BELOW_TAG) or hasTestTag(TRANSCRIPT_TAG))
        compose.waitUntil(10_000) { compose.onAllNodes(question).fetchSemanticsNodes().size == 1 }
        // The field kept its focus when he closed the keyboard, so his tap on it is what brings the keyboard back.
        compose.onNodeWithTag(FIELD_TAG).performClick()
        ScreenKeyboard.awaitShown(compose)
        compose.onNodeWithTag(FIELD_TAG).performTextInput("Half past seven")
        TypedTests.tapSend(compose)

        val ended = AgentTests.ended(command)
        assertEquals(EndReason.FAILED_BY_MODEL, ended.report.end)
        assertTrue(AgentTests.texts(model).contains("Half past seven"))
        assertTrue(conversations.view.value.records.single().lines.any { it.kind == LineKind.OWNER_ANSWERED })
        val id = checkNotNull(conversations.view.value.id)
        check(VoiceTests.waitUntil(15_000) { transcript(id).any { it.kind == EventKind.RUN_ENDED } }) { "The run's end was not stored" }

        // The first step's observation as the store holds it, which is exactly the text that the model got.
        val result = transcript(id).first { it.kind == EventKind.RESULT_SENT }
        val stored = runBlocking { graph.conversationTranscript.details(id, result.seq) } as EventDetails.Readable
        val sent = (stored.event as TranscriptEvent.Run).event as TurnEvent.ResultSent
        val observation = listOfNotNull(sent.line, sent.body).joinToString("\n")
        assertTrue(AgentTests.texts(model).contains(observation))

        TypedTests.bringScreen(screen, compose)
        ScreenKeyboard.close(compose, screen)
        // His request, two steps, Kestrel's words, the question's step, the question and his answer, two steps, words, the last step.
        openWork(lines = 4)
        val list = compose.onNodeWithTag(TRANSCRIPT_TAG)
        for (step in 1..6) list.performScrollToNode(hasContentDescription("Step $step,", substring = true))
        val first = hasContentDescription("Step 1,", substring = true)
        list.performScrollToNode(first)
        val key = compose.onNode(first).fetchSemanticsNode().config[SemanticsProperties.TestTag].removePrefix("item-")
        compose.onNode(first).performClick()
        // The wait's arguments as the model sent them, and the observation exactly as the model got it, chunk by chunk.
        list.performScrollToNode(hasText(TranscriptWords.SENT))
        list.performScrollToNode(hasText("\"seconds\"", substring = true))
        list.performScrollToNode(hasText(TranscriptWords.GOT_BACK))
        Chunks.of(observation).forEachIndexed { index, chunk ->
            list.performScrollToKey("$key/observation/$index")
            compose.onNodeWithTag(itemTag("$key/observation/$index")).assertTextEquals(chunk)
        }
    }

    // Spec 22.2.4: the transcript is whole whenever the owner opens it, a waiting request counts its seconds, a row that he
    // opened stays open while the run's newer rows arrive, and the model's link asks before anything opens (22.2.5).
    @Test
    fun aTypedGoalsStepsArriveLiveAndAnOpenRowStaysOpenWhileNewRowsCome() {
        val link = call("say", null, null, null, "text" to "Read [the guide](https://example.org/guide).")
        val model = HeldModel(ScriptedModel(listOf(link, fail)))
        screen.open("ViewsActivity", "Views fixture")
        TypedTests.bringScreen(screen, compose)
        TypedTests.prepare(model)
        TypedTests.send(compose, "Look at the fixture")
        check(VoiceTests.waitUntil(30_000) { model.calls == 1 && !TypedTests.screenInFront(screen) }) { "The goal did not start on the fixture" }

        TypedTests.bringScreen(screen, compose)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(TranscriptWords.WAITING, substring = true).fetchSemanticsNodes().isNotEmpty() }
        // The goal goes on with the fixture in front, as it does while the owner uses his phone.
        screen.open("ViewsActivity", "Views fixture")
        model.release()
        check(VoiceTests.waitUntil(30_000) { model.calls == 2 }) { "The goal did not ask again" }

        TypedTests.bringScreen(screen, compose)
        ScreenKeyboard.close(compose, screen)
        openWork()
        val first = hasContentDescription("Step 1,", substring = true)
        compose.waitUntil(10_000) { compose.onAllNodes(first).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(first).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(TranscriptWords.GOT_BACK).fetchSemanticsNodes().isNotEmpty() }
        model.release()
        check(VoiceTests.waitUntil(30_000) { conversations.view.value.goal == null }) { "The goal did not end" }
        val id = checkNotNull(conversations.view.value.id)
        check(VoiceTests.waitUntil(15_000) { transcript(id).any { it.kind == EventKind.RUN_ENDED } }) { "The run's end was not stored" }
        // The run's last words are its record's answer, which the step that ends the goal stores after the run's end, and
        // which the list shows only once that write has reached its window (spec 22.2.4).
        // They come after the open steps, whose row is still open and fills the screen, and the list stays where the owner reads.
        compose.waitUntil(15_000) { runCatching { compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToNode(hasText("I stop here.", substring = true)) }.isSuccess }
        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToNode(first)
        compose.onNode(first).assert(endsWith("collapse"))
        // The model's words as the screen draws them after the open steps, not its call's arguments, which the open row shows too.
        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToNode(hasText("Read the guide", substring = true))
        compose.onNodeWithText("Read the guide", substring = true).performFirstLinkClick()
        compose.onNodeWithText(TypedTests.text(R.string.transcript_open_link, "https://example.org/guide")).assertIsDisplayed()
        compose.onNode(hasText(TypedTests.text(R.string.conversation_cancel)) and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        assertTrue(TypedTests.screenInFront(screen))
    }

    // Spec 22.2.6: a model pinned on the empty screen goes into the next conversation's run with the pinned model's rules,
    // and the conversation that closes leaves Auto behind. It pins a model that the stored profiles offer, the owner's
    // Copilot models on kestrel-api37, which a clean AVD lacks, so it is OwnerOnly (gate 8H).
    @OwnerOnly
    @Test
    fun aModelPinnedOnTheEmptyScreenGoesIntoTheNextRunAndACloseLeavesAuto() {
        screen.open("ViewsActivity", "Views fixture")
        TypedTests.bringScreen(screen, compose)
        TypedTests.prepare(ScriptedModel(listOf(fail)))
        val pin = checkNotNull(runBlocking { graph.appModels.choices() }.flatMap { it.models }.firstOrNull()) { "kestrel-api37's profiles offer no model" }

        openMenu()
        compose.onNodeWithTag(MODEL_PICKER_TAG).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(modelTag(pin.choice)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(modelTag(pin.choice)).performClick()
        check(VoiceTests.waitUntil(5_000) { conversations.view.value.model == pin.choice }) { "The choice did not reach the conversation" }
        openMenu()
        assertTrue(compose.onAllNodesWithText(TypedTests.text(R.string.model_picker, pin.name), substring = true).fetchSemanticsNodes().isNotEmpty())
        Espresso.pressBack()
        val ended = AgentTests.ended(TypedTests.send(compose, "Look at the fixture"))

        assertEquals(EndReason.FAILED_BY_MODEL, ended.report.end)
        val id = checkNotNull(conversations.view.value.id)
        check(VoiceTests.waitUntil(15_000) { transcript(id).any { it.kind == EventKind.RUN_ENDED } }) { "The run's end was not stored" }
        assertEquals(RunChoice.PINNED, transcript(id).single { it.kind == EventKind.RUN_STARTED }.summary!!.choice)
        assertTrue(conversations.view.value.model == pin.choice)

        TypedTests.bringScreen(screen, compose)
        compose.onNodeWithText(TypedTests.text(R.string.conversation_new)).performClick()
        check(VoiceTests.waitUntil(10_000) { conversations.view.value.id == null }) { "The conversation did not close" }
        assertTrue(conversations.view.value.model == ModelChoice.Auto)
        openMenu()
        compose.onNodeWithText(TypedTests.text(R.string.model_picker, TypedTests.text(R.string.model_auto)), substring = true).assertIsDisplayed()
    }

    // Spec 22.2.4: a conversation of 2,000 steps opens at its newest steps, pages back to its request as the owner scrolls
    // up, and holds at most 5 pages: the newest steps leave the window, and its edge after them loads them again.
    @Test
    fun aConversationOfTwoThousandStepsPagesBackToItsRequestWithinItsWindow() {
        TypedTests.prepare(ScriptedModel(emptyList()))
        val words = "A long conversation"
        val id = seeded(words, STEPS) { step -> "Observation $step" }

        openPast(id)
        openWork()
        // The steps open below their line, which stays where it is, so the newest are at the list's end.
        val newest = hasContentDescription("Step $STEPS,", substring = true)
        compose.waitUntil(60_000) { runCatching { compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToNode(newest) }.isSuccess }
        compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription("Step $STEPS,", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodesWithText(TypedTests.marked(words)).fetchSemanticsNodes().isEmpty())
        // The edge before the window loads the page before it each time it comes into view.
        compose.waitUntil(120_000) {
            compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToIndex(0)
            compose.onAllNodesWithText(TypedTests.marked(words)).fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToKey(TranscriptItems.EDGE_AFTER)
        assertTrue(compose.onAllNodes(hasContentDescription("Step $STEPS,", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    // Spec 22.2.4: a block of 256 KB, stored whole, expands into chunks that scroll to its last line, and its Copy puts the
    // whole block on the clipboard, marked sensitive (B78).
    @Test
    fun aFullyExpandedBlockOf256KilobytesScrollsToItsLastLineAndItsCopyIsSensitive() {
        TypedTests.prepare(ScriptedModel(emptyList()))
        val body = (1..BLOCK_LINES).joinToString("\n") { String.format(Locale.ROOT, "Line %05d - the quick brown fox jumps over the lazy dog", it) }
        val id = seeded("A large observation", steps = 1) { body }
        val result = transcript(id).single { it.kind == EventKind.RESULT_SENT }
        val stored = runBlocking { graph.conversationTranscript.details(id, result.seq) } as EventDetails.Readable
        assertEquals(0, stored.cut)
        val sent = (stored.event as TranscriptEvent.Run).event as TurnEvent.ResultSent
        val block = listOfNotNull(sent.line, sent.body).joinToString("\n")

        openPast(id)
        openWork()
        val step = hasContentDescription("Step 1,", substring = true)
        compose.waitUntil(15_000) { compose.onAllNodes(step).fetchSemanticsNodes().isNotEmpty() }
        val key = compose.onNode(step).fetchSemanticsNode().config[SemanticsProperties.TestTag].removePrefix("item-")
        compose.onNode(step).performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(copyTag("$key/observation")).fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToKey("$key/observation/${Chunks.of(block).lastIndex}")
        compose.onNodeWithText("Line %05d".format(Locale.ROOT, BLOCK_LINES), substring = true).assertIsDisplayed()

        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToKey("$key/observation")
        compose.onNodeWithTag(copyTag("$key/observation")).performClick()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        try {
            compose.waitUntil(5_000) { clipboard.primaryClip?.description?.label == SensitiveClip.LABEL }
            val clip = checkNotNull(clipboard.primaryClip)
            assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
            assertEquals(block.length, clip.getItemAt(0).text.length)
        } finally {
            clipboard.clearPrimaryClip()
        }
    }

    // Spec 22.2.4 and D35: Android keeps the conversation screen and its menu out of screenshots, recordings and casting until
    // the owner allows them, and his switch works at once for the windows that are open.
    @Test
    fun theOwnersSwitchAllowsAndForbidsScreenshotsOfTheOpenWindowsAtOnce() {
        val before = runBlocking { graph.settings.get(SettingKeys.ALLOW_SCREENSHOTS) }
        fun allow(on: Boolean) = runBlocking { graph.settings.set(SettingKeys.ALLOW_SCREENSHOTS, on) }

        // Whether the screen's window and its menu's are secure: Kestrel's overlays live in the same process and are not the screen's.
        fun windows(): List<Boolean> {
            var secure = emptyList<Boolean>()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val window = compose.activity.window
                val own = setOf(window.attributes.token, window.decorView.windowToken)
                secure = WindowInspector.getGlobalWindowViews().filter { it.isAttachedToWindow }.map { it.layoutParams as WindowManager.LayoutParams }
                    .filter { it.token in own }.map { it.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 }
            }
            return secure
        }
        try {
            allow(false)
            openMenu()
            compose.waitUntil(5_000) { windows() == listOf(true, true) }
            allow(true)
            compose.waitUntil(5_000) { windows() == listOf(false, false) }
            allow(false)
            compose.waitUntil(5_000) { windows() == listOf(true, true) }
        } finally {
            allow(before)
        }
    }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun transcript(id: ConversationId): List<EventSummary> = runBlocking {
        val all = mutableListOf<EventSummary>()
        do {
            val page = graph.conversationTranscript.page(id, all.lastOrNull()?.seq ?: 0)
            all += page
        } while (page.isNotEmpty())
        all
    }

    private fun openMenu() = compose.onNodeWithText(TypedTests.text(R.string.conversation_more)).performClick()

    // The steps of a task stand behind the line of each stretch of its work (spec 22.2.1): the first [lines] closed ones open.
    private fun openWork(lines: Int = 1) {
        val closed = SemanticsMatcher("a closed stretch of work") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(itemTag("${TranscriptItems.WORK}/")) == true
        } and endsWith("expand")
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(TRANSCRIPT_TAG).fetchSemanticsNodes().isNotEmpty() }
        repeat(lines) {
            compose.waitUntil(15_000) { runCatching { compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToNode(closed) }.isSuccess }
            val line = compose.onAllNodes(closed).onFirst().fetchSemanticsNode().config[SemanticsProperties.TestTag]
            compose.onNodeWithTag(line).performClick()
            // In a task longer than the window, the page before its steps comes at once and keeps them, not their line, in sight.
            compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(line) and endsWith("expand")).fetchSemanticsNodes().isEmpty() }
        }
    }

    private fun endsWith(word: String) = SemanticsMatcher("its description ends with $word") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull()?.endsWith(word) == true
    }

    // A closed conversation of the tests' own, whose one command is [words] with the run's marker and whose one run has
    // [steps] steps, each a tap whose observation is [body]: as the engine stores one, through the same store.
    private fun seeded(words: String, steps: Int, body: (Int) -> String): ConversationId = runBlocking {
        val id = ConversationId.random()
        val at = System.currentTimeMillis()
        val request = TypedTests.marked(words)
        graph.conversationStore.save(ConversationSnapshot(id, at, at + 1, testMode = true, records = listOf(CommandRecord(1, at, InputChannel.TEXT, request))))
        TypedTests.own(id)
        val run = ConversationId.random().value
        val usage = TokenUsage(input = 1_000, output = 20, cacheRead = 0, cacheWrite = 0, reasoning = 0, estimated = false)
        val events = buildList<TranscriptEvent> {
            add(TranscriptEvent.OwnerLine(OwnerLineKind.REQUEST, request, InputChannel.TEXT))
            add(TranscriptEvent.Run(TurnEvent.RunStarted(run, RunKind.AGENT, RunCause.COMMAND, "scripted", "scripted", "scripted")))
            for (step in 1..steps) {
                add(TranscriptEvent.Run(TurnEvent.RequestSent(run, step, step, ModelRole.LIGHTWEIGHT, "scripted")))
                add(
                    TranscriptEvent.Run(
                        TurnEvent.ResponseReceived(
                            run, step, 500, null, ThinkingKind.NONE, null, listOf(ModelCall("call-$step", "tap", JsonObject(emptyMap()))), null,
                            StopReason.TOOL_CALL, usage, credits = 0.0, usd = 0.0, costEstimated = false, hidden = false,
                        ),
                    ),
                )
                add(TranscriptEvent.Run(TurnEvent.ResultSent(run, "call-$step", step, step, "tap", CallStatus.DONE, "Result (step $step): tapped.", body(step), false, 100)))
            }
            add(TranscriptEvent.Run(TurnEvent.RunEnded(run, EndReason.FINISHED, false, steps, steps, steps * 600L, steps * 600L, 0.0, usage)))
        }
        events.chunked(APPEND_BATCH).forEach { batch ->
            checkNotNull(graph.conversationTranscript.append(id, batch.map { PendingEvent(id, 1, it, at) })) { "The seeded conversation is gone" }
        }
        id
    }

    // Conversation [id]'s transcript, from the past conversations' list, found by the run's marker.
    private fun openPast(id: ConversationId) {
        compose.onNodeWithText(TypedTests.text(R.string.conversation_more)).performClick()
        compose.onNodeWithText(TypedTests.text(R.string.past_title)).performClick()
        compose.onNodeWithTag(PAST_SEARCH_TAG).performTextInput(TypedTests.marker)
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag(pastRowTag(id)).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag(PAST_READING_TAG).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag(pastRowTag(id)).performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(TRANSCRIPT_TAG).fetchSemanticsNodes().isNotEmpty() }
    }

    private companion object {
        const val STEPS = 2_000
        const val BLOCK_LINES = 4_400
        const val APPEND_BATCH = 500
    }
}
