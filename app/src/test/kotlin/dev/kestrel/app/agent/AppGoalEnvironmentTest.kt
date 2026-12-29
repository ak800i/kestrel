package dev.kestrel.app.agent

import dev.kestrel.screen.act.Touch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The touch watcher of a goal's round (design D19 of sub-project 5), which AppGoalEnvironment starts (plan 7D). */
@OptIn(ExperimentalCoroutinesApi::class)
class AppGoalEnvironmentTest {
    @Test
    fun aRoundThatIsCancelledWhileTheWatcherStartsStopsTheWatcherAgain() = runTest {
        var stopped = 0
        val adding = CompletableDeferred<Boolean>()
        val start = launch {
            startWatcherOrStop(start = { adding.await() }, stop = { delay(10); stopped++ })
        }
        runCurrent()

        start.cancel()
        runCurrent()
        testScheduler.advanceUntilIdle()

        assertTrue(start.isCancelled)
        assertEquals(1, stopped)
    }

    @Test
    fun aStartThatThrowsStopsTheWatcherAndRethrows() = runTest {
        var stopped = 0

        val thrown = runCatching {
            startWatcherOrStop(start = { throw IllegalStateException() }, stop = { stopped++ })
        }.exceptionOrNull()

        assertTrue(thrown is IllegalStateException)
        assertEquals(1, stopped)
    }

    @Test
    fun theOwnersTouchPausesTheGoalBeforeItsLogEntryWhichOutlivesTheRound() = runTest {
        val finger = Touch(owner = true, deviceId = 5, source = 4098, toolType = 1, flags = 0, sinceNodeActionMillis = null)
        val events = mutableListOf<String>()
        val slow = CompletableDeferred<Unit>()
        val touches = ownersTouches(flowOf(finger.copy(owner = false), finger), backgroundScope) {
            slow.await()
            events += "logged"
        }

        val round = launch {
            touches.collect {
                events += "paused"
                // The pause ends the round, which cancels this collection.
                currentCoroutineContext().cancel()
                awaitCancellation()
            }
        }
        runCurrent()
        assertEquals("the pause waits for no write", listOf("paused"), events)
        assertTrue(round.isCancelled)

        slow.complete(Unit)
        runCurrent()
        assertEquals(listOf("paused", "logged"), events)
    }
}
