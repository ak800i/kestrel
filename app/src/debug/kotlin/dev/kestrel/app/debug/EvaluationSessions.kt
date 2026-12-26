package dev.kestrel.app.debug

import android.content.Context
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.app.AppGraph
import dev.kestrel.app.agent.eyes.ScreenshotApprovals
import dev.kestrel.app.agent.eyes.SessionScreenshotConsent
import dev.kestrel.app.customization.CustomizationSpace
import dev.kestrel.app.customization.EvaluationSpaces
import dev.kestrel.app.customization.RecentContactsStore
import dev.kestrel.app.customization.RoomCustomizationRows
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.app.customization.folder.ContextFolder
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.customization.conversion.MemoryConversion
import dev.kestrel.customization.folder.CleanupEnd
import dev.kestrel.customization.folder.FolderTree
import dev.kestrel.customization.learning.LearningGroupSteps
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.privacy.SessionStore
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.serializer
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
 * with Kestrel's schema, its own key, store (its routines among its skills, plan 8F), found contacts and screenshot
 * approvals over its own settings, and safety overrides ([OVERRIDES]). A session exists while its file does and it is not closing;
 * [open] never makes one, so a pin of a session that has ended refuses its round. [finishClosing] finishes, at the
 * process's start, every close that stopped part-way, and erases every session's key whose file is gone. A space keeps its
 * session's stores, which SessionStore guards: a round that still holds the space when its session closes fails at its
 * next use of them, and nothing makes the session's file or keys again. Each session has its disposable folder
 * ([SessionFolder], plan 8D), whose steps a close runs before the database and keys end. Every close and finishClosing
 * takes the process's one lock of folders' ownership ([OwnerFolderAccess.ownership]) before its own, the order that every
 * caller keeps (plan 8D, review I5).
 *
 * The registry keeps one instance of each session's storage from its first use until its storage's close ended: an
 * open session in `opened`, and a session whose close began, also one that stopped part-way ([SessionClose.Partial]), in
 * `closing`, which every later close, [finishClosing], [folderTrees] and [open] reuse. So no second database and no
 * second session gate is ever opened on a session's file, and the close that ends it waits for every use in flight of the
 * one instance (the fix round after Task 11, I1). [report] takes a failure that this registry handled, by its classes only.
 */
internal class EvaluationSessions(
    private val context: Context,
    internal val owner: OwnerFolderAccess,
    internal val report: (String, Throwable) -> Unit,
    internal val clock: EvaluationClockProtection = EvaluationClockProtection.ofDevice(context),
) : EvaluationSpaces {
    // [converted] says whether the session's old memory was moved into its store, which its first use does ([openLocked]).
    private class Opened(val storage: SessionStore, val space: CustomizationSpace, val folder: SessionFolder, var converted: Boolean)

    private val lock = Mutex()
    private val opened = mutableMapOf<String, Opened>()
    private val closing = mutableMapOf<String, Opened>()

    /**
     * A new session with [overrides], and with [learning] the debug-only switch that lets its rounds learn routes (plan
     * 8E; spec 22.8.3's amendment); its first write makes its file. A new session holds no old memory, so it is only
     * marked as converted, and nothing is converted (review M2 of Task 10); when a write fails, the session's file and keys
     * end again, so that no session is left that no caller knows. On a device that [clock] protects, the session's clock
     * policy is installed before any model action (plan 9C, decision 14).
     */
    suspend fun create(overrides: RoundOverrides, learning: Boolean = false): String = lock.withLock {
        val session = newId()
        val storage = SessionStore.open(context, session)
        val entry = try {
            MemoryConversion(RoomCustomizationRows(storage.customizations), System::currentTimeMillis).markNew()
            storage.settings.set(OVERRIDES, overrides)
            storage.settings.set(LEARNING, learning)
            clock.created(storage.settings)
            opened(session, storage, converted = true)
        } catch (e: Throwable) {
            withContext(NonCancellable) { storage.close() }
            throw e
        }
        opened[session] = entry
        session
    }

    /**
     * A new session with [overrides] and [learning] ([create]), which [prepare] fills; when [prepare] fails, also by its
     * cancellation, the session is closed again, so that no half-made session stays open (review M1 of plan 8C's Task 12).
     */
    suspend fun <T> withNew(overrides: RoundOverrides, learning: Boolean = false, prepare: suspend (session: String) -> T): T {
        val session = create(overrides, learning)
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

    /** The settings of open session [session] (plan 8E), which the hooks read without opening its database a second time; null when it is not open. */
    suspend fun settings(session: String): SettingsStore? = lock.withLock { openLocked(session)?.storage?.settings }

    /**
     * The folders that the sessions recorded, the open ones' and those whose close has not ended, which the owner's pick
     * must stay apart from (spec 22.4.2), each read through the session's kept storage (the fix round after Task 11, M1).
     */
    suspend fun folderTrees(): List<FolderTree> = lock.withLock {
        SessionStore.sessions(context).mapNotNull { keptLocked(it)?.folder?.record()?.tree }
    }

    /**
     * The storage that this registry keeps for [session], open or closing, without opening one; null when it keeps none.
     * The device tests check with it that a close reuses the one instance.
     */
    suspend fun kept(session: String): SessionStore? = lock.withLock { (opened[session] ?: closing[session])?.storage }

    /**
     * Lets every storage that this registry keeps go without ending its session ([SessionStore.release]), as the process's
     * end does; the device tests' restart runs it before a new registry opens the same files, so that no session's file
     * has two databases open on it.
     */
    suspend fun release() = lock.withLock {
        (opened.values + closing.values).forEach { it.storage.release() }
        opened.clear()
        closing.clear()
    }

    /**
     * Ends [session] in order (spec 22.9.1), each step idempotent: it is marked closing, so that no round opens it again;
     * its folder's steps run, each after the disjointness check; and only when both are done are its database and keys
     * ended (plan 8C). A session without a file makes nothing: it erases only the keys that a close left without their file.
     */
    suspend fun close(session: String): SessionClose = owner.ownership.exclusive {
        lock.withLock {
            val entry = keptLocked(session)
            if (entry == null) {
                SessionStore.eraseOrphanKeys(context)
                return@withLock SessionClose.NotThere
            }
            ended(session, entry)
        }
    }

    fun sessions(): List<String> = SessionStore.sessions(context)

    /**
     * At the process's start: finishes each close that began and did not end, and erases the keys whose files are gone. A
     * session whose close fails is reported, and the next session's close still runs (the fix round after Task 11, M2).
     * Answers how many sessions it ended.
     */
    suspend fun finishClosing(): Int = owner.ownership.exclusive {
        lock.withLock {
            var finished = 0
            for (session in SessionStore.sessions(context)) {
                try {
                    val entry = keptLocked(session) ?: continue
                    if (session !in closing && !entry.storage.closing()) continue
                    if (ended(session, entry) == SessionClose.Closed) finished++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    report(FINISH, e)
                }
            }
            SessionStore.eraseOrphanKeys(context)
            finished
        }
    }

    // The close's order after the mark: the folder's steps, then the database and keys, only when the steps are done. The
    // session is kept as closing from here until its storage's close ended, also when a step throws.
    private suspend fun ended(session: String, entry: Opened): SessionClose {
        opened.remove(session)
        closing[session] = entry
        if (!entry.storage.closing()) entry.storage.markClosing()
        val steps = entry.folder.end()
        if (steps is CleanupEnd.Skipped) return SessionClose.Partial(steps.steps)
        entry.storage.close()
        entry.folder.closed()
        closing.remove(session)
        return SessionClose.Closed
    }

    // An open session's kept instance for its use, converted first (plan 8E): its old memory moves into its own store before
    // its first use, as the owner's does at the start, once per kept instance. A session whose conversion fails is not used:
    // the hook's open fails and names the domain, and the instance stays kept, so that a close still ends it and the next
    // use tries again (review I1 of Task 10).
    private suspend fun openLocked(session: String): Opened? {
        val entry = keptLocked(session)?.takeIf { session in opened } ?: return null
        if (!entry.converted) {
            convert(entry.storage)
            entry.converted = true
        }
        return entry
    }

    // The session's one kept instance: this registry's, or else its storage opened once from its file and kept as open or
    // as closing, by its mark; null when its file is not there. It reads the kept storage only, and converts nothing, so
    // that a close, finishClosing and folderTrees work also for a session whose old memory cannot be converted.
    private suspend fun keptLocked(session: String): Opened? {
        opened[session]?.let { return it }
        closing[session]?.let { return it }
        if (session !in SessionStore.sessions(context)) return null
        val entry = opened(session, SessionStore.open(context, session), converted = false)
        if (entry.storage.closing()) closing[session] = entry else opened[session] = entry
        return entry
    }

    // The one builder of a session's instance (plan 8E's amendment "8D as built", 3), which create and keptLocked call: the
    // session's space has the learning loop's full scope by the switch in its own settings, and else none (plan 8H), so a
    // session opened again after a restart keeps it; on a device that [clock] protects, it opens with its clock policy.
    private suspend fun opened(session: String, storage: SessionStore, converted: Boolean): Opened {
        val evaluation = CustomizationContext.Evaluation(session)
        val store = CustomizationStore(evaluation, RoomCustomizationRows(storage.customizations), System::currentTimeMillis, LearningGroupSteps.all)
        val folder = SessionFolder(session, storage, store, context.contentResolver, owner)
        val learning = storage.settings.get(LEARNING)
        return Opened(storage, space(evaluation, storage, store, folder, learning), folder, converted)
    }

    private suspend fun convert(storage: SessionStore) {
        val report = MemoryConversion(RoomCustomizationRows(storage.customizations), System::currentTimeMillis).run()
        report.failed.firstOrNull()?.let { throw IllegalStateException("the session's ${it.domain.wire} could not be converted", it.cause) }
        check(report.unreadable.isEmpty()) { "the session's ${report.unreadable.joinToString(" and ") { it.wire }} cannot be read" }
    }

    // The session's space over its store and its own folder, whose deletion the learning loop's removal of a due skill
    // folder runs inside (plan 8H), and its debug-only learning switch as the session was opened with it (plan 8E). A
    // session's folder syncs only when its hook asks for it (plan 8D), so a change requests no sync of it.
    private fun space(evaluation: CustomizationContext.Evaluation, storage: SessionStore, store: CustomizationStore, folder: SessionFolder, learning: Boolean) =
        CustomizationSpace(
            evaluation,
            store,
            RecentContactsStore(storage.settings),
            SessionScreenshotConsent(ScreenshotApprovals(storage.settings)) { storage.settings.get(OVERRIDES).screenshots },
            ContextFolder(folder.sync, folder.choice) {},
            learningSwitch = { learning },
            routes = dev.kestrel.app.customization.LearnedRoutes(storage.settings),
            clockPolicy = clock.policy(storage.settings),
        ) { storage.settings.get(OVERRIDES) }

    override fun toString(): String = "EvaluationSessions(opened=${opened.size}, closing=${closing.size})"

    companion object {
        /** A session's safety overrides, in its own settings table only. */
        val OVERRIDES = SettingKey("evaluation-overrides", RoundOverrides.serializer(), RoundOverrides.NONE)

        /** The session's debug-only learning switch (plan 8E; spec 22.8.3's amendment): only the `learning` command's session sets it. */
        val LEARNING = SettingKey("evaluation-learning", Boolean.serializer(), false)

        /** What [finishClosing] names when it reports a session's close that failed. */
        const val FINISH = "An evaluation session's close at the start"

        private val random = SecureRandom()

        /** 32 lower-case hexadecimal characters, which `CustomizationContext.SESSION` takes. */
        fun newId(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }

        /** The sessions that [DebugKestrelApplication] installed into [graph]'s rounds. */
        fun of(graph: AppGraph): EvaluationSessions =
            graph.roundCustomizations.evaluations as? EvaluationSessions ?: throw HookError("the evaluation's sessions are not installed")
    }
}
