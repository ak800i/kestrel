package dev.kestrel.app.debug

import dev.kestrel.customization.folder.Disjointness
import dev.kestrel.customization.folder.ExternalStorageIds
import dev.kestrel.customization.folder.FolderTree
import dev.kestrel.customization.folder.Relation
import dev.kestrel.customization.folder.TreeRelations

/**
 * The folders that a device test or a series makes with the shell on kestrel-api37 (plan 8D, Global Constraints), and
 * the one rule of whether the shell may delete one: only a folder that matches [PATH], and only while it is disjoint from
 * the owner's folder as recorded at that moment, by [Disjointness.of] over the external storage provider's document ids
 * ([ancestry]). An owner's folder of another provider cannot be compared, so the deletion is refused: the check fails
 * closed, as spec 22.9.1's does.
 */
internal object ShellFolders {
    const val EXTERNAL = ExternalStorageIds.AUTHORITY

    /**
     * A test's folder `Documents/KestrelTest-<8 hex>`, one below `Documents/KestrelEval/`, a session's
     * `Documents/KestrelEval/<32 hex>`, each also by the `-moved` name that a test's rename gives it, or a folder below one.
     */
    val PATH = Regex("Documents/(KestrelTest-[0-9a-f]{8}(-moved)?|KestrelEval/(KestrelTest-[0-9a-f]{8}(-moved)?|[0-9a-f]{32}(-moved)?))(/[A-Za-z0-9._-]+)*")

    /** [path] as the external storage provider names it, by its root document id `primary:<path>`; a shell's folder has no grant, so its address is none. */
    fun tree(path: String): FolderTree = FolderTree("shell:$path", EXTERNAL, "primary:$path")

    /** Whether [tree] is one of [folders], by the provider's identity: the external storage provider and the folder's root document id. */
    fun owns(folders: List<String>, tree: FolderTree): Boolean = tree.authority == EXTERNAL && folders.any { "primary:$it" == tree.root }

    /** The external storage provider's ancestry by its document ids ([ExternalStorageIds]); null for another provider. */
    val ancestry = object : TreeRelations {
        override suspend fun contains(parent: FolderTree, child: FolderTree): Boolean? = ExternalStorageIds.contains(parent, child)
    }

    /** Whether [path] is apart from [owner], the owner's folder by its record now; any folder is apart when he has none. */
    suspend fun apart(path: String, owner: FolderTree?): Boolean = owner == null || Disjointness.of(tree(path), owner, ancestry) == Relation.DISJOINT

    /** Whether the shell may delete [path]: a test's or a session's folder, disjoint from [owner] when the owner has a folder. */
    suspend fun deletable(path: String, owner: FolderTree?): Boolean = PATH.matches(path) && apart(path, owner)
}
