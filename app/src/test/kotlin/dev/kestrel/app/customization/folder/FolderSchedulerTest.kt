package dev.kestrel.app.customization.folder

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** When the owner's folder is scanned (main spec 22.4.3; plan 8D), by a TestScope's virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class FolderSchedulerTest {
    // Spec 22.4.3: when Kestrel starts, when a screen comes to the front, and every minute while one is in front.
    @Test
    fun aSyncRunsAtTheStartWhenAScreenComesToTheFrontAndEveryMinuteWhileOneIsThere() = runTest {
        var syncs = 0
        val scheduler = FolderScheduler(backgroundScope, { syncs++ }, { _, e -> throw e }, 1.minutes)

        scheduler.start()
        runCurrent()
        scheduler.shown()
        runCurrent()
        advanceTimeBy(3.minutes + 1.seconds)
        val whileShown = syncs
        scheduler.hidden()
        advanceTimeBy(5.minutes)

        assertEquals(5, whileShown)
        assertEquals(5, syncs)
    }

    // A second screen in front adds no second minute's timer, and only the last one to leave stops it.
    @Test
    fun twoScreensInFrontShareOneTimer() = runTest {
        var syncs = 0
        val scheduler = FolderScheduler(backgroundScope, { syncs++ }, { _, e -> throw e }, 1.minutes)
        scheduler.start()
        runCurrent()

        scheduler.shown()
        scheduler.shown()
        runCurrent()
        scheduler.hidden()
        advanceTimeBy(2.minutes + 1.seconds)
        scheduler.hidden()
        advanceTimeBy(2.minutes)

        assertEquals(1 + 1 + 2, syncs)
    }

    // Requests that come while a sync runs coalesce into one more sync, and a failure is reported without ending the scheduler.
    @Test
    fun requestsDuringASyncCoalesceAndAFailureIsReported() = runTest {
        val held = CompletableDeferred<Unit>()
        var syncs = 0
        val reported = mutableListOf<String>()
        val scheduler = FolderScheduler(
            backgroundScope,
            {
                syncs++
                if (syncs == 1) held.await()
                if (syncs == 2) error("the provider failed")
            },
            { what, _ -> reported += what },
            1.minutes,
        )

        scheduler.start()
        runCurrent()
        repeat(3) { scheduler.changed() }
        held.complete(Unit)
        runCurrent()
        scheduler.changed()
        runCurrent()

        assertEquals(3, syncs)
        assertEquals(listOf("The scan of Kestrel's folder"), reported)
    }
}
