package dev.kestrel.app.conversation.screen

import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.KestrelLineKind
import dev.kestrel.conversation.transcript.TranscriptEvent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.ContinuationInterceptor

/** The cache of the expanded rows' details (spec 22.2.4; plan 8B). */
class DetailsCacheTest {
    private fun line(chars: Int) = EventDetails.Readable(TranscriptEvent.KestrelLine(KestrelLineKind.SAID, "x".repeat(chars)), 0)

    private val failures = mutableListOf<Pair<String, Throwable>>()

    private fun TestScope.cache(background: CoroutineDispatcher = StandardTestDispatcher(testScheduler), read: suspend (Long) -> EventDetails) =
        DetailsCache(read, backgroundScope, { what, error -> failures += what to error }, background)

    private fun TestScope.show(cache: DetailsCache, vararg seqs: Long) {
        cache.show(seqs.toSet())
        testScheduler.runCurrent()
    }

    // Spec 22.2.4: a row's details are read only when it expands, once, never on the caller's thread but on the cache's own
    // dispatcher.
    @Test
    fun aRowsDetailsAreReadOnceOnTheCachesDispatcherAndNeverOnTheCallersThread() = runTest {
        val asked = mutableListOf<Long>()
        val background = StandardTestDispatcher(testScheduler)
        val dispatchers = mutableSetOf<ContinuationInterceptor?>()
        val cache = cache(background) { seq ->
            asked += seq
            dispatchers += currentCoroutineContext()[ContinuationInterceptor]
            line(10)
        }

        cache.show(setOf(1L, 2L))
        val before = asked.toList()
        testScheduler.runCurrent()
        show(cache, 1L, 2L)

        assertTrue(before.isEmpty())
        assertEquals(listOf(1L, 2L), asked.sorted())
        assertEquals(setOf<ContinuationInterceptor?>(background), dispatchers)
        assertEquals(setOf(1L, 2L), cache.held.value.details.keys)
    }

    // Plan 8B: a read that fails is reported by its class, crashes nothing, and its row says so instead of "Loading…"; it
    // is read again once its row has left the screen and comes back.
    @Test
    fun aReadThatFailsIsReportedAndItsRowIsReadAgainWhenItComesBack() = runTest {
        var failing = true
        val cache = cache { if (failing) throw IOException("the disk failed") else line(10) }

        show(cache, 1L)
        show(cache, 1L)

        assertEquals(setOf(1L), cache.held.value.failed)
        assertEquals(listOf("Reading a transcript's details"), failures.map { it.first })
        failing = false
        show(cache)
        show(cache, 1L)
        assertEquals(setOf(1L), cache.held.value.details.keys)
        assertTrue(cache.held.value.failed.isEmpty())
    }

    // Spec 22.2.4: at most 16 events, the least recently used going first.
    @Test
    fun atMost16EventsAreKeptTheLeastRecentlyUsedGoingFirst() = runTest {
        val cache = cache { line(10) }

        show(cache, *(1L..16L).toList().toLongArray())
        show(cache, 1L)
        show(cache, 17L)

        val kept = cache.held.value.details.keys
        assertEquals(DetailsCache.MAX_EVENTS, kept.size)
        assertTrue(1L in kept && 17L in kept)
        assertFalse(2L in kept)
    }

    // Spec 22.2.4: at most 4 MB of text.
    @Test
    fun atMost4MegabytesOfTextAreKept() = runTest {
        val cache = cache { line(DetailsCache.MAX_TEXT_BYTES / 6) }

        show(cache, 1L, 2L, 3L)
        show(cache, 4L)

        assertEquals(setOf(2L, 3L, 4L), cache.held.value.details.keys)
    }

    // Plan 8B: the rows on the screen keep their details beyond the bound, so none of them waits on "Loading…" for ever;
    // once they leave the screen, the bound takes the least recently used of them.
    @Test
    fun theRowsOnTheScreenKeepTheirDetailsBeyondTheBound() = runTest {
        val asked = mutableListOf<Long>()
        val cache = cache { seq -> line(10).also { asked += seq } }

        show(cache, *(1L..20L).toList().toLongArray())
        show(cache, *(1L..20L).toList().toLongArray())

        assertEquals((1L..20L).toSet(), cache.held.value.details.keys)
        assertEquals((1L..20L).toList(), asked.sorted())

        show(cache, 21L, 22L)

        val kept = cache.held.value.details.keys
        assertEquals(DetailsCache.MAX_EVENTS, kept.size)
        assertTrue(21L in kept && 22L in kept)
    }
}
