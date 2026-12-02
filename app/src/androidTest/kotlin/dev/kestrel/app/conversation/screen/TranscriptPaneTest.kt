package dev.kestrel.app.conversation.screen

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.transcript.KestrelLineKind
import dev.kestrel.conversation.transcript.PendingEvent
import dev.kestrel.conversation.transcript.TranscriptArchive
import dev.kestrel.conversation.transcript.TranscriptDetailsRead
import dev.kestrel.conversation.transcript.TranscriptEvent
import dev.kestrel.conversation.transcript.TranscriptRow
import dev.kestrel.conversation.transcript.TranscriptStore
import dev.kestrel.conversation.transcript.TranscriptSummaryRead
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId

/** The transcript's pane with its window of pages on kestrel-api37 (spec 22.2.4; plan 8B). */
class TranscriptPaneTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val id = ConversationId("0123456789abcdef0123456789abcdef")
    private val card = OwnerCard(4, "Which one?", listOf(CardChoice.Yes, CardChoice.No), question = 4, kind = QuestionKind.YES_NO)
    private val host = TranscriptHost(copy = {}, openLink = {}, screenshot = { _, _ -> null }, openReference = {})

    @After
    fun end() = scope.cancel()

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
        // About one frame of the screen, in which the window's reads and the items' build go on.
        const val FRAME_MILLIS = 16L
    }
}
