package dev.kestrel.app.debug

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import dev.kestrel.app.customization.folder.SafFolder
import dev.kestrel.app.customization.folder.SafGrants
import dev.kestrel.app.customization.folder.SafTreeRelations
import dev.kestrel.app.customization.folder.SettingsFolderStore
import dev.kestrel.customization.folder.Choice
import dev.kestrel.customization.folder.CleanupEnd
import dev.kestrel.customization.folder.CleanupLog
import dev.kestrel.customization.folder.CleanupRecord
import dev.kestrel.customization.folder.DisposableFolder
import dev.kestrel.customization.folder.FolderChoice
import dev.kestrel.customization.folder.FolderCleanup
import dev.kestrel.customization.folder.FolderFailure
import dev.kestrel.customization.folder.FolderOwnership
import dev.kestrel.customization.folder.FolderRecord
import dev.kestrel.customization.folder.FolderSetting
import dev.kestrel.customization.folder.FolderSync
import dev.kestrel.customization.folder.FolderTree
import dev.kestrel.customization.folder.PickResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Ids
import dev.kestrel.privacy.SessionStore
import dev.kestrel.privacy.settings.SettingKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.serializer
import java.io.FileNotFoundException
import java.security.SecureRandom

/**
 * What the evaluation's sessions know of the owner's folder (plan 8D, review I5): the process's one lock of every folder's
 * ownership, which the owner's choice holds too, and the owner's record as it is at the moment that it is read.
 */
internal class OwnerFolderAccess(val ownership: FolderOwnership, val record: suspend () -> FolderRecord?) {
    override fun toString(): String = "OwnerFolderAccess"
}

/**
 * An evaluation session's disposable folder (main spec 22.9.1; plan 8D), in debug builds only: its sync and its choice in
 * the session's own store and settings, its pick, and its cleanup ([FolderCleanup]), whose checkpoints are in the session's
 * own settings. Everything of the owner's that it reads, it reads at that moment through [owner], inside the one lock of
 * every folder's ownership, and it never writes, releases or deletes any of it: the choice keeps the owner's folder apart
 * (the fifth check, first) and never releases the owner's grant; the cleanup deletes the folder only after the provider
 * answered that it is disjoint from the owner's, recorded with the owner's generation, and releases only the session's
 * own grant.
 */
internal class SessionFolder(
    private val session: String,
    private val storage: SessionStore,
    store: CustomizationStore,
    private val resolver: ContentResolver,
    private val owner: OwnerFolderAccess,
) {
    private val settings = SettingsFolderStore(storage.settings)
    private val grants = SafGrants(resolver)
    private val relations = SafTreeRelations(resolver)
    private val random = SecureRandom()

    val sync = FolderSync(store, settings, grants, { SafFolder(resolver, it.tree) }, System::currentTimeMillis)

    val choice = FolderChoice(
        sync, settings, grants, { SafFolder(resolver, it.tree) }, relations,
        apart = { listOfNotNull(owner.record()?.tree) },
        keep = { setOfNotNull(owner.record()?.tree?.uri) },
        newId = Ids::random,
        random = { size -> ByteArray(size).also(random::nextBytes) },
        ownership = owner.ownership,
    )

    private val log = object : CleanupLog {
        override suspend fun read(): CleanupRecord = storage.settings.get(CLEANUP)

        override suspend fun write(record: CleanupRecord) = storage.settings.set(CLEANUP, record)
    }

    private val cleanup = FolderCleanup(owner.ownership, grants, relations, log, owner.record) { setOfNotNull(owner.record()?.tree?.uri) }

    /**
     * A step after which the session's cleanup stops, as a process's end there: the device tests' seam for a cleanup that
     * resumes from its checkpoint. It is kept in the session's own settings, so that the storage that the next start's
     * registry opens on the session's file sees it as this one does; it stops one cleanup and is cleared when it does.
     */
    internal suspend fun endAfter(step: String) = storage.settings.set(END_AFTER, step)

    // Where the session is in its life, changed only inside the ownership's lock: a pick's result that returns once the
    // close began changes nothing (the fix round after Task 11, M3).
    private enum class Phase { OPEN, CLOSING, CLOSED }

    @Volatile
    private var phase = Phase.OPEN

    suspend fun record(): FolderRecord? = settings.setting().record

    /** The session's whole folder setting, which a device test compares when the session stands in for the owner. */
    suspend fun setting(): FolderSetting = settings.setting()

    /** What the last pick did, by its fixed word: `waiting`, `chosen`, `cancelled` or `refused:<check>`. */
    suspend fun pickState(): String = storage.settings.get(PICK)

    /**
     * Records the request of a pick at the session's folder `Documents/KestrelEval/<session>`, which the script made, and
     * answers it with its generation, which the starter of [PickerActivity] passes on (plan 8D's amendment of 2026-12-02:
     * adb's shell, or a device test's own process). The session's choice runs with the pick while the picker's activity
     * holds its grant (B76), and sees only that folder: a pick of any other, identified by the provider and the tree
     * document id, is `refused:elsewhere`, and its transient grant is never taken. The result is taken inside the
     * ownership's lock, so a close either ends before it or starts after it: a result that returns once the close began is
     * `refused:closed` while the session's storage stays (a partial close), and changes nothing once it is closed (the fix
     * round after Task 11, M3).
     */
    suspend fun pick(): DebugPicks.Asked {
        storage.settings.set(PICK, "waiting")
        return DebugPicks.expect(request(session), start(session), ::picked)
    }

    private suspend fun picked(pick: PickResult?) = owner.ownership.exclusive {
        val word = when (phase) {
            Phase.CLOSED -> return@exclusive
            Phase.CLOSING -> "refused:$CLOSED"
            Phase.OPEN -> when {
                pick == null -> "cancelled"
                pick.tree?.let { ShellFolders.owns(listOf(start(session)), it) } != true -> "refused:$ELSEWHERE"
                else -> when (val chosen = choice.chosen(pick)) {
                    is Choice.Chosen -> "chosen"
                    is Choice.Refused -> "refused:${chosen.check.wire}"
                }
            }
        }
        storage.settings.set(PICK, word)
    }

    /**
     * The folder's steps of the session's end (spec 22.9.1): the session's pick request is forgotten first, so that no
     * picker opens for it and no result is taken after it; the grant changes that a choice cut off by a process's end
     * left are finished ([FolderChoice.recover]); and then [FolderCleanup] deletes the session's folder and releases its
     * grant, each recorded in the session's settings when it is done. Runs inside the ownership's lock, which the caller
     * may hold already.
     */
    suspend fun end(): CleanupEnd = owner.ownership.exclusive {
        if (phase == Phase.OPEN) phase = Phase.CLOSING
        DebugPicks.forget(request(session))
        choice.recover()
        val record = record() ?: return@exclusive CleanupEnd.Done
        cleanup.end(record.tree, disposable(record.tree))
    }

    /** The session's storage is closed: a pick's result that still returns changes nothing. The caller holds the ownership's lock. */
    fun closed() {
        phase = Phase.CLOSED
    }

    // The session's folder through the documents provider, only ever for a session's own tree. Whether it is there is
    // SafFolder's one rule of a missing folder (spike S11's classes, and no row or no cursor); any other failure cannot say.
    private fun disposable(tree: FolderTree) = object : DisposableFolder {
        private val document = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree.uri), tree.root)

        override suspend fun exists(): Boolean? = try {
            SafFolder(resolver, tree).flags()
            true
        } catch (e: FolderFailure.Missing) {
            false
        } catch (e: FolderFailure) {
            null
        }

        override suspend fun delete(): Boolean {
            if (storage.settings.get(END_AFTER) == FolderCleanup.FOLDER) {
                // The device tests' seam, outside the provider's answer: the folder goes, and the process "ends" before the
                // step is recorded.
                storage.settings.set(END_AFTER, NO_STEP)
                withContext(Dispatchers.IO) { DocumentsContract.deleteDocument(resolver, document) }
                throw IllegalStateException("the process ended after the folder's deletion")
            }
            return deleted { withContext(Dispatchers.IO) { DocumentsContract.deleteDocument(resolver, document) } }
        }
    }

    override fun toString(): String = "SessionFolder"

    companion object {
        const val FOLDER = FolderCleanup.FOLDER
        const val GRANT = FolderCleanup.GRANT

        /** A pick's refusal before the grant's checks: the picker returned another folder than the session's (plan 8D). */
        const val ELSEWHERE = "elsewhere"

        /** A pick's refusal: its result returned once the session's close began (the fix round after Task 11, M3). */
        const val CLOSED = "closed"
        private val PICK = SettingKey("evaluation-folder-pick", String.serializer(), "none")
        private val CLEANUP = SettingKey("evaluation-folder-cleanup", CleanupRecord.serializer(), CleanupRecord())
        private const val NO_STEP = "none"
        private val END_AFTER = SettingKey("evaluation-folder-end-after", String.serializer(), NO_STEP)

        /** The parent of every evaluation session's folder below the primary storage. */
        const val ROOT = "Documents/KestrelEval"

        /** An evaluation session's folder, `Documents/KestrelEval/<32 hex>`: the one rule of its shape. */
        val SESSION = Regex("$ROOT/[0-9a-f]{32}")

        /** Where a session's folder lies below the primary storage, which the script makes before the pick. */
        fun start(session: String): String = "$ROOT/$session"

        private fun request(session: String): String = "session:$session"

        /**
         * What the provider's deletion of a session's folder answers to its cleanup (the fix round after Task 11, M2):
         * the provider's own answer; true when it no longer finds the folder ([FileNotFoundException]); false for every
         * other failure of the provider (such as `SecurityException`, `UnsupportedOperationException` or
         * `IllegalArgumentException`), a deletion that did not happen, so that the step waits and the close is partial
         * instead of an error. A cancellation is thrown.
         */
        suspend fun deleted(delete: suspend () -> Boolean): Boolean = try {
            delete()
        } catch (e: FileNotFoundException) {
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }
}
