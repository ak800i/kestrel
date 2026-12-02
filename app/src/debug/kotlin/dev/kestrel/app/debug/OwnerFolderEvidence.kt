package dev.kestrel.app.debug

import android.content.ContentResolver
import dev.kestrel.app.AppGraph
import dev.kestrel.customization.folder.FolderSetting
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.StoredSetting

/**
 * What the evaluation and the device tests compare of an owner's folder before and after (spec 22.9.1; plan 8D, review I6
 * and round 3, I5): the setting's record by its id and the provider's identity (authority, root document and address),
 * the work that the setting records (a grant being taken, old grants to release, a Delete all to finish, the ignored
 * documents), the grant on that address with its flags, and the folder's whole [FolderInventory]. Nothing that changes by
 * time alone is in it (the state, the backoff, the scan's cursor), nor the sessions' grants. Two are compared with equals,
 * never through toString, which prints only counts; evidence that is not [complete] proves nothing, and [lines] says so.
 */
internal data class OwnerFolderEvidence(
    val record: String?,
    val authority: String?,
    val root: String?,
    val uri: String?,
    val work: String,
    val grant: String?,
    val files: List<String>,
    val complete: Boolean,
) {
    /** What the hook hashes; null when the evidence is incomplete, which the hook answers as `folder=incomplete`. */
    fun lines(): List<String>? =
        if (!complete) null else listOf("record=$record", "authority=$authority", "root=$root", "uri=$uri", "work=$work", "grant=$grant") + files

    override fun toString(): String = "OwnerFolderEvidence(record=${record != null}, files=${files.size}, complete=$complete)"

    companion object {
        /** The evidence of [setting], with Kestrel's persisted [grants] (address to read and write) and its folder's [inventory], null when unreachable. */
        fun of(setting: FolderSetting, grants: Map<String, Pair<Boolean, Boolean>>, inventory: FolderInventory?): OwnerFolderEvidence {
            val tree = setting.record?.tree
            val deleting = setting.deleting?.let { manifest -> "${manifest.byPath.toSortedMap()} ${manifest.documents.map { "${it.id} ${it.source} ${it.fingerprints}" }.sorted()}" }
            return OwnerFolderEvidence(
                setting.record?.id,
                tree?.authority,
                tree?.root,
                tree?.uri,
                "taking=${setting.taking} releasing=${setting.releasing.sorted()} deleting=$deleting ignored=${setting.ignored.map { "${it.id} ${it.source} ${it.fingerprints}" }.sorted()}",
                tree?.uri?.let { grants[it] }?.let { (read, write) -> (if (read) "r" else "") + (if (write) "w" else "") },
                inventory?.files.orEmpty(),
                tree == null || inventory?.complete == true,
            )
        }

        /** The evidence of a context's [setting] on this device now: the owner's, or a test's stand-in's. */
        suspend fun of(setting: FolderSetting, resolver: ContentResolver): OwnerFolderEvidence {
            val grants = resolver.persistedUriPermissions.associate { it.uri.toString() to (it.isReadPermission to it.isWritePermission) }
            val inventory = setting.record?.let { record -> runCatching { FolderInventory.read(resolver, record.tree) }.getOrNull() }
            return of(setting, grants, inventory)
        }

        /** The owner's evidence on this device now, read only. */
        suspend fun read(graph: AppGraph, resolver: ContentResolver): OwnerFolderEvidence = read(graph.settings) { of(it, resolver) }

        /**
         * The owner's evidence from [settings], by the strict read that repairs nothing (review round 6): a folder setting
         * that cannot be read is [UNREADABLE], incomplete evidence, which proves nothing and which [lines] answers as
         * `folder=incomplete`; it is never taken for an owner without a folder, and it stays byte for byte. [evidence]
         * reads the device for a setting that could be read.
         */
        suspend fun read(settings: SettingsStore, evidence: suspend (FolderSetting) -> OwnerFolderEvidence): OwnerFolderEvidence =
            when (val stored = OwnerFolderPrecondition.read(settings)) {
                StoredSetting.Absent -> evidence(FolderSetting())
                is StoredSetting.Value -> evidence(stored.value)
                is StoredSetting.Unreadable -> UNREADABLE
            }

        /** The evidence of an owner's folder setting that cannot be read: incomplete. */
        val UNREADABLE = OwnerFolderEvidence(null, null, null, null, "setting=unreadable", null, emptyList(), complete = false)
    }
}
