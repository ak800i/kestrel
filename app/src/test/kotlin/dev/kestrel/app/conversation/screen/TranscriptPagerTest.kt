package dev.kestrel.app.conversation.screen

import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.TurnSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The window of pages over a conversation's transcript (spec 22.2.4; plan 8B). */
class TranscriptPagerTest {
    private class Reads(count: Int) : TranscriptReads {
        val events = (1..count).map { summary(it.toLong()) }.toMutableList()
        var reads = 0
        val arrivals = MutableSharedFlow<List<EventSummary>>()

        override suspend fun after(afterSeq: Long, limit: Int): List<EventSummary> {
            reads++
            return events.filter { it.seq > afterSeq }.take(limit)
        }

        override suspend fun before(beforeSeq: Long, limit: Int): List<EventSummary> {
            reads++
            return events.filter { it.seq < beforeSeq }.takeLast(limit)
        }

        override suspend fun runs(): List<EventSummary> = events.filter { it.kind == EventKind.RUN_STARTED || it.kind == EventKind.RUN_ENDED }

        override val appended: Flow<List<EventSummary>> = arrivals
    }

    private fun TestScope.pager(reads: Reads): TranscriptPager =
        TranscriptPager(reads, backgroundScope, StandardTestDispatcher(testScheduler)).also {
            it.start()
            testScheduler.runCurrent()
        }

    private fun TestScope.repeatSettled(times: Int, change: () -> Unit) = repeat(times) {
        change()
        testScheduler.runCurrent()
    }

    @Test
    fun theWindowOpensAtTheNewestPageAndKnowsWhereItStands() = runTest {
        val long = pager(Reads(250)).window.value
        val short = pager(Reads(50)).window.value

        assertEquals((151L..250L).toList(), long.events.map { it.seq })
        assertEquals(false to true, long.atStart to long.atEnd)
        assertEquals(1, long.firstEventCommand)
        assertTrue(short.loaded && short.atStart && short.atEnd)
        assertEquals(50, short.events.size)
    }

    // Spec 22.2.4: a conversation of 2,000 steps never holds more than 5 pages of summaries.
    @Test
    fun scrollingUpLoadsOlderPagesAndKeepsAtMostFivePages() = runTest {
        val pager = pager(Reads(6_000))

        repeatSettled(10) { pager.nearStart() }

        val window = pager.window.value
        assertEquals((4_901L..5_400L).toList(), window.events.map { it.seq })
        assertEquals(TranscriptPager.MAX_EVENTS, window.events.size)
        assertFalse(window.atStart || window.atEnd)
    }

    @Test
    fun scrollingDownLoadsNewerPagesUntilTheNewest() = runTest {
        val pager = pager(Reads(6_000))
        repeatSettled(10) { pager.nearStart() }

        repeatSettled(7) { pager.nearEnd() }

        val window = pager.window.value
        assertTrue(window.atEnd)
        assertEquals((5_501L..6_000L).toList(), window.events.map { it.seq })
    }

    // Spec 22.2.4: the open command's newest events come from memory as they arrive; a gap between the window and what came
    // is read from the store.
    @Test
    fun theNewestEventsComeFromMemoryAndAGapIsReadFromTheStore() = runTest {
        val reads = Reads(250)
        val pager = pager(reads)
        val before = reads.reads

        reads.events += summary(251)
        reads.arrivals.emit(listOf(summary(251)))
        testScheduler.runCurrent()
        val fromMemory = pager.window.value.events.last().seq
        val readsAfterMemory = reads.reads
        reads.events += (252L..255L).map { summary(it) }
        reads.arrivals.emit(listOf(summary(255)))
        testScheduler.runCurrent()

        assertEquals(251L, fromMemory)
        assertEquals(before, readsAfterMemory)
        assertEquals((151L..255L).toList(), pager.window.value.events.map { it.seq })
    }

    // While the owner reads older pages, the newest events wait in the store; the runs' ends, which the footers and the
    // total read, still follow.
    @Test
    fun whileTheOwnerReadsOlderPagesTheNewestWaitAndTheRunsFollow() = runTest {
        val reads = Reads(1_000)
        val pager = pager(reads)
        repeatSettled(5) { pager.nearStart() }
        val ended = summary(1_001, EventKind.RUN_ENDED)

        reads.events += ended
        reads.arrivals.emit(listOf(ended))
        testScheduler.runCurrent()

        val window = pager.window.value
        assertFalse(window.atEnd)
        assertTrue(window.events.none { it.seq == 1_001L })
        assertEquals(1_001L, window.runs.last().seq)
    }

    private companion object {
        fun summary(seq: Long, kind: EventKind = EventKind.RESULT_SENT): EventSummary =
            EventSummary("e$seq", seq, 1, "run", kind, 0, TurnSummary(), removed = false)
    }
}
