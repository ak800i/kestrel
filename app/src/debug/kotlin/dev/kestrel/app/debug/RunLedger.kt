package dev.kestrel.app.debug

import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.transcript.EventSummary
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/**
 * The conversations of the evaluation's run that is under way (plan 8F's fix 91), which `conversation-control
 * do=requests-check` reads, apart from the hooks' marks ([HookConversations]): a mark goes when an act of the owner's
 * reaches its conversation, but the run's conversation stays the run's. `conversation-control do=requests-begin` begins
 * the run's ledger ([begin]), which drops the conversations of earlier runs. From then on, every conversation in which a
 * hook's input's work starts, and every one that a hook's switch moves into, is the run's ([record]), and the ledger notes
 * each conversation that an act of the owner's reached ([ownerActed]), before or after the run's work reached it. The
 * ledger is kept by id only, in [file], a file of Kestrel's own storage in debug builds, so that it survives a restart of
 * Kestrel within a run.
 */
internal class RunLedger(private val file: File) {
    private var begun = false
    private val run = LinkedHashSet<ConversationId>()
    private val owners = HashSet<ConversationId>()

    init {
        if (file.isFile) {
            begun = true
            for (line in file.readLines()) {
                val (kind, id) = line.trim().split(' ', limit = 2).takeIf { it.size == 2 } ?: continue
                // A line that is no conversation's id is no entry.
                val conversation = runCatching { ConversationId(id) }.getOrNull() ?: continue
                when (kind) {
                    RUN -> run += conversation
                    OWNER -> owners += conversation
                }
            }
        }
    }

    /** Begins a new run's ledger: no conversation is the run's yet. */
    @Synchronized
    fun begin() {
        begun = true
        run.clear()
        owners.clear()
        save()
    }

    /** [id] is a conversation of the run's; nothing before the ledger's first [begin]. */
    @Synchronized
    fun record(id: ConversationId) {
        if (begun && run.add(id)) save()
    }

    /** An act of the owner's reached [id]; nothing before the ledger's first [begin]. */
    @Synchronized
    fun ownerActed(id: ConversationId) {
        if (begun && owners.add(id)) save()
    }

    /**
     * The run's conversations, each with whether an act of the owner's reached it and its transcript as [read] gives it, or
     * null for one that cannot be read; null before the ledger's first [begin], when no run has a ledger.
     */
    suspend fun reads(read: suspend (ConversationId) -> List<EventSummary>): List<ConversationRead>? {
        val entries = synchronized(this) { if (begun) run.map { it to (it in owners) } else return null }
        return entries.map { (id, owner) -> ConversationRead(owner, readable { read(id) }) }
    }

    private fun save() = file.writeText((run.map { "$RUN ${it.value}" } + owners.map { "$OWNER ${it.value}" }).joinToString("\n"))

    override fun toString(): String = "RunLedger(${run.size})"

    companion object {
        /** The ledger's file in Kestrel's `noBackupFilesDir`. */
        const val FILE = "hook-run-ledger.txt"
        private const val RUN = "run"
        private const val OWNER = "owner"

        // The process's ledger, which [HookConversations.watch] starts with the marks' rule.
        @Volatile
        internal var current: RunLedger? = null

        /** Begins a new run's ledger in this process (requests-begin); false before the hooks' rule started. */
        fun begin(): Boolean = current?.begin() != null

        /** This process's run's conversations as [RunLedger.reads] gives them; null without a begun ledger. */
        suspend fun reads(read: suspend (ConversationId) -> List<EventSummary>): List<ConversationRead>? = current?.reads(read)

        // A conversation that cannot be read gives null; a cancellation stays one.
        private suspend fun readable(read: suspend () -> List<EventSummary>): List<EventSummary>? = try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}

/** A conversation of the run's, as requests-check counts it: whether the owner acted in it, and its [events], null when unreadable. */
internal data class ConversationRead(val owner: Boolean, val events: List<EventSummary>?)
