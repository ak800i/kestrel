package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.app.customization.SkillDrafter
import dev.kestrel.app.customization.screen.OfferDraft
import dev.kestrel.customization.routes.SuggestionDesk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
 * and whatever the learning switch says, because it is the owner's own act, once at a time per offer, and keeps how it went
 * in [drafts]: staged, the draft waits on the Review tab; failed, the offer still waits; gone, the offer went meanwhile.
 * A failure is reported to [report] by its class, and the cards keep what they showed; the next read tries again. Only the
 * main thread calls [read], [answer] and [draft].
 */
internal class SuggestionReads(
    private val scope: CoroutineScope,
    private val desk: SuggestionDesk,
    private val drafter: SkillDrafter,
    private val changed: () -> Unit,
    private val report: (String, Throwable) -> Unit,
) {
    private val state = MutableStateFlow<List<SuggestionRef>?>(null)
    private val drafting = MutableStateFlow<Map<String, OfferDraft>>(emptyMap())
    private var newest: Job? = null

    val waiting: StateFlow<List<SuggestionRef>?> = state.asStateFlow()

    val drafts: StateFlow<Map<String, OfferDraft>> = drafting.asStateFlow()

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
        if (drafting.value[offer] == OfferDraft.DRAFTING || drafting.value[offer] == OfferDraft.WAITS) return
        drafting.update { it + (offer to OfferDraft.DRAFTING) }
        scope.launch {
            var outcome: OfferDraft? = OfferDraft.FAILED
            guarded("Drafting a skill") {
                outcome = when (drafter.draft(offer)) {
                    is DraftStaging.Staged -> OfferDraft.WAITS
                    DraftStaging.Gone -> null
                    null -> OfferDraft.FAILED
                }
            }
            drafting.update { drafts -> outcome?.let { drafts + (offer to it) } ?: (drafts - offer) }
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

    override fun toString(): String = "SuggestionReads(waiting=${state.value?.size}, drafts=${drafting.value.size})"
}
