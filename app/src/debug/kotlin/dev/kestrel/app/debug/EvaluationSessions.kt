package dev.kestrel.app.debug

import android.content.Context
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.app.AppGraph
import dev.kestrel.app.agent.SettingsMemoryStore
import dev.kestrel.app.agent.eyes.ScreenshotApprovals
import dev.kestrel.app.customization.CustomizationSpace
import dev.kestrel.app.customization.EvaluationSpaces
import dev.kestrel.app.customization.RoomCustomizationRows
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.customization.folder.CleanupEnd
import dev.kestrel.customization.folder.FolderTree
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.privacy.SessionStore
import dev.kestrel.privacy.settings.SettingKey
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.SecureRandom

/** What a session's close did (spec 22.9.1; plan 8D). */
internal sealed interface SessionClose {
    data object Closed : SessionClose

    /** No session's file was there; nothing was made. */
    data object NotThere : SessionClose

    /** The folder's steps [skipped] were not taken, so the session's database stays for the next close or start. */
    data class Partial(val skipped: List<String>) : SessionClose
}

/**
 * The evaluation's sessions (main spec 22.9.1; plan 8C), in debug builds only: each session is its own database file
 * with Kestrel's schema, its own key, store, memory (the same `SettingsMemoryStore` over its own settings, with its own
 * screenshot approvals) and safety overrides ([OVERRIDES]). A session exists while its file does and it is not closing;
 * [open] never makes one, so a pin of a session that has ended refuses its round. [finishClosing] finishes, at the
 * process's start, every close that stopped part-way, and erases every session's key whose file is gone. A space keeps its
 * session's stores, which SessionStore guards: a round that still holds the space when its session closes fails at its
 * next use of them, and nothing makes the session's file or keys again. Each session has its disposable folder
 * ([SessionFolder], plan 8D), whose steps a close runs before the database and keys end. Every close and inishClosing
 * takes the process's one lock of folders' ownership ([OwnerFolderAccess.ownership]) before its own, the order that every
 * caller keeps (plan 8D, review I5).
 */
internal class EvaluationSessions(private val context: Context, internal val owner: OwnerFolderAccess) : EvaluationSpaces {
    private class Opened(val storage: SessionStore, val space: CustomizationSpace, val folder: SessionFolder)

    private val lock = Mutex()
    private val opened = mutableMapOf<String, Opened>()

    /** A new session with [overrides]; its first write makes its file. */
    suspend fun create(overrides: RoundOverrides): String = lock.withLock {
        val session = newId()
        val storage = SessionStore.open(context, session)
        storage.settings.set(OVERRIDES, overrides)
        opened[session] = opened(session, storage)
        session
    }

    /**
     * A new session with [overrides], which [prepare] fills; when [prepare] fails, also by its cancellation, the session
     * is closed again, so that no half-made session stays open (review M1 of plan 8C's Task 12).
     */
    suspend fun <T> withNew(overrides: RoundOverrides, prepare: suspend (session: String) -> T): T {
        val session = create(overrides)
        try {
            return prepare(session)
        } catch (e: Throwable) {
            withContext(NonCancellable) { close(session) }
            throw e
        }
    }

    override suspend fun open(session: String): CustomizationSpace? = lock.withLock { openLocked(session)?.space }

    /** Session [session]'s folder (plan 8D); null for a session that is not open. */
    suspend fun folder(session: String): SessionFolder? = lock.withLock { openLocked(session)?.folder }

    /** The folders that the open sessions recorded, which the owner's pick must stay apart from (spec 22.4.2). */
    suspend fun folderTrees(): List<FolderTree> = lock.withLock {
        SessionStore.sessions(context).mapNotNull { openLocked(it)?.folder?.record()?.tree }
    }

    /**
     * Ends [session] in order (spec 22.9.1), each step idempotent: it is marked closing, so that no round opens it again;
     * its folder's steps run, each after the disjointness check; and only when both are done are its database and keys
     * ended (plan 8C). A session without a file makes nothing: it erases only the keys that a close left without their file.
     */
    suspend fun close(session: String): SessionClose = owner.ownership.exclusive {
        lock.withLock {
            val entry = opened.remove(session)
            val storage = entry?.storage ?: if (session in SessionStore.sessions(context)) SessionStore.open(context, session) else null
            if (storage == null) {
                SessionStore.eraseOrphanKeys(context)
                return@withLock SessionClose.NotThere
            }
            ended(session, storage, entry?.folder)
        }
    }

    fun sessions(): List<String> = SessionStore.sessions(context)

    /** At the process's start: finishes each close that stopped after its mark, and erases the keys whose files are gone. */
    suspend fun finishClosing(): Int = owner.ownership.exclusive {
        lock.withLock {
            var finished = 0
            for (session in SessionStore.sessions(context)) {
                val storage = SessionStore.open(context, session)
                if (storage.closing()) {
                    if (ended(session, storage, null) == SessionClose.Closed) finished++
                }
            }
            SessionStore.eraseOrphanKeys(context)
            finished
        }
    }

    // The close's order after the mark: the folder's steps, then the database and keys, only when the steps are done.
    private suspend fun ended(session: String, storage: SessionStore, folder: SessionFolder?): SessionClose {
        if (!storage.closing()) storage.markClosing()
        val steps = (folder ?: SessionFolder(session, storage, CustomizationStore(CustomizationContext.Evaluation(session), RoomCustomizationRows(storage.customizations), System::currentTimeMillis), context.contentResolver, owner)).end()
        if (steps is CleanupEnd.Skipped) return SessionClose.Partial(steps.steps)
        storage.close()
        return SessionClose.Closed
    }

    private suspend fun openLocked(session: String): Opened? {
        opened[session]?.let { return it }
        if (session !in SessionStore.sessions(context)) return null
        val storage = SessionStore.open(context, session)
        if (storage.closing()) return null
        return opened(session, storage).also { opened[session] = it }
    }

    private fun opened(session: String, storage: SessionStore): Opened {
        val space = space(session, storage)
        return Opened(storage, space, SessionFolder(session, storage, space.store, context.contentResolver, owner))
    }

    private fun space(session: String, storage: SessionStore): CustomizationSpace {
        val evaluation = CustomizationContext.Evaluation(session)
        val approvals = ScreenshotApprovals(storage.settings)
        return CustomizationSpace(
            evaluation,
            CustomizationStore(evaluation, RoomCustomizationRows(storage.customizations), System::currentTimeMillis),
            SettingsMemoryStore(storage.settings, approvals::approved, approvals::approve),
        ) { storage.settings.get(OVERRIDES) }
    }

    override fun toString(): String = "EvaluationSessions(opened=${opened.size})"

    companion object {
        /** A session's safety overrides, in its own settings table only. */
        val OVERRIDES = SettingKey("evaluation-overrides", RoundOverrides.serializer(), RoundOverrides.NONE)

        private val random = SecureRandom()

        /** 32 lower-case hexadecimal characters, which `CustomizationContext.SESSION` takes. */
        fun newId(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }

        /** The sessions that [DebugKestrelApplication] installed into [graph]'s rounds. */
        fun of(graph: AppGraph): EvaluationSessions =
            graph.roundCustomizations.evaluations as? EvaluationSessions ?: throw HookError("the evaluation's sessions are not installed")
    }
}
