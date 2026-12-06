package dev.kestrel.agent.memory

import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.port.TaskLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** How the draft of one skill offer stands (plan 8H, review I2): it runs, or it [Ended] with its staging (null: it failed). */
sealed interface OfferDraftState {
    data object Drafting : OfferDraftState

    data class Ended(val staging: DraftStaging?) : OfferDraftState
}

/**
 * The one draft of each skill offer at a time (spec 22.8.1; plan 8H, "Changes to the design" 15, review I2), which every
 * path shares: the Review tab's "Draft it", the transcript's card and the yes by voice. The first request for an offer
 * runs its work in [scope], which outlives every screen and round, so that leaving a screen or stopping a round never
 * cancels a draft that is paid for; a request for the same offer while it runs joins it and gets its result, so that one
 * yes gives at most one model call. The flight is in memory only: when the draft ends, failed too, or Kestrel's process
 * ends, the offer is free again, and a new yes drafts it again (the offer waits in the store until its draft is staged).
 * [states] keeps how each offer's draft stands, which the screens show also after they were left. A work's failure is
 * reported to [report] by its class and ends as a failed draft. Each draft's model call is written to the activity log of
 * the draft's own task id ([log]), never to a round's, so that no turn's log holds it (review I1). A draft that was staged
 * tells [staged] where it ends, whichever path asked for it, so that the count of changes to review counts it at once.
 */
class SkillDrafts(
    private val scope: CoroutineScope,
    private val taskLog: (taskId: String) -> TaskLog,
    private val staged: suspend () -> Unit,
    private val report: (String, Throwable) -> Unit,
) {
    private val running = mutableMapOf<String, Deferred<DraftStaging?>>()
    private val state = MutableStateFlow<Map<String, OfferDraftState>>(emptyMap())

    val states: StateFlow<Map<String, OfferDraftState>> = state.asStateFlow()

    /** The activity log of offer [offer]'s draft, under its task id ([SkillDraft.taskId]). */
    fun log(offer: String): TaskLog = taskLog(SkillDraft.taskId(offer))

    /** The draft of offer [offer]: [work]'s, or the running draft's when one runs; null when it failed. */
    suspend fun draft(offer: String, work: suspend () -> DraftStaging?): DraftStaging? {
        val (flight, started) = synchronized(running) {
            running[offer]?.let { it to false } ?: flight(offer, work).also { running[offer] = it }.let { it to true }
        }
        if (started) {
            state.update { it + (offer to OfferDraftState.Drafting) }
            flight.start()
        }
        return flight.await()
    }

    // The flight of [offer], started by its first request: it leaves [running] and keeps its end in [states] as it ends,
    // on every path; a flight that its scope cancelled ends as failed, so that the offer is free again.
    private fun flight(offer: String, work: suspend () -> DraftStaging?): Deferred<DraftStaging?> =
        scope.async(start = CoroutineStart.LAZY) {
            var staging: DraftStaging? = null
            try {
                staging = work()
                if (staging is DraftStaging.Staged) staged()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("Drafting a skill", e)
            } finally {
                synchronized(running) { running.remove(offer) }
                state.update { it + (offer to OfferDraftState.Ended(staging)) }
            }
            staging
        }

    override fun toString(): String = "SkillDrafts(running=${synchronized(running) { running.size }})"
}
