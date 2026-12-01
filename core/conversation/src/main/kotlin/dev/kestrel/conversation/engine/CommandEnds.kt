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
 * ends it, because it never took it. A deletion ends every waiting command of the conversations that it deleted
 * ([deleted]). The loop, the writer and the deletions beside them call it, so it keeps its commands under its own lock,
 * and it ends each pin outside that lock, with [end]; [report] gets a failure by its class.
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
            (taken.filter { it in waiting } + failedBefore).onEach { waiting.remove(it) }
        }
        release(done)
    }

    /** The store deleted the conversations that [gone] names, and with them every goal that waited to be stored as ended. */
    fun deleted(gone: (ConversationId) -> Boolean) {
        val done = synchronized(waiting) { waiting.keys.filter { gone(it.conversation) }.onEach { waiting.remove(it) } }
        release(done)
    }

    private fun release(done: List<Ended>) {
        for (command in done) {
            try {
                end(command.record)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("Ending a command", e)
            }
        }
    }

    override fun toString(): String = "CommandEnds(waiting=${synchronized(waiting) { waiting.size }})"
}
