package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.memory.OfferDraftState
import dev.kestrel.agent.memory.Recording
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.tools.Tools
import dev.kestrel.app.customization.SkillDrafter
import dev.kestrel.app.customization.screen.OfferDraft
import dev.kestrel.customization.learning.SuggestionDesk
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The transcript's Suggestions cards' "Draft it" (spec 22.8.1; plan 8H, Task 9's review, M2), with a drafter of the test's own. */
class SuggestionReadsTest {
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, MemoryRows(), { 1_000L }, { "id${++ids}" })
    private val desk = SuggestionDesk(store)
    private val recording = Recording("Open the fixtures' button", listOf(RoutineStep(Tools.TAP, key = "open", label = "\"Open\"")), "fixtures.open.button")

    // The offers' draft states, which the drafter keeps as the app's one flight does: Drafting while it runs, then how it ended.
    private val states = MutableStateFlow<Map<String, OfferDraftState>>(emptyMap())
    private val asked = mutableListOf<String>()
    private val reports = mutableListOf<Pair<String, String>>()

    // A drafter whose draft of an offer ends with [end], or throws [failure] after it ended as failed.
    private fun drafter(end: () -> DraftStaging?, failure: Exception? = null) = SkillDrafter { offer ->
        asked += offer
        states.value += offer to OfferDraftState.Drafting
        val staging = end()
        states.value += offer to OfferDraftState.Ended(staging)
        failure?.let { throw it }
        staging
    }

    // "Draft it" goes to the drafter, the cards read the suggestions again after it, and each card follows its draft's
    // end: staged, it waits on the Review tab; gone, the card shows no draft; failed, it says so, and a failure is reported
    // by its class.
    @Test
    fun draftItGoesToTheDrafterAndEachCardFollowsHowItsDraftEnded() = runTest {
        val offers = listOf("fixtures.open.button", "fixtures.close.button", "fixtures.back.button").map { desk.offerSkill(it, recording.copy(signature = it), null)!!.id }
        val ends = listOf<Pair<() -> DraftStaging?, Exception?>>(
            { DraftStaging.Staged("group-1", 2, "Fixtures open") } to null,
            { DraftStaging.Gone } to null,
            { null } to IllegalStateException("The test's drafter failed"),
        )
        val seen = offers.zip(ends).map { (offer, end) ->
            val reads = SuggestionReads(backgroundScope, desk, drafter(end.first, end.second), states, {}) { what, error -> reports += what to error.javaClass.simpleName }

            reads.draft(offer)
            // runCurrent, because advanceUntilIdle leaves the background scope's work, where the cards read and draft.
            runCurrent()

            reads.drafts.value[offer] to reads.waiting.value?.map { it.id }?.toSet()
        }

        assertEquals(offers, asked)
        assertEquals(listOf(OfferDraft.WAITS, null, OfferDraft.FAILED), seen.map { it.first })
        assertEquals(List(3) { offers.toSet() }, seen.map { it.second })
        assertEquals(listOf("Drafting a skill" to "IllegalStateException"), reports)
    }
}
