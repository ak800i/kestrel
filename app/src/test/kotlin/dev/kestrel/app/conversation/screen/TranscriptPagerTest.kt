package dev.kestrel.app.conversation.screen

import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.TranscriptStore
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
import java.io.IOException

/** The window of pages over a conversation's transcript (spec 22.2.4; plan 8B). */
class TranscriptPagerTest {
    private class Reads(count: Int) : TranscriptReads {
        val events = (1..count).map { summary(it.toLong()) }.toMutableList()
        var reads = 0

        // The next [failing] reads throw, as a damaged or full database's would.
        var failing = 0
        val arrivals = MutableSharedFlow<List<EventSummary>>()

        override suspend fun after(afterSeq: Long, limit: Int): List<EventSummary> {
            read()
            return events.filter { it.seq > afterSeq }.take(limit)
        }

        override suspend fun before(beforeSeq: Long, limit: Int): List<EventSummary> {
            read()
            return events.filter { it.seq < beforeSeq }.takeLast(limit)
        }

        private fun read() {
            reads++
            if (failing > 0) {
                failing--
                throw IOException("the disk failed")
            }
        }

        override suspend fun outline(): List<EventSummary> = events.filter { it.kind in TranscriptStore.OUTLINE }

        override val appended: Flow<List<EventSummary>> = arrivals
    }

    private val failures = mutableListOf<String>()

    private fun TestScope.pager(reads: Reads): TranscriptPager =
        TranscriptPager(reads, backgroundScope, { what, _ -> failures += what }, StandardTestDispatcher(testScheduler)).also { testScheduler.runCurrent() }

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

    // Plan 8B: a gap longer than the window is read from the newest back, never more than the window holds, and the
    // window then holds the newest events alone, with every run.
    @Test
    fun aGapLongerThanTheWindowReadsOnlyTheNewestWindow() = runTest {
        val reads = Reads(250)
        val pager = pager(reads)
        val before = reads.reads

        reads.events += (251L..2_000L).map { summary(it) }
        reads.events += summary(2_001, EventKind.RUN_ENDED)
        reads.arrivals.emit(listOf(summary(2_001, EventKind.RUN_ENDED)))
        testScheduler.runCurrent()

        val window = pager.window.value
        assertEquals((1_502L..2_001L).toList(), window.events.map { it.seq })
        assertEquals(TranscriptPager.MAX_EVENTS / TranscriptPager.PAGE, reads.reads - before)
        assertTrue(window.atEnd && !window.atStart)
        assertEquals(2_001L, window.runs.last().seq)
    }

    // Plan 8B: a read that fails is reported by its class and crashes nothing: a failed first read says so and is tried
    // again with the next events, and a failed page leaves the window as it was until the list asks again.
    @Test
    fun aReadThatFailsKeepsTheWindowAndIsTriedAgain() = runTest {
        val reads = Reads(1_000).apply { failing = 1 }
        val pager = pager(reads)
        assertTrue(pager.window.value.failed && !pager.window.value.loaded)

        reads.events += summary(1_001)
        reads.arrivals.emit(listOf(summary(1_001)))
        testScheduler.runCurrent()
        val opened = pager.window.value
        reads.failing = 1
        repeatSettled(1) { pager.nearStart() }
        val kept = pager.window.value
        repeatSettled(1) { pager.nearStart() }

        assertTrue(opened.loaded && !opened.failed)
        assertEquals((902L..1_001L).toList(), opened.events.map { it.seq })
        assertEquals(opened, kept)
        assertEquals((802L..1_001L).toList(), pager.window.value.events.map { it.seq })
        assertEquals(listOf("Reading a transcript", "Reading a transcript"), failures)
    }

    // An ended command of more steps than the window holds stands in one row, so the list shows all its items at once and each
    // page gives it no new one: loading on by itself must stop before the window would let the newest answer go.
    @Test
    fun aListThatShowsTheNewestAnswerNeverLoadsItOutOfTheWindow() = runTest {
        val reads = Reads(TranscriptPager.MAX_EVENTS + TranscriptPager.PAGE)
        val pager = pager(reads)
        val watch = EdgeWatch()

        repeat(20) {
            val window = pager.window.value
            val whole = ListView(first = 0, last = 3, count = 4)
            if (watch.seen(whole, window.events.first().seq.takeUnless { window.atStart }, after = null, window.full) == WindowEdge.START) pager.nearStart()
            testScheduler.runCurrent()
        }

        val window = pager.window.value
        assertTrue(window.atEnd)
        assertEquals(reads.events.last().seq, window.events.last().seq)
        // Once he opens the command's row and scrolls up in it, the newest answer is out of sight, and the older page comes.
        assertEquals(WindowEdge.START, watch.seen(ListView(first = 0, last = 9, count = 500), window.events.first().seq, after = null, window.full))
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
