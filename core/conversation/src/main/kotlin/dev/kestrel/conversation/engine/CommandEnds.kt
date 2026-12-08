package dev.kestrel.conversation.engine

import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.ConversationId
import kotlinx.coroutines.CancellationException

/**
 * The commands whose pins wait to end (spec 22.5.2; plan 8C), and the one place that ends them. A command's pin ends only
 * once the store no longer holds its goal: once a write of its conversation that came after the command's end succeeded,
 * or once its conversation was deleted ("Delete history", "Delete all past conversations", or one past conversation), so
 * that a restart before then resumes the goal with every pinned revision, and no pin waits for a write that never comes.
 *
 * The loop [noted] each command that its step ended. Each write of a conversation that the loop sends, a save, a close or
 * a switch that closes it, [take]s the conversation's noted commands, and the writer says how that write went
 * ([written]): when it stored the conversation, those commands end, with every command of that conversation whose earlier
 * write failed; when it failed, they wait for a later write. A write that the loop sent before a command's end never
 * ends it, because it never took it. A deletion ends exactly the waiting commands whose goals it took out of the store:
 * those of the conversations that the store no longer holds after it ([deleted] with a rule of the conversations), or,
 * for "Delete history", which deletes every conversation, those that waited when it started ([waitingNow], then
 * [deleted] with them), and never one of a conversation that a command after the request opened, which stays (review m1
 * of the re-check of plan 8C's fix rounds). The loop, the writer and the deletions beside them call it, so it keeps its
 * commands under its own lock, and it ends each pin outside that lock, with [end]; [report] gets a failure by its class.
 */
internal class CommandEnds(private val end: (CommandRecord) -> Unit, private val report: (String, Throwable) -> Unit) {
    /** A command that ended in [conversation], with its [record], which names its pin. */
    class Ended internal constructor(val conversation: ConversationId, val record: CommandRecord) {
        override fun toString(): String = "Ended(record=${record.number})"
    }

    // Where each waiting command is: noted by the loop, taken by a write that the writer has not done yet, or taken by a
    // write that failed. The keys are compared by identity.
    private enum class Stage { NOTED, TAKEN, FAILED }

    private val waiting = LinkedHashMap<Ended, Stage>()

    // The commands that left [waiting] and whose [end] has not returned yet, so that [ending] has no gap between them.
    private var releasing = 0

    /**
     * Whether a command's pin still waits to end or is ending now: from [noted] until its [end] has returned, so that a
     * reader who waits until no command is ending knows that each ended command's end has reached [end].
     */
    fun ending(): Boolean = synchronized(waiting) { waiting.isNotEmpty() || releasing > 0 }

    /** The loop's step ended [record]'s command in [conversation] for good. */
    fun noted(conversation: ConversationId, record: CommandRecord) {
        synchronized(waiting) { waiting[Ended(conversation, record)] = Stage.NOTED }
    }

    /** The noted commands of [conversation], which the write of it that the loop sends now takes. */
    fun take(conversation: ConversationId): List<Ended> = synchronized(waiting) {
        waiting.entries.filter { it.key.conversation == conversation && it.value == Stage.NOTED }.map { it.key }
            .onEach { waiting[it] = Stage.TAKEN }
    }

    /** The writer's write of [conversation], which took [taken], [stored] it or failed. */
    fun written(conversation: ConversationId, taken: List<Ended>, stored: Boolean) {
        val done = synchronized(waiting) {
            if (!stored) {
                taken.filter { it in waiting }.forEach { waiting[it] = Stage.FAILED }
                return
            }
            val failedBefore = waiting.entries.filter { it.key.conversation == conversation && it.value == Stage.FAILED }.map { it.key }
            (taken.filter { it in waiting } + failedBefore).onEach { waiting.remove(it) }.also { releasing += it.size }
        }
        release(done)
    }

    /** The store no longer holds the conversations that [gone] names, nor any goal of them that waited to be stored as ended. */
    fun deleted(gone: (ConversationId) -> Boolean) {
        val done = synchronized(waiting) { waiting.keys.filter { gone(it.conversation) }.onEach { waiting.remove(it) }.also { releasing += it.size } }
        release(done)
    }

    /** The commands that wait now, which a deletion of every conversation that starts now takes out of the store. */
    fun waitingNow(): List<Ended> = synchronized(waiting) { waiting.keys.toList() }

    /** A deletion of every conversation, which started when [before] ([waitingNow]) waited, is done: those of them that still wait end. */
    fun deleted(before: List<Ended>) {
        val done = synchronized(waiting) { before.filter { it in waiting }.onEach { waiting.remove(it) }.also { releasing += it.size } }
        release(done)
    }

    // Ends each of [done], which [releasing] counts until every one of their ends has returned, also when one throws.
    private fun release(done: List<Ended>) {
        try {
            for (command in done) {
                try {
                    end(command.record)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    report("Ending a command", e)
                }
            }
        } finally {
            synchronized(waiting) { releasing -= done.size }
        }
    }

    override fun toString(): String = "CommandEnds(waiting=${synchronized(waiting) { waiting.size }})"
}
