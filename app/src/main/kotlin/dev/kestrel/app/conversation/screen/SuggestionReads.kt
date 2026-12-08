package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.memory.OfferDraftState
import dev.kestrel.app.customization.SkillDrafter
import dev.kestrel.app.customization.screen.OfferDraft
import dev.kestrel.customization.learning.SuggestionDesk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * What the transcript's Suggestions cards read and do (spec 22.8.1; plans 8E and 8H): the owner's suggestions that wait
 * ([waiting], null until the first read ends), a new read of them, Accept, Edit and Reject by a suggestion's id, and a
 * skill offer's "Draft it" ([draft]), whose progress the card shows ([drafts]) and whose staged draft it opens on the
 * Review tab ([openReview]). [NONE] has none.
 */
internal class TranscriptSuggestions(
    val waiting: StateFlow<List<SuggestionRef>?>,
    val drafts: StateFlow<Map<String, OfferDraft>>,
    val read: () -> Unit,
    val accept: (String) -> Unit,
    val edit: (String) -> Unit,
    val reject: (String) -> Unit,
    val draft: (String) -> Unit,
    val openReview: () -> Unit,
) {
    override fun toString(): String = "TranscriptSuggestions(waiting=${waiting.value?.size}, drafts=${drafts.value.size})"

    companion object {
        val NONE = TranscriptSuggestions(MutableStateFlow(emptyList()), MutableStateFlow(emptyMap()), {}, {}, {}, {}, {}, {})
    }
}

/**
 * The owner's suggestions for the conversation screen's Suggestions cards (spec 22.8.1; plans 8E and 8H): [read] reads
 * those that wait from [desk] in [scope], whose store reads off the main thread, and a newer read replaces one that has not
 * ended, so that none lands late. [answer] answers one through the desk and reads again; an accepted suggestion, a route
 * line or a memory entry (plan 8H), is a change of the owner's store that his folder may publish ([changed], as the
 * Customizations screen's approved changes do). [draft] drafts a skill offer's skill through [drafter], outside a round
 * and whatever the learning switch says, because it is the owner's own act; the draft is the offer's one flight in the
 * app's scope (plan 8H, review I2), whose state [drafts] follows ([offerDrafts]), also after the screen was left: staged,
 * the draft waits on the Review tab; failed, the offer still waits; gone, the offer went meanwhile.
 * A failure is reported to [report] by its class, and the cards keep what they showed; the next read tries again. Only the
 * main thread calls [read], [answer] and [draft].
 */
internal class SuggestionReads(
    private val scope: CoroutineScope,
    private val desk: SuggestionDesk,
    private val drafter: SkillDrafter,
    offerDrafts: StateFlow<Map<String, OfferDraftState>>,
    private val changed: () -> Unit,
    private val report: (String, Throwable) -> Unit,
) {
    private val state = MutableStateFlow<List<SuggestionRef>?>(null)
    private var newest: Job? = null

    val waiting: StateFlow<List<SuggestionRef>?> = state.asStateFlow()

    val drafts: StateFlow<Map<String, OfferDraft>> = offerDrafts.map(OfferDraft::of).stateIn(scope, SharingStarted.Eagerly, OfferDraft.of(offerDrafts.value))

    fun read() {
        newest?.cancel()
        newest = scope.launch { guarded("Reading the suggestions") { state.value = desk.pending() } }
    }

    fun answer(id: String, answer: SuggestionAnswer) {
        scope.launch {
            guarded("Answering a suggestion") { if (desk.answer(id, answer) is SuggestionOutcome.Accepted) changed() }
            read()
        }
    }

    fun draft(offer: String) {
        scope.launch {
            guarded("Drafting a skill") { drafter.draft(offer) }
            read()
        }
    }

    private suspend fun guarded(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(what, e)
        }
    }

    override fun toString(): String = "SuggestionReads(waiting=${state.value?.size}, drafts=${drafts.value.size})"
}
