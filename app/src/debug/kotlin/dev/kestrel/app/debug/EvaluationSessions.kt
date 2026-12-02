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
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.privacy.SessionStore
import dev.kestrel.privacy.settings.SettingKey
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.SecureRandom

/**
 * The evaluation's sessions (main spec 22.9.1; plan 8C), in debug builds only: each session is its own database file
 * with Kestrel's schema, its own key, store, memory (the same `SettingsMemoryStore` over its own settings, with its own
 * screenshot approvals) and safety overrides ([OVERRIDES]). A session exists while its file does and it is not closing;
 * [open] never makes one, so a pin of a session that has ended refuses its round. [finishClosing] finishes, at the
 * process's start, every close that stopped part-way, and erases every session's key whose file is gone. A space keeps its
 * session's stores, which SessionStore guards: a round that still holds the space when its session closes fails at its
 * next use of them, and nothing makes the session's file or keys again.
 */
internal class EvaluationSessions(private val context: Context) : EvaluationSpaces {
    private class Opened(val storage: SessionStore, val space: CustomizationSpace)

    private val lock = Mutex()
    private val opened = mutableMapOf<String, Opened>()

    /** A new session with [overrides]; its first write makes its file. */
    suspend fun create(overrides: RoundOverrides): String = lock.withLock {
        val session = newId()
        val storage = SessionStore.open(context, session)
        storage.settings.set(OVERRIDES, overrides)
        opened[session] = Opened(storage, space(session, storage))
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

    /**
     * Ends [session] in order (spec 22.9.1), each step idempotent: true when it ended a session whose file was there.
     * A session without a file makes nothing, neither a file nor a key: it erases only the keys that a close left
     * without their file, and answers false (review M2 of plan 8C's Task 12).
     */
    suspend fun close(session: String): Boolean = lock.withLock {
        val storage = opened.remove(session)?.storage ?: if (session in SessionStore.sessions(context)) SessionStore.open(context, session) else null
        if (storage == null) {
            SessionStore.eraseOrphanKeys(context)
            return@withLock false
        }
        storage.close()
        true
    }

    fun sessions(): List<String> = SessionStore.sessions(context)

    /** At the process's start: finishes each close that stopped after its mark, and erases the keys whose files are gone. */
    suspend fun finishClosing(): Int = lock.withLock {
        var finished = 0
        for (session in SessionStore.sessions(context)) {
            val storage = SessionStore.open(context, session)
            if (storage.closing()) {
                storage.close()
                finished++
            }
        }
        SessionStore.eraseOrphanKeys(context)
        finished
    }

    private suspend fun openLocked(session: String): Opened? {
        opened[session]?.let { return it }
        if (session !in SessionStore.sessions(context)) return null
        val storage = SessionStore.open(context, session)
        if (storage.closing()) return null
        return Opened(storage, space(session, storage)).also { opened[session] = it }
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
