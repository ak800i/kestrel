package dev.kestrel.app.conversation.screen

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.DecisionKind
import dev.kestrel.agent.transcript.MessageKind
import dev.kestrel.agent.transcript.ModelCall
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.ThinkingKind
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.transcript.KestrelLineKind
import dev.kestrel.conversation.transcript.OwnerLineKind
import dev.kestrel.conversation.transcript.PendingEvent
import dev.kestrel.conversation.transcript.TranscriptArchive
import dev.kestrel.conversation.transcript.TranscriptDetailsRead
import dev.kestrel.conversation.transcript.TranscriptEvent
import dev.kestrel.conversation.transcript.TranscriptRow
import dev.kestrel.conversation.transcript.TranscriptStore
import dev.kestrel.conversation.transcript.TranscriptSummaryRead
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.profiles.ModelRole
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId

// Resolve the edge and scroll on the same UI turn: an incoming page can change the index between two test actions.
internal fun SemanticsNodeInteraction.scrollToLaterPage(): Boolean {
    val indexForKey = fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
    var more = false
    performSemanticsAction(SemanticsActions.ScrollToIndex) { scroll ->
        val index = indexForKey(TranscriptItems.EDGE_AFTER)
        more = index >= 0
        if (more) scroll(index)
    }
    return more
}

/** The transcript's pane with its window of pages (spec 22.2.4; plan 8B). */
class TranscriptPaneTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val id = ConversationId("0123456789abcdef0123456789abcdef")
    private val card = OwnerCard(4, "Which one?", listOf(CardChoice.Yes, CardChoice.No), question = 4, kind = QuestionKind.YES_NO)
    private val host = TranscriptHost(copy = {}, openLink = {}, screenshot = { _, _ -> null }, openReference = {})

    @After
    fun end() = scope.cancel()

    @Test
    fun aLongTaskOpensAtItsFirstStepBelowTheTappedLine() {
        val shown = mutableStateOf<OpenTranscript?>(null)
        compose.setContent { shown.value?.let { key(it) { ShowTask(it, live = false) } } }
        for (count in listOf(10, 120, 150, 500)) {
            val (open, _) = task(count, live = false)
            compose.runOnIdle { shown.value = open }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Finished.").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Finished.").assertIsDisplayed()
            openSteps(open)
            open.close()
        }
    }

    @Test
    fun aRunningTaskKeepsItsFirstStepInSightAsMoreStepsArrive() {
        val (open, store) = task(500, live = true)
        compose.setContent { ShowTask(open, live = true) }
        openSteps(open)
        val arrived = step(501) + TranscriptEvent.KestrelLine(KestrelLineKind.SAID, "Still working.")
        val last = runBlocking { checkNotNull(store.append(id, arrived.map { PendingEvent(id, 1, it, 1_000) })).last() }
        compose.waitUntil(10_000) { open.pager.window.value.outline.last().seq == last }
        compose.onNodeWithTag(itemTag("run/r1/0")).assertIsDisplayed()
        val list = compose.onNodeWithTag(TRANSCRIPT_TAG)
        compose.waitUntil(30_000) { !list.scrollToLaterPage() }
        list.performScrollToKey("run/r501/0")
        compose.onNodeWithTag(itemTag("run/r501/0")).assertIsDisplayed()
    }

    @Composable
    private fun ShowTask(open: OpenTranscript, live: Boolean) {
        MaterialTheme {
            TranscriptPane(open, emptyList(), null, null, null, live, ZoneId.of("UTC"), { 0L }, host, {}, Modifier.fillMaxSize())
        }
    }

    private fun openSteps(open: OpenTranscript) {
        compose.waitUntil(10_000) { open.pager.window.value.run { full || atStart } && compose.onAllNodesWithTag(itemTag("worked/1/$START")).fetchSemanticsNodes().isNotEmpty() }
        val line = compose.onNodeWithTag(itemTag("worked/1/$START"))
        val top = line.fetchSemanticsNode().boundsInRoot.top
        line.performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription("Step ", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        val first = compose.onNodeWithTag(itemTag("run/r1/0"))
        assertTrue("Step 1 is missing. Visible: ${visibleSteps()}", first.isDisplayed())
        assertEquals(top, line.fetchSemanticsNode().boundsInRoot.top)
        assertTrue(first.fetchSemanticsNode().boundsInRoot.top >= line.fetchSemanticsNode().boundsInRoot.bottom)
    }

    private fun visibleSteps() = compose.onAllNodes(hasContentDescription("Step ", substring = true)).fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] }

    private val usage = TokenUsage(100, 20, 0, 0, 0, false)

    private fun step(n: Int) = listOf(
        TurnEvent.RequestSent("run", n, n, ModelRole.LIGHTWEIGHT, "scripted"),
        TurnEvent.ResponseReceived(
            "run", n, 500, null, ThinkingKind.NONE, null, listOf(ModelCall("call-$n", "tap", JsonObject(emptyMap()))), null,
            StopReason.TOOL_CALL, usage, credits = 0.0, usd = 0.0, costEstimated = false, hidden = false,
        ),
        TurnEvent.CallDecided("run", "call-$n", n, "tap", null, DecisionKind.RUN, null, null),
        TurnEvent.ResultSent("run", "call-$n", n, n, "tap", CallStatus.DONE, "Result (step $n): tapped \"Button $n\".", null, false, 100),
    ).map { TranscriptEvent.Run(it) }

    private fun task(count: Int, live: Boolean): Pair<OpenTranscript, TranscriptStore> {
        val store = TranscriptStore(GatedArchive(CompletableDeferred(Unit)))
        val events = buildList {
            repeat(START - 1) { add(TranscriptEvent.KestrelLine(KestrelLineKind.NOTE, "Earlier message $it")) }
            add(TranscriptEvent.OwnerLine(OwnerLineKind.REQUEST, "Tap the numbered buttons", InputChannel.TEXT))
            add(TranscriptEvent.Run(TurnEvent.RunStarted("run", RunKind.AGENT, RunCause.COMMAND, "scripted", "scripted", "scripted")))
            for (n in 1..count) {
                addAll(step(n))
                if (n % 20 == 0) add(TranscriptEvent.Run(TurnEvent.MessageSent("run", n, MessageKind.STEPS_LEFT, "Steps remaining: ${count - n}")))
            }
            if (!live) {
                add(TranscriptEvent.Run(TurnEvent.RunEnded("run", EndReason.FINISHED, false, count, count, 600L * count, 600L * count, 0.0, usage)))
                add(TranscriptEvent.KestrelLine(KestrelLineKind.ANSWER, "Finished."))
            }
        }
        runBlocking { store.append(id, events.map { PendingEvent(id, 1, it, 1_000) }) }
        val open = OpenTranscript(id, store, scope) { _, error -> throw error }
        return open to store
    }

    // Spec 22.2.4: the open question is always in sight: below the list while the first page loads, the list's last item
    // while its place is on the screen, and below the list again while the owner reads higher up in the window (review I2
    // and M5 of Task 8).
    @Test
    fun theOpenQuestionStandsBelowTheListWheneverItsPlaceIsNotOnTheScreen() {
        val opened = CompletableDeferred<Unit>()
        val store = TranscriptStore(GatedArchive(opened))
        runBlocking { store.append(id, (1..60).map { PendingEvent(id, 1, TranscriptEvent.KestrelLine(KestrelLineKind.SAID, "Line $it"), 1_000) }) }
        val open = OpenTranscript(id, store, scope) { _, error -> throw error }
        val inline = itemTag(TranscriptItems.cardKey(card))
        compose.setContent {
            MaterialTheme {
                TranscriptPane(
                    open, emptyList(), null, null, card, live = true, ZoneId.of("Europe/Belgrade"), { 0L }, host,
                    cardRow = { Text(it.text) }, modifier = Modifier.fillMaxSize(),
                )
            }
        }

        compose.onNodeWithTag(CARD_BELOW_TAG).assertIsDisplayed()
        opened.complete(Unit)
        compose.waitUntil(5_000) { compose.onAllNodesWithTag(CARD_BELOW_TAG).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag(inline).assertIsDisplayed()

        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToIndex(0)
        compose.waitForIdle()

        compose.onNodeWithTag(CARD_BELOW_TAG).assertIsDisplayed()
        val list = compose.onNodeWithTag(TRANSCRIPT_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue(compose.onAllNodesWithTag(inline).fetchSemanticsNodes().none { it.layoutInfo.isPlaced && it.boundsInRoot.overlaps(list) })
    }

    // Review M4 of plan 8B: the card never stands in two places in one frame, also not in the frame in which its item first
    // comes, before the list knows where that item is.
    @Test
    fun theOpenQuestionNeverStandsInTwoPlacesInOneFrame() {
        val opened = CompletableDeferred<Unit>()
        val store = TranscriptStore(GatedArchive(opened))
        runBlocking { store.append(id, (1..3).map { PendingEvent(id, 1, TranscriptEvent.KestrelLine(KestrelLineKind.SAID, "Line $it"), 1_000) }) }
        val open = OpenTranscript(id, store, scope) { _, error -> throw error }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                TranscriptPane(
                    open, emptyList(), null, null, card, live = true, ZoneId.of("Europe/Belgrade"), { 0L }, host,
                    cardRow = { Text(it.text) }, modifier = Modifier.fillMaxSize(),
                )
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag(CARD_BELOW_TAG).assertExists()

        opened.complete(Unit)
        val until = System.currentTimeMillis() + 10_000
        while (compose.onAllNodesWithTag(CARD_BELOW_TAG).fetchSemanticsNodes().isNotEmpty()) {
            check(System.currentTimeMillis() < until) { "The card did not come into the list" }
            Thread.sleep(FRAME_MILLIS)
            compose.mainClock.advanceTimeByFrame()
            assertTrue("The card stood in two places in one frame", placedCards() <= 1)
        }

        assertEquals(1, placedCards())
        compose.onNodeWithTag(itemTag(TranscriptItems.cardKey(card))).assertIsDisplayed()
    }

    // The card's words wherever they are drawn.
    private fun placedCards() = compose.onAllNodesWithText(card.text).fetchSemanticsNodes().count { it.layoutInfo.isPlaced }

    // The transcript's table in memory, whose reads of the newest page wait for [opened], as a slow first read would.
    private class GatedArchive(private val opened: CompletableDeferred<Unit>) : TranscriptArchive {
        private val rows = mutableListOf<TranscriptSummaryRead>()
        private val details = mutableMapOf<Long, ByteArray>()

        override suspend fun append(conversation: String, rows: List<TranscriptRow>, detailsLimit: Long): List<Long> = synchronized(this) {
            rows.map { row ->
                val seq = this.rows.size + 1L
                this.rows += TranscriptSummaryRead(row.id, seq, row.command, row.runId, row.kind, row.atWall, row.summary, removed = false)
                details[seq] = row.details
                seq
            }
        }

        override suspend fun page(conversation: String, afterSeq: Long, limit: Int) = synchronized(this) { rows.filter { it.seq > afterSeq }.take(limit) }

        override suspend fun before(conversation: String, beforeSeq: Long, limit: Int): List<TranscriptSummaryRead> {
            opened.await()
            return synchronized(this) { rows.filter { it.seq < beforeSeq }.takeLast(limit) }
        }

        override suspend fun ofKinds(conversation: String, kinds: Set<String>) = synchronized(this) { rows.filter { it.kind in kinds } }

        override suspend fun ofRun(conversation: String, run: String) = synchronized(this) { rows.filter { it.runId == run } }

        override suspend fun details(conversation: String, seq: Long): TranscriptDetailsRead =
            synchronized(this) { details[seq] }?.let(TranscriptDetailsRead::Readable) ?: TranscriptDetailsRead.Gone
    }

    private companion object {
        const val START = 41

        // About one frame of the screen, in which the window's reads and the items' build go on.
        const val FRAME_MILLIS = 16L
    }
}
