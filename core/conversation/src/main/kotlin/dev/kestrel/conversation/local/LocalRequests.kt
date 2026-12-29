package dev.kestrel.conversation.local

import dev.kestrel.agent.guidance.MemoryAuthor
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryDialogue
import dev.kestrel.agent.guidance.MemoryOutcome
import dev.kestrel.agent.guidance.MemoryRefusal
import dev.kestrel.agent.guidance.MemoryWrites
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.port.OwnerPort
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.channel.Dialogue
import dev.kestrel.conversation.channel.RequestQuestion
import dev.kestrel.conversation.engine.ConversationClock
import dev.kestrel.conversation.model.ChannelAnswer
import dev.kestrel.conversation.store.ConversationLookup
import dev.kestrel.conversation.store.ConversationStore
import dev.kestrel.conversation.store.HistorySearch
import kotlinx.coroutines.CancellationException

/**
 * The memory's writes that a request of Kestrel's own uses (main spec 22.9.1; plans 8C and 8E): those of its input's
 * context, which [of] resolves from the input's options; null when they name an evaluation session that is not open, so
 * that such a request changes nothing and never falls back to the owner's memory.
 */
fun interface RequestMemory {
    suspend fun of(options: Map<String, String>): MemoryWrites?
}

/** Kestrel's own update, as its requests use it (D57): each gives Kestrel's final words. The app holds the update itself. */
interface RequestUpdates {
    suspend fun check(): String

    /** Starts the update to the newest release; [agrees] asks the owner a yes-or-no question first when his yes is needed. */
    suspend fun update(agrees: suspend (question: String) -> Boolean): String
}

/**
 * Kestrel's own requests, answered without a goal (design 5.2 of sub-project 7). "Remember" and "forget" ask through
 * [OwnerPort] by the memory tool's own dialogue and change nothing without the owner's yes (spec 22.5.5; plan 8E); "save
 * that as" asks as design D23 of sub-project 5 says, and is [routines], the goal runner's. "Delete history" (design 9.7) asks first and then deletes, through the
 * store, the logs, every conversation and the index of past conversations in the archive's one transaction, and the
 * archive's key. "Continue the conversation about X" (design 9.6) finds the best closed conversation within retention,
 * asks whether to switch to it, and gives the switch after a yes; no or no answer changes nothing, and while the index
 * is being rebuilt it says so and asks nothing. "Check for updates" and "update yourself" (D57) are [updates]'.
 */
class LocalRequests(
    private val memory: RequestMemory,
    private val store: ConversationStore,
    private val search: HistorySearch,
    private val routines: suspend (name: String, owner: OwnerPort) -> String?,
    private val clock: ConversationClock,
    private val updates: RequestUpdates,
    private val report: (String, Throwable) -> Unit,
) {
    /**
     * Answers [request]: memory requests through [owner], which records them, in the memory of the context that its input's
     * [options] name (main spec 22.9.1; plan 8C), and with [ConversationTexts.SESSION_ENDED] and no change when that
     * context is an evaluation session that is no longer open; the others through [dialogue]. [stored] returns once the
     * store holds every write of the conversation queued before the call (the engine's writer): the search and the deletion
     * call it first, so that they see each of those writes.
     */
    suspend fun run(
        request: LocalRequest,
        owner: OwnerPort,
        dialogue: Dialogue,
        options: Map<String, String>,
        stored: suspend () -> Unit,
    ): LocalOutcome = when (request) {
        is LocalRequest.Remember -> memory.of(options)?.let { changed(MemoryChange.Remember(request.key, request.value), owner, it, ConversationTexts.REMEMBERED, missing = null) }
            ?: LocalOutcome.Reply(ConversationTexts.SESSION_ENDED)
        is LocalRequest.Forget -> memory.of(options)?.let { changed(MemoryChange.Remove(request.key), owner, it, ConversationTexts.FORGOTTEN, ConversationTexts.noFact(request.key)) }
            ?: LocalOutcome.Reply(ConversationTexts.SESSION_ENDED)
        is LocalRequest.SaveRoutine -> routines(request.name, owner)?.let { LocalOutcome.Reply(it) } ?: LocalOutcome.Quiet
        LocalRequest.DeleteHistory -> deleteHistory(dialogue, stored)
        LocalRequest.CheckForUpdates -> LocalOutcome.Reply(updates.check())
        LocalRequest.UpdateKestrel -> LocalOutcome.Reply(updates.update { dialogue.question(it, RequestQuestion.UPDATE) == ChannelAnswer.Yes })
        is LocalRequest.ContinuePast -> continuePast(request.topic, dialogue, stored)
    }

    // Spec 22.5.5: the memory tool's own dialogue (MemoryDialogue), through the owner's channel, Kestrel's own revision after
    // his yes. A store that fails to check or to write goes to the report and is said as a failure; the owner's question is
    // outside it, like every question of his.
    private suspend fun changed(change: MemoryChange, owner: OwnerPort, writes: MemoryWrites, done: String, missing: String?): LocalOutcome {
        // The question goes whole (D44): the owner's yes authorizes exactly what he heard or read.
        val outcome = MemoryDialogue.ask(
            change,
            check = { stored { writes.check(it) } },
            apply = { stored { writes.apply(it, MemoryAuthor.KESTREL) } },
        ) { question, editable -> owner.ask(question, AnswerKind.memory(editable)) }
        return LocalOutcome.Reply(
            when (outcome) {
                is MemoryOutcome.Written -> done
                MemoryOutcome.Declined -> ConversationTexts.NOTHING_CHANGED
                MemoryOutcome.Changed -> ConversationTexts.MEMORY_CHANGED
                is MemoryOutcome.Refused -> missing?.takeIf { outcome.reason == MemoryRefusal.NO_SUCH_ENTRY } ?: ConversationTexts.memoryRefused(outcome.reason)
                MemoryOutcome.Failed -> ConversationTexts.MEMORY_FAILED
            },
        )
    }

    // A call of the memory's store: null when it failed, which the report gets.
    private suspend fun <T : Any> stored(call: suspend () -> T): T? = try {
        call()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        report("Changing the memory", e)
        null
    }

    private suspend fun deleteHistory(dialogue: Dialogue, stored: suspend () -> Unit): LocalOutcome {
        val question = ConversationTexts.DELETE_HISTORY_QUESTION
        if (dialogue.question(question, RequestQuestion.DELETE_HISTORY) != ChannelAnswer.Yes) return LocalOutcome.Quiet
        return if (deleteAll(stored)) LocalOutcome.Deleted(ConversationTexts.HISTORY_DELETED) else LocalOutcome.Reply(ConversationTexts.HISTORY_NOT_DELETED)
    }

    /**
     * Deletes what "delete history" deletes once the owner said yes (design 9.7), after [stored] returned, so that every
     * write of the conversation that the engine queued before is deleted too: through the store, both logs, every
     * conversation and the index of past conversations in the archive's one transaction, and then the archive's key.
     * False when it failed, which [report] gets. The settings page calls it through `ConversationEngine.deleteHistory`,
     * after its own question (plan 7D).
     */
    suspend fun deleteAll(stored: suspend () -> Unit = {}): Boolean = try {
        stored()
        store.deleteAll()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        report("Deleting the history", e)
        false
    }

    private suspend fun continuePast(topic: String?, dialogue: Dialogue, stored: suspend () -> Unit): LocalOutcome {
        stored()
        val match = when (val found = search.conversation(topic)) {
            is ConversationLookup.Found -> found.match
            ConversationLookup.NotFound -> return LocalOutcome.Reply(ConversationTexts.NOT_FOUND)
            ConversationLookup.Rebuilding -> return LocalOutcome.Reply(ConversationTexts.REBUILDING_PAST)
            ConversationLookup.Unavailable -> return LocalOutcome.Reply(ConversationTexts.PAST_UNAVAILABLE)
        }
        val day = ConversationTexts.day(match.openedAtWall, clock.zone())
        val question = ConversationTexts.switchQuestion(day, ScreenText.cut(match.firstRequest, FIRST_REQUEST))
        return if (dialogue.question(question, RequestQuestion.SWITCH) == ChannelAnswer.Yes) LocalOutcome.Switch(match.id) else LocalOutcome.Quiet
    }

    override fun toString(): String = "LocalRequests"

    companion object {
        /** The switch question names the conversation's first request cut at this length (design 9.6). */
        const val FIRST_REQUEST = 60
    }
}
