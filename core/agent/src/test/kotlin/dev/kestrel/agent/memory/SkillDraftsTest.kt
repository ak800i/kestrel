package dev.kestrel.agent.memory

import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.testing.FakeLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

class SkillDraftsTest {
    private val staged = DraftStaging.Staged("group-1", 2, "Fixtures open")
    private val failures = mutableListOf<String>()

    // Plan 8H, Task 8's recheck: every draft has a stated time limit. A draft past it is cancelled on time, reported by its
    // class, ends as failed and frees its offer, so that a new yes drafts it again.
    @Test
    fun aDraftPastItsLimitIsCancelledReportedAndFreesItsOffer() = runTest(timeout = 10.seconds) {
        val drafts = SkillDrafts(backgroundScope, { FakeLog() }, {}, LIMIT) { _, error -> failures += error.javaClass.simpleName }
        var cancelled = false

        val first = async {
            drafts.draft(OFFER) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
        }
        runCurrent()
        assertEquals(OfferDraftState.Drafting, drafts.states.value[OFFER])
        testScheduler.advanceTimeBy(LIMIT - 1)
        runCurrent()
        assertEquals(false, cancelled)

        testScheduler.advanceTimeBy(1)
        runCurrent()

        assertEquals(true, cancelled)
        assertEquals(true, first.isCompleted)
        assertNull(first.await())
        assertEquals(listOf("TimeoutCancellationException"), failures)
        assertEquals(OfferDraftState.Ended(null), drafts.states.value[OFFER])
        assertEquals(staged, drafts.draft(OFFER) { staged })
        assertEquals(OfferDraftState.Ended(staged), drafts.states.value[OFFER])
    }

    // Plan 8H, Task 8's recheck: a draft's end is kept with its registration, whatever ends it: a draft whose flight was
    // cancelled before it could start (its scope ended) is no longer Drafting, and its offer is free.
    @Test
    fun aDraftThatNeverStartedEndsAsFailedAndFreesItsOffer() = runTest {
        val ended = CoroutineScope(Job()).apply { cancel() }
        val drafts = SkillDrafts(ended, { FakeLog() }, {}) { _, error -> failures += error.javaClass.simpleName }
        var ran = false

        val thrown = runCatching { drafts.draft(OFFER) { staged.also { ran = true } } }.exceptionOrNull()

        assertEquals(true, thrown is CancellationException)
        assertEquals(false, ran)
        assertEquals(OfferDraftState.Ended(null), drafts.states.value[OFFER])
        assertEquals("SkillDrafts(running=0)", drafts.toString())
    }

    private companion object {
        const val OFFER = "offer-1"
        const val LIMIT = 1_000L
    }
}
