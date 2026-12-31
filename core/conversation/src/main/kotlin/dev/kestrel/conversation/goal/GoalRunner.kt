package dev.kestrel.conversation.goal

import dev.kestrel.agent.Agent
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Ledger
import dev.kestrel.agent.TaskCancellation
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.UseRecordings
import dev.kestrel.agent.goal.HistoryPort
import dev.kestrel.agent.goal.HistoryQuery
import dev.kestrel.agent.goal.HistoryResult
import dev.kestrel.agent.goal.NoGoal
import dev.kestrel.agent.goal.NoHistory
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.guidance.MemoryTexts
import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.memory.Recording
import dev.kestrel.agent.memory.RoutineMaker
import dev.kestrel.agent.memory.SaveResult
import dev.kestrel.agent.memory.SkillDraft
import dev.kestrel.agent.memory.SkillDrafts
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.port.OwnerPort
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.context.ContextBlock
import dev.kestrel.conversation.context.SteeringMessage
import dev.kestrel.conversation.engine.ConversationClock
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.GoalHold
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.RoundEnd
import dev.kestrel.conversation.store.HistorySearch
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.client.PricedResponse
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.TaskAllowance
import dev.kestrel.safety.Vault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs a goal's rounds (design 7.1 of sub-project 7). Each round waits for the screen's turn, at its start and as every
 * wait of its run for the owner ends (`ScreenTakingGoal`), prepares its ports through
 * [environment], builds its request with [GoalRequests], runs `Agent.run` with the conversation's test mode in its
 * settings (design 12.4), and gives its end to the goal's listener exactly once on every path, with Kestrel's sentence: the
 * environment's refusal, the call backstop's when it stopped the goal, or the environment's sentence. A goal that ended
 * for good names the steering that came too late, in its record's form; a round whose end holds the goal (`GoalHold.of`)
 * keeps it for the next round, and when the conversation ends such a goal instead ("stop" overtook the hold), [endHeld]
 * names it. A finished goal's recording is kept for "save that as" for [RECORDING_MILLIS]. A verified round's suggestions
 * join its turn, and by voice the first is asked after the report, when the environment allows it and the round was not
 * stopped (plans 8E and 8H): a route line's and a memory entry's literally, and a skill offer's fixed question, whose yes
 * drafts the skill with the round's model and stages it for the owner's approval on the screen (plan 8H, "Changes to the
 * design" 15).
 * A command's first round pins its customizations and its record keeps the pin, which every later round reads; the
 * conversation tells [commandEnded] once it has stored the command's end (spec 22.5.2; plan 8C).
 * [run] and the goal's `interrupt` and `cancel` are called from one coroutine, the conversation engine's. [report] gets a
 * failure by its class; a skill's draft by voice runs as its offer's one flight in [drafts] (plan 8H, review I2). Each
 * round's agent records its run's use among the app's [recordings] (plan 8H, "Changes to the design" 23), which count
 * every recording until its write has returned (gate 8H-3).
 */
class GoalRunner(
    private val environment: GoalEnvironment,
    private val screen: ScreenTurn,
    private val history: HistorySearch,
    private val clock: ConversationClock,
    private val report: (String, Throwable) -> Unit,
    private val drafts: SkillDrafts,
    private val recordings: UseRecordings,
) {
    // The newest finished goal's steps, when it finished and the context that it ran in, for "save that as" (design D23 of
    // sub-project 5), whose routine goes into the memory of that context (plan 8C).
    private class Kept(val recording: Recording, val atWall: Long, val context: CustomizationContext)

    @Volatile
    private var kept: Kept? = null

    // The running round's view of the screen's turn, which a pause and its resume reach (plan 7E). A round's end clears only
    // its own view, in one step, so that a round that started meanwhile keeps its view (the whole-plan review's M5).
    private val turn = AtomicReference<ScreenTakingGoal?>(null)

    /**
     * Runs a round of [goal] in [scope]; it returns at once, with the goal's job set. The round starts atomically
     * (`CoroutineStart.ATOMIC`, a delicate API because its body runs even when its job was cancelled before it was
     * dispatched): a touch or a stop that comes before the round first runs still reaches its body, whose first act ends
     * such a round, so that the round's one exit gives its listener exactly one end on that path too. The round's view of
     * the screen's turn exists from here on, so that a pause before the round first runs reaches it too.
     */
    @OptIn(DelicateCoroutinesApi::class)
    fun run(scope: CoroutineScope, goal: RunningGoal, plan: RoundPlan, owner: OwnerPort) {
        goal.stopSentence = null
        // Every turn of the round goes through its goal, the first and the last too, so that a pause has one rule.
        val taking = ScreenTakingGoal(goal, screen)
        turn.set(taking)
        goal.job = scope.launch(start = CoroutineStart.ATOMIC) { round(goal, taking, plan, owner) }
    }

    /**
     * The end of a held goal, whose round has ended already: [reason] and the partial report of [record] (design 6.4), with
     * Kestrel's [sentence] in place of the reason when the stop gave one, as for a running round. The caller closes the
     * goal's inbox and gives what waited in it as [pending], which the answer names as too late.
     */
    fun endHeld(command: Int, record: CommandRecord, pending: List<SteeringMessage>, reason: EndReason, sentence: String?): RoundEnd {
        val result = TaskReport(end = reason, ledger = record.ledger, acted = record.acted, checklist = record.checklist)
        val answer = (if (sentence == null) environment.sentence(result) else stopped(sentence, result)) + ConversationTexts.tooLate(pending)
        return RoundEnd(command, result, answer, answer)
    }

    /**
     * The conversation has stored the end of [record]'s command for good (spec 22.5.2; plan 8C): its pin, the one that its
     * rounds read, ends, so that the store may let go of the revisions that only it kept.
     */
    fun commandEnded(record: CommandRecord) {
        record.pin?.let(environment::commandEnded)
    }

    /**
     * A lock or a call paused the goal, a wait for the owner (design 6.5 of sub-project 7; plan 7E): the running round lets
     * go of the screen's turn once no step that a gate let through can act any more, at once while it waits for its model,
     * so that the owner's instant commands work during the pause (`ScreenTakingGoal`).
     */
    fun paused() {
        turn.get()?.paused()
    }

    /** The paused goal goes on: the end of the round's step keeps the turn again. */
    fun resumed() {
        turn.get()?.resumed()
    }

    /** "Save that as [name]": the newest finished goal's steps as a routine, asked through [owner]; null once saved. */
    suspend fun saveRoutine(name: String, owner: OwnerPort): String? {
        val saved = kept ?: return ConversationTexts.NOTHING_TO_SAVE
        val recording = saved.recording
        if (clock.wallMillis() - saved.atWall > RECORDING_MILLIS) return ConversationTexts.NOTHING_TO_SAVE
        val setup = environment.prepare(RoundStart(0, emptyMap(), owner, NoGoal, NoHistory, ModelChoice.Auto, RoundGuidance.Routine(saved.context)))
        if (setup is RoundSetup.Refused) return setup.sentence
        val ready = setup as RoundSetup.Ready
        try {
            return when (val saved = maker(ready).save(name, recording, ready.taskId, owner)) {
                is SaveResult.Saved -> null
                is SaveResult.NotSaved -> saved.sentence
            }
        } finally {
            release(ready)
        }
    }

    private suspend fun round(goal: RunningGoal, taking: ScreenTakingGoal, plan: RoundPlan, owner: OwnerPort) {
        // Design D23 of sub-project 5: the steps of the newest finished goal are dropped when a new goal starts.
        if (plan.resume == null) kept = null
        var ready: RoundSetup.Ready? = null
        var result: TaskReport? = null
        var refused: String? = null
        // Spec 22.5.2: the record is the one source of the command's pin.
        val guidance = plan.record.pin?.let(RoundGuidance::Pinned) ?: RoundGuidance.PinFirst
        // The round runs until its agent reports, it is refused, it fails or it is cancelled; then finish ends it, once.
        val cancellation = try {
            // A round that a touch or a stop cancelled before it first ran prepares nothing.
            currentCoroutineContext().ensureActive()
            taking.takeScreen()
            when (val setup = environment.prepare(RoundStart(goal.command, plan.options, owner, taking, searched(plan), plan.model, guidance))) {
                is RoundSetup.Refused -> {
                    result = TaskReport(setup.end)
                    refused = setup.sentence
                }
                is RoundSetup.Ready -> {
                    ready = setup
                    if (guidance is RoundGuidance.Pinned) {
                        check(setup.pin == guidance.pin) { "A later round reads its record's pin" }
                    } else {
                        setup.pin?.let { pin ->
                            // A first round's pin reaches its record before anything else, so that its later rounds and a
                            // resume after a restart read the same revisions. A pin that the record could not take ends at
                            // once: no round can read it.
                            try {
                                goal.listener.pinned(pin)
                            } catch (e: Exception) {
                                environment.commandEnded(pin)
                                throw e
                            }
                        }
                    }
                    // Spec 22.2.6: a pinned model that can no longer be used runs as Auto, and the conversation goes back to Auto.
                    val model = plan.model as? ModelChoice.Pinned
                    if (model != null && setup.ports.model.model.choice == RunChoice.FELL_BACK) goal.listener.modelFellBack(model)
                    act(goal, plan, setup) { result = it }
                }
            }
            null
        } catch (e: CancellationException) {
            // The agent reported before it rethrew; a cancellation before the agent ran still ends the round.
            if (result == null) result = cancelled(e)
            e
        } catch (e: Exception) {
            report("A goal's round", e)
            null
        } finally {
            // The round lets go of the screen's turn on every path, before its end reaches the listener (design 6.5).
            taking.releaseScreen()
            turn.compareAndSet(taking, null)
        }
        finish(goal, plan, ready, owner, result ?: TaskReport(EndReason.KESTREL_ERROR), refused, stopped = cancellation != null)
        if (cancellation != null) throw cancellation
    }

    // The round's search of past conversations, which reads the store only once it holds every write that the conversation
    // queued before the search.
    private fun searched(plan: RoundPlan): HistoryPort {
        val port = history.port(plan.self)
        return object : HistoryPort {
            override suspend fun search(query: HistoryQuery): HistoryResult {
                plan.stored()
                return port.search(query)
            }
        }
    }

    // One run of the agent with the round's ports, its request and the conversation's test mode (design 12.4), unless the
    // environment readied the round with it lifted (plan 9B, decision 6), and the conversation's limits, unless it readied
    // the round with the command's own (decision 23), while the touch watcher tells the goal's listener of the owner's
    // touches.
    private suspend fun act(goal: RunningGoal, plan: RoundPlan, ready: RoundSetup.Ready, reported: (TaskReport) -> Unit) {
        goal.knownNames = ready.knownNames
        if (plan.resume == null) goal.listener.allowed(TaskAllowance.from(plan.text, ready.knownNames).categories)
        val settings = ready.settings.copy(safety = ready.settings.safety.copy(testMode = plan.testMode && !ready.testModeLifted))
        // The records block is marked as the round's run marks its own data, with or without datamarking (plan 6C).
        val request = GoalRequests.request(
            plan, ready.taskId, ready.knownNames, ContextBlock.budget(ready.ports.model.model), settings.quoting, ready.limits ?: plan.limits,
            closes = ready.context.closesRounds,
        )
        coroutineScope {
            val touches = launch { ready.touches.collect { goal.listener.touched() } }
            try {
                Agent(ready.ports, settings, recordings).run(request, reported)
            } finally {
                touches.cancel()
            }
        }
    }

    // The one exit of every round. It lets go of the screen before its end reaches the listener (design D19 of
    // sub-project 5): the end can start the next round at once, and a release after it would stop that round's touch
    // watcher. A verified round's end, neither stopped nor held, carries its suggestions (plan 8E). The listener gets the
    // end exactly once, in the finally: when Kestrel's words for it fail,
    // ConversationTexts.COULD_NOT stands in for them, and when a suggestion's question or a skill's draft fails or a stop
    // cancels it, the end keeps what was said. A round that was [stopped] asks nothing after its report; its question stays
    // cancellable.
    private suspend fun finish(goal: RunningGoal, plan: RoundPlan, ready: RoundSetup.Ready?, owner: OwnerPort, result: TaskReport, refused: String?, stopped: Boolean) {
        var end = RoundEnd(goal.command, result, ConversationTexts.COULD_NOT, ConversationTexts.COULD_NOT)
        try {
            val answer = try {
                answer(goal, whole(plan.record, result), refused).also { end = RoundEnd(goal.command, result, it, it) }
            } finally {
                ready?.let { release(it) }
            }
            if (GoalHold.of(result) != null || ready == null) return
            val recording = result.recording
            // Only a round that ran has steps to keep, in the context that it ran in.
            if (recording != null) kept = Kept(recording, clock.wallMillis(), ready.context)
            // Spec 22.5.7 and 22.8.1 (plan 8E): a verified round's suggestions join its turn, on every channel; the end
            // carries them, so that the transcript takes them after the turn's answer.
            if (!stopped) end = end.copy(suggestions = result.suggestions.map { it.id })
            if (stopped || !ready.asksAfterReport) return
            // One question at most follows the report, which is said first and not again; the record keeps it as the goal's
            // answer (D3): by voice the first suggestion, whose others wait on the Review tab (plan 8H, "Changes to the
            // design" 16).
            if (result.suggestions.isNotEmpty() && goal.listener.replyChannel() == InputChannel.VOICE) {
                owner.say(answer)
                end = end.copy(reply = null)
                suggestion(ready, owner, result.suggestions.first())?.let { end = end.copy(reply = it) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("Ending a goal's round", e)
        } finally {
            goal.listener.ended(end)
        }
    }

    // The report that Kestrel's words are about (spec 14.5): what the goal did in the rounds before this one, which [record]
    // held at its start, and then in this one, so that no end says that nothing changed after an earlier round changed it.
    private fun whole(record: CommandRecord, result: TaskReport): TaskReport =
        result.copy(ledger = record.ledger + result.ledger, acted = record.acted || result.acted)

    // Kestrel's words for a round's end: the environment's refusal when the round could not start, the call backstop's
    // when it stopped the goal, else the environment's sentence. A goal that ended for good names the steering that came
    // too late and closes its inbox, so that a later message is named too late at once; a held goal keeps it for its next
    // round.
    private fun answer(goal: RunningGoal, result: TaskReport, refused: String?): String {
        val stop = goal.stopSentence
        val sentence = when {
            refused != null -> refused
            stop != null -> stopped(stop, result)
            else -> environment.sentence(result)
        }
        return if (GoalHold.of(result) != null) sentence else sentence + ConversationTexts.tooLate(goal.inbox.close())
    }

    // A stop's own sentence replaces the report's reason; what the goal did follows it.
    private fun stopped(sentence: String, result: TaskReport): String =
        "$sentence ${Ledger.sentence(result.ledger) ?: Ledger.nothing(result.acted)}"

    // Spec 22.8.1: one suggestion asked after the report; yes accepts it, no rejects it, and no answer leaves it on the Review
    // tab; the answer's words are its kind's (plan 8H).
    private suspend fun suggestion(ready: RoundSetup.Ready, owner: OwnerPort, ref: SuggestionRef): String? =
        try {
            when (ref) {
                is SuggestionRef.Route -> literal(ready, owner, ref, AnswerWords.ROUTE)
                is SuggestionRef.Memory -> literal(ready, owner, ref, AnswerWords.MEMORY)
                is SuggestionRef.SkillOffer -> skillOffer(ready, owner, ref)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("Asking about a suggestion", e)
            null
        }

    // A route line's or a memory entry's question names the line that yes writes, so it is asked literally, as a memory
    // question's last round is.
    private suspend fun literal(ready: RoundSetup.Ready, owner: OwnerPort, ref: SuggestionRef, words: AnswerWords): String? {
        val learning = ready.ports.guidance.learning
        return when (owner.ask(MemoryTexts.suggestion(ref), AnswerKind.MEMORY_FINAL)) {
            Answer.Yes -> if (learning.answer(ref.id, SuggestionAnswer.ACCEPT) is SuggestionOutcome.Accepted) words.added else words.gone
            Answer.No -> words.rejected.takeIf { learning.answer(ref.id, SuggestionAnswer.REJECT) == SuggestionOutcome.Rejected } ?: words.gone
            else -> null
        }
    }

    // Plan 8H, "Changes to the design" 15: a skill offer's fixed question; yes drafts the skill with one call of the round's
    // versatile model and stages it as pending candidates, which only the owner's approval on the screen saves, so no
    // spoken answer approves it; no rejects the task kind.
    private suspend fun skillOffer(ready: RoundSetup.Ready, owner: OwnerPort, ref: SuggestionRef.SkillOffer): String? {
        val learning = ready.ports.guidance.learning
        return when (owner.ask(ref.line, AnswerKind.YES_NO)) {
            Answer.Yes -> drafted(ready, ref.id)
            Answer.No -> ConversationTexts.SKILL_REJECTED.takeIf { learning.answer(ref.id, SuggestionAnswer.REJECT) == SuggestionOutcome.Rejected } ?: ConversationTexts.SKILL_GONE
            else -> null
        }
    }

    // The draft of offer [offer] after the owner's yes: what Kestrel says of it. The draft is the offer's one flight in
    // [drafts] (review I2): a draft that the screen runs already is joined, with no second model call, and Stop cancels
    // either draft. Its call goes to the draft's own log, never the round's (review I1). A draft that fails leaves the
    // offer waiting.
    private suspend fun drafted(ready: RoundSetup.Ready, offer: String): String {
        val learning = ready.ports.guidance.learning
        val staging = drafts.draftForGoal(offer) {
            val wanted = learning.answer(offer, SuggestionAnswer.ACCEPT) as? SuggestionOutcome.DraftWanted ?: return@draftForGoal DraftStaging.Gone
            val draft = maker(ready, RoutineMaker.logging(drafts.log(wanted.offer))).draft(wanted.recording, SkillDraft.taskId(wanted.offer))
            currentCoroutineContext().ensureActive()
            draft?.let { learning.stageDraft(wanted.offer, it) }
        }
        return when (staging) {
            is DraftStaging.Staged -> ConversationTexts.skillDrafted(staging.name)
            DraftStaging.Gone -> ConversationTexts.SKILL_GONE
            null -> ConversationTexts.SKILL_NOT_DRAFTED
        }
    }

    // What Kestrel says after the owner's answer to a route line's or a memory entry's suggestion (spec 22.8.1).
    private class AnswerWords(val added: String, val rejected: String, val gone: String) {
        companion object {
            val ROUTE = AnswerWords(ConversationTexts.ROUTE_ADDED, ConversationTexts.ROUTE_REJECTED, ConversationTexts.ROUTE_GONE)
            val MEMORY = AnswerWords(ConversationTexts.MEMORY_ADDED, ConversationTexts.MEMORY_REJECTED, ConversationTexts.MEMORY_GONE)
        }
    }

    private fun maker(ready: RoundSetup.Ready, onCall: suspend (ChatRequest, PricedResponse?) -> Unit = { _, _ -> }) =
        RoutineMaker(ready.ports.model, ready.ports.guidance.routineWrites, Redactor(Vault()), ready.settings.quoting, onCall, clock::wallMillis)

    private fun cancelled(e: CancellationException): TaskReport {
        val cancellation = e as? TaskCancellation
        return TaskReport(end = cancellation?.reason ?: EndReason.CANCELLED, interruption = cancellation?.interruption)
    }

    // The round's ports go even when the round was cancelled, so the release runs under NonCancellable; a failed release
    // must not hide the round's end, which the listener gets right after it.
    private suspend fun release(ready: RoundSetup.Ready) {
        try {
            withContext(NonCancellable) { ready.release() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("Ending a goal's round", e)
        }
    }

    override fun toString(): String = "GoalRunner(kept=${kept != null})"

    companion object {
        /** How long a finished goal's steps stay for "save that as" (design D23 of sub-project 5). */
        const val RECORDING_MILLIS = 10L * 60 * 1000
    }
}
