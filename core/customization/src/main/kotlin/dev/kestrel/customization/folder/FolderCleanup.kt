package dev.kestrel.customization.folder

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/**
 * An evaluation session's own folder as its cleanup sees it (spec 22.9.1; plan 8D): whether it is still there (null when
 * the provider cannot say), and its deletion. Only a debug build's session has one; the owner's folder never does.
 */
interface DisposableFolder {
    suspend fun exists(): Boolean?

    /** Deletes the folder; true when the provider deleted it or no longer finds it. */
    suspend fun delete(): Boolean
}

/**
 * The provider's own answer that a session's folder was disjoint from the owner's folder of the generation [owner] (the
 * owner's record's id, or `none`), recorded before the folder is deleted (review I5). It is reused after a restart only
 * while the owner's record is still that generation, because a provider may not answer for a folder that is gone.
 */
@Serializable
data class DisjointEvidence(val owner: String) {
    override fun toString(): String = "DisjointEvidence"
}

/** A session's cleanup's durable record: the steps done, and the evidence of disjointness before the folder's deletion. */
@Serializable
data class CleanupRecord(val done: List<String> = emptyList(), val evidence: DisjointEvidence? = null) {
    override fun toString(): String = "CleanupRecord(done=$done, evidence=${evidence != null})"
}

/** Where a session keeps its [CleanupRecord]: its own settings, which survive the process until the session ends. */
interface CleanupLog {
    suspend fun read(): CleanupRecord

    suspend fun write(record: CleanupRecord)
}

/** What a cleanup did: both steps are done, or the steps [skipped] wait for the next close or start. */
sealed interface CleanupEnd {
    data object Done : CleanupEnd

    data class Skipped(val steps: List<String>) : CleanupEnd
}

/**
 * The folder's steps of an evaluation session's end (spec 22.9.1; plan 8D, review I5), inside [ownership], each recorded
 * in [log] when it is done, so that a process's end between two steps resumes after the last one:
 * - [FOLDER]: when Kestrel no longer holds the session's grant, it can neither reach the folder nor learn more of it, so
 *   the step is the series' (whose shell removal checks the disjointness itself); when the provider no longer finds the
 *   folder, nothing is left to delete; else the provider's answer that the folder is disjoint from the owner's folder is
 *   recorded with the owner's generation *before* the deletion, and reused after a restart only for that generation; an
 *   unanswered or overlapping check is never disjoint, and the step waits;
 * - [GRANT]: the session's grant is released only when its address is not the owner's record's nor one of [keep] at that
 *   moment, because a release changes only the grant on that one address; no ancestry is needed, so a deleted folder
 *   never blocks it.
 * Every step runs without being cancelled once it began.
 */
class FolderCleanup(
    private val ownership: FolderOwnership,
    private val grants: GrantPort,
    private val relations: TreeRelations,
    private val log: CleanupLog,
    private val owner: suspend () -> FolderRecord?,
    private val keep: suspend () -> Set<String>,
) {
    suspend fun end(tree: FolderTree, folder: DisposableFolder): CleanupEnd = ownership.exclusive {
        withContext(NonCancellable) {
            var record = log.read()
            val skipped = mutableListOf<String>()
            for (step in STEPS) {
                if (step in record.done) continue
                // A step that cannot be taken stops the steps after it: the grant goes only after the folder.
                if (skipped.isNotEmpty()) {
                    skipped += step
                    continue
                }
                val taken = when (step) {
                    FOLDER -> deleteFolder(tree, folder, record).also { record = log.read() }
                    else -> releaseGrant(tree)
                }
                if (!taken) {
                    skipped += step
                    continue
                }
                record = record.copy(done = record.done + step)
                log.write(record)
            }
            if (skipped.isEmpty()) CleanupEnd.Done else CleanupEnd.Skipped(skipped)
        }
    }

    private suspend fun deleteFolder(tree: FolderTree, folder: DisposableFolder, record: CleanupRecord): Boolean {
        if (grants.persisted().none { it.uri == tree.uri }) return true
        when (folder.exists()) {
            false -> return true
            null -> return false
            true -> Unit
        }
        val ownerRecord = owner()
        val generation = ownerRecord?.id ?: NONE
        val proven = record.evidence?.owner == generation
        if (!proven) {
            if (ownerRecord != null && (tree.uri == ownerRecord.tree.uri || Disjointness.of(tree, ownerRecord.tree, relations) != Relation.DISJOINT)) return false
            log.write(record.copy(evidence = DisjointEvidence(generation)))
        }
        return folder.delete()
    }

    private suspend fun releaseGrant(tree: FolderTree): Boolean {
        if (tree.uri == owner()?.tree?.uri || tree.uri in keep()) return false
        grants.release(tree.uri)
        return true
    }

    override fun toString(): String = "FolderCleanup"

    companion object {
        const val FOLDER = "folder"
        const val GRANT = "grant"
        private const val NONE = "none"
        private val STEPS = listOf(FOLDER, GRANT)
    }
}
