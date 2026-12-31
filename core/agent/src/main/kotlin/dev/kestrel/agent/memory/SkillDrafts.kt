package dev.kestrel.agent.memory

import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.port.TaskLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** How the draft of one skill offer stands (plan 8H, review I2): it runs, or it [Ended] with its staging (null: it failed). */
sealed interface OfferDraftState {
    data object Drafting : OfferDraftState

    data class Ended(val staging: DraftStaging?) : OfferDraftState
}

/**
 * The one draft of each skill offer at a time (spec 22.8.1; plan 8H, "Changes to the design" 15, review I2), which every
 * path shares: the Review tab's "Draft it", the transcript's card and the yes by voice. Screen requests run in [scope]
 * so that leaving a screen does not cancel the draft. A spoken yes ties the draft to the goal, even if a screen started
 * it. A request for the same offer while it runs joins it and gets its result, so that one
 * yes gives at most one model call. The flight is in memory only: when the draft ends, failed too, or Kestrel's process
 * ends, the offer is free again, and a new yes drafts it again (the offer waits in the store until its draft is staged).
 * [states] keeps how each offer's draft stands, which the screens show also after they were left: a flight is Drafting
 * from the moment that it is registered, in the same lock, and Ended when it completes, however it completes, also
 * cancelled before it started (Task 8's recheck). A draft has [limitMillis] to end: past it, its work is cancelled and it
 * ends as failed. A work's failure, the limit's too, is reported to [report] by its class and ends as a failed draft.
 * Each draft's model call is written to the activity log of the draft's own task id ([log]), never to a round's, so that
 * no turn's log holds it (review I1). A draft that was staged tells [staged] where it ends, whichever path asked for it,
 * so that the count of changes to review counts it at once.
 */
class SkillDrafts(
    private val scope: CoroutineScope,
    private val taskLog: (taskId: String) -> TaskLog,
    private val staged: suspend () -> Unit,
    private val limitMillis: Long = LIMIT_MILLIS,
    private val report: (String, Throwable) -> Unit,
) {
    private val running = mutableMapOf<String, Deferred<DraftStaging?>>()
    private val state = MutableStateFlow<Map<String, OfferDraftState>>(emptyMap())

    val states: StateFlow<Map<String, OfferDraftState>> = state.asStateFlow()

    /** The activity log of offer [offer]'s draft, under its task id ([SkillDraft.taskId]). */
    fun log(offer: String): TaskLog = taskLog(SkillDraft.taskId(offer))

    /** The draft of offer [offer]: [work]'s, or the running draft's when one runs; null when it failed. */
    suspend fun draft(offer: String, work: suspend () -> DraftStaging?): DraftStaging? = flight(scope, offer, work).await()

    suspend fun draftForGoal(offer: String, work: suspend () -> DraftStaging?): DraftStaging? = coroutineScope {
        val flight = flight(this, offer, work)
        try {
            flight.await()
        } catch (e: CancellationException) {
            // A draft that the screen started is not a child of the goal. Stop must reach it too.
            withContext(NonCancellable) { flight.cancelAndJoin() }
            throw e
        }
    }

    private fun flight(owner: CoroutineScope, offer: String, work: suspend () -> DraftStaging?): Deferred<DraftStaging?> =
        synchronized(running) { running[offer] ?: registered(owner, offer, work) }

    // Inside the lock: the flight of [offer], registered and Drafting before any other request can see it, so that no
    // request starts it before it is Drafting; its end leaves [running] and is kept in [states] in the same lock, on every
    // path, a flight cancelled before it started included (its handler runs at once when it completed already).
    private fun registered(owner: CoroutineScope, offer: String, work: suspend () -> DraftStaging?): Deferred<DraftStaging?> {
        val flight = owner.async(start = CoroutineStart.LAZY) { drafted(work) }
        running[offer] = flight
        state.update { it + (offer to OfferDraftState.Drafting) }
        flight.invokeOnCompletion { cause ->
            val staging = if (cause == null) flight.getCompleted() else null
            synchronized(running) {
                running.remove(offer)
                state.update { it + (offer to OfferDraftState.Ended(staging)) }
            }
        }
        return flight
    }

    // [work] within the limit: its staging, or null when it failed or ran past the limit. withTimeout rather than
    // withTimeoutOrNull, so that the limit is reported by its class as any other failure is, which a null would hide.
    private suspend fun drafted(work: suspend () -> DraftStaging?): DraftStaging? = try {
        withTimeout(limitMillis) { work() }.also { if (it is DraftStaging.Staged) staged() }
    } catch (e: TimeoutCancellationException) {
        report("Drafting a skill", e)
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        report("Drafting a skill", e)
        null
    }

    override fun toString(): String = "SkillDrafts(running=${synchronized(running) { running.size }})"

    companion object {
        /**
         * How long a draft may take: its one model call, which the profile's client bounds by up to three attempts of
         * 30 s with their pauses and the choice of its target, and the store's writes around it, with room to spare.
         */
        const val LIMIT_MILLIS = 180_000L
    }
}
