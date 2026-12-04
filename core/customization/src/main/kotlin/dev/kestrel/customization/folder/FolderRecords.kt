package dev.kestrel.customization.folder

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A picked folder by its tree's address ([uri]), its provider's [authority] and its root's document id ([root]), as the
 * provider names them (spec 22.4.2 and 22.9.1); the disjointness check compares these, never an address's text.
 * toString prints none of them.
 */
@Serializable
data class FolderTree(val uri: String, val authority: String, val root: String) {
    override fun toString(): String = "FolderTree"
}

/** The grant that a context took for its folder (spec 22.3.2), with a random [id] that names what was written into it. */
@Serializable
data class FolderRecord(val id: String, val tree: FolderTree) {
    override fun toString(): String = "FolderRecord"
}

/** The folder's states (spec 22.4.2), which the Customizations screen shows with what to do; each is its fixed word. */
@Serializable
enum class FolderState {
    @SerialName("none") NONE,

    @SerialName("ready") READY,

    @SerialName("read-only") READ_ONLY,

    @SerialName("revoked") REVOKED,

    @SerialName("missing") MISSING,

    @SerialName("unavailable") UNAVAILABLE,
}

/**
 * The backoff after the folder's queries failed (spec 22.4.3, "Failures"): the next try after 1 minute, then 2, 4 and so
 * on up to an hour, as the index of past conversations does (section 13.4); after an hour of failures the screen says
 * "Kestrel can't reach its folder right now." ([longFailing], spec 22.4.2). A healthy folder's is `FolderHealth()`, which
 * every sync that reached the folder, or found it revoked or missing, stores.
 */
@Serializable
data class FolderHealth(val failingSince: Long? = null, val failures: Int = 0, val nextTry: Long? = null) {
    fun failed(now: Long): FolderHealth {
        val count = failures + 1
        val wait = minOf(HOUR, MINUTE shl minOf(count - 1, 6))
        return FolderHealth(failingSince ?: now, count, now + wait)
    }

    fun waits(now: Long): Boolean = nextTry != null && now < nextTry

    fun longFailing(now: Long): Boolean = failingSince != null && now - failingSince >= HOUR

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}

/**
 * A context's folder: its record, its state as the last sync found it, and the backoff (spec 22.3.2, `CUSTOMIZATION_FOLDER`).
 * Three records of work that must survive a process's end (plan 8D), each written before the work and cleared after it:
 * [taking] is the address of a grant that a choice is taking and that no record held before ([FolderChoice]); [releasing]
 * are the old grants that a choice must release, written in the same write as the new [record]; and [deleting] is the
 * ignore manifest of a "Delete all customizations" whose ignored versions are not installed yet, by the path that a scan
 * stages at, and the documents by their ids ([FolderSync.deletingAll]). The next choice, sync or [FolderChoice.recover]
 * finishes each of them. [ignored] are the documents of this record's folder whose bytes a deletion in Kestrel ignores by
 * the document's identity, independent of the items, which are gone (review round 3, I3); a scan consults them before it
 * classifies a file's name, and a sync drops each whose document the folder no longer lists.
 */
@Serializable
data class FolderSetting(
    val record: FolderRecord? = null,
    val state: FolderState = FolderState.NONE,
    val health: FolderHealth = FolderHealth(),
    val taking: String? = null,
    val releasing: List<String> = emptyList(),
    val deleting: DeleteManifest? = null,
    val ignored: List<IgnoredDocument> = emptyList(),
    val readme: ReadmeWrite? = null,
) {
    override fun toString(): String =
        "FolderSetting(record=${record != null}, state=$state, failures=${health.failures}, taking=${taking != null}, releasing=${releasing.size}, " +
            "deleting=${deleting != null}, ignored=${ignored.size}, readme=${readme != null})"
}

/**
 * Kestrel's write of its README into this record's folder (spec 22.4.4; plan 8D, Task 6's re-check), recorded before the
 * create, as the store records an item's write before it (`FolderOperations.startWrite`), with the document's [id] once
 * the provider made it. Kestrel never writes into a README again and never deletes one (D38). The read-back after the
 * write and each later scan settle it by [FolderReadme.judge]; a README that holds a part of Kestrel's text, or one whose
 * read failed, keeps the record as [incomplete], and only then does the screen ask the owner to delete it
 * ([FolderStatus.readmeIncomplete]): a write under way, or one that a cancellation cut, is not known to be incomplete
 * (plan 8D, the fix round after Task 9, C). toString prints only whether the id is known and whether it is incomplete.
 */
@Serializable
data class ReadmeWrite(val id: String? = null, val incomplete: Boolean = false) {
    override fun toString(): String = "ReadmeWrite(made=${id != null}, incomplete=$incomplete)"
}

/**
 * A document of the folder whose bytes Kestrel ignores by the document's identity (review round 3, I3): its document [id],
 * the path that it was at when the deletion read it ([source]), and the [fingerprints] that need nothing. Other bytes in
 * the same document are the owner's new content, which the scan stages as usual. toString prints only the count.
 */
@Serializable
data class IgnoredDocument(val id: String, val source: String, val fingerprints: List<String>) {
    override fun toString(): String = "IgnoredDocument(fingerprints=${fingerprints.size})"
}

/**
 * "Delete all customizations"' manifest (spec 22.3.8): the fingerprints by the path that a scan stages them at, which the
 * store keeps as ignored versions under its new key, and the documents by their ids ([IgnoredDocument]), which the
 * folder's setting keeps. toString prints only counts.
 */
@Serializable
data class DeleteManifest(val byPath: Map<String, List<String>> = emptyMap(), val documents: List<IgnoredDocument> = emptyList()) {
    override fun toString(): String = "DeleteManifest(paths=${byPath.size}, documents=${documents.size})"
}

/**
 * Where a context keeps its folder's setting and its scan's cursor (spec 22.3.2 and 22.9.1): the owner's encrypted
 * settings, or an evaluation session's own settings table. One sync runs at a time per context ([FolderSync]'s lock), so
 * each value is read and written whole.
 */
interface FolderSettings {
    suspend fun setting(): FolderSetting

    suspend fun setSetting(value: FolderSetting)

    suspend fun cursor(): ScanCursor

    suspend fun setCursor(value: ScanCursor)
}
