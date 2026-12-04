package dev.kestrel.conversation.transcript

import dev.kestrel.conversation.model.ConversationId
import kotlinx.coroutines.CancellationException

/**
 * The transcript's events on their way to [store] (spec 22.2; plan 8A). The conversation's engine is its one user, from
 * two sides that share no state. The engine's loop [add]s each event as it comes and [take]s those that came since, for
 * the write that it gives its writer after the step's save, so that no event reaches the writer before the save that
 * holds its conversation's row. The writer tells the queue how each save of a conversation ended ([saved],
 * [saveFailed]) and then [write]s the events that came with the write; the batch passes from the loop to the writer in
 * the writer's channel.
 *
 * The writer keeps each conversation's events that are not stored yet in their order, and every [write] appends them
 * before that conversation's newer events, one conversation per transaction, so that one conversation's failure never
 * costs another's events:
 * - While the last save of the open conversation failed, its row may not exist, so its events wait without a try, and the
 *   write right after its next successful save appends them. A save of another conversation as open, or a closing save
 *   of it that failed, ends the wait, because no save of it comes while another is open: its events go then, and the
 *   store keeps them only if its row exists.
 * - An append that fails is reported to [report] by its class, and its events go again with the next write, before the
 *   newer events of their conversation, at most [MAX_TRIES] tries in all; then they are given up.
 * - The events of a conversation that a deletion took, whichever deletion it was, are left out by the store in the
 *   transaction that would have stored them ([TranscriptStore.append]), with no report and no try: they went with it.
 */
class TranscriptQueue(private val store: TranscriptStore, private val report: (String, Throwable) -> Unit) {
    // An event that is not stored yet, and how many appends of it failed.
    private class Waiting(val event: PendingEvent, val tries: Int = 0) {
        fun failedOnce() = Waiting(event, tries + 1)
    }

    // The loop's: the events that came since its last take, in their order.
    private val added = mutableListOf<PendingEvent>()

    // The writer's: each conversation's events that are not stored yet, oldest first, and the open conversation whose last
    // save failed.
    private val waiting = LinkedHashMap<ConversationId, MutableList<Waiting>>()
    private var unsaved: ConversationId? = null

    /** The loop's: [event] joins the queue, after every event that came before it. */
    fun add(event: PendingEvent) {
        added += event
    }

    /** The loop's: the events that came since the last take, in their order, for the write that follows the step's save. */
    fun take(): List<PendingEvent> = added.toList().also { added.clear() }

    /**
     * The writer's: a save of [conversation] succeeded, so its row exists, and its waiting events go with the next [write].
     * A save of it as [open] ends the wait of every other conversation's events.
     */
    fun saved(conversation: ConversationId, open: Boolean) {
        if (unsaved == conversation || open) unsaved = null
    }

    /**
     * The writer's: a save of [conversation] failed. While it is [open], its events wait for its next save; a closing save
     * that failed ends their wait, because the conversation is not saved again.
     */
    fun saveFailed(conversation: ConversationId, open: Boolean) {
        if (open) {
            unsaved = conversation
        } else if (unsaved == conversation) {
            unsaved = null
        }
    }

    /**
     * The writer's: [events], the batch that came with the write, join their conversations' waiting events, and every
     * conversation whose events may go now is appended, each in a transaction of its own.
     */
    suspend fun write(events: List<PendingEvent>) {
        for (event in events) waiting.getOrPut(event.conversation) { mutableListOf() } += Waiting(event)
        for (conversation in waiting.keys.toList()) {
            if (conversation != unsaved) append(conversation)
        }
    }

    // A failure is reported by its class, and counts as one try of each of the events.
    private suspend fun append(conversation: ConversationId) {
        val events = waiting.getValue(conversation)
        try {
            store.append(conversation, events.map(Waiting::event))
            waiting.remove(conversation)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("Storing the transcript", e)
            val again = events.map(Waiting::failedOnce).filter { it.tries < MAX_TRIES }
            if (again.isEmpty()) waiting.remove(conversation) else waiting[conversation] = again.toMutableList()
        }
    }

    override fun toString(): String = "TranscriptQueue(added=${added.size}, waiting=${waiting.values.sumOf { it.size }}, unsaved=${unsaved != null})"

    companion object {
        /** How often an append of an event is tried before the event is given up (plan 8A). */
        const val MAX_TRIES = 3
    }
}
