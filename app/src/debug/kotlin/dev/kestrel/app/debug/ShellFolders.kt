package dev.kestrel.app.debug

import dev.kestrel.customization.folder.Disjointness
import dev.kestrel.customization.folder.ExternalStorageIds
import dev.kestrel.customization.folder.FolderTree
import dev.kestrel.customization.folder.Relation
import dev.kestrel.customization.folder.TreeRelations

/**
 * The folders that a device test or a series makes with the shell on kestrel-api37 (plan 8D, Global Constraints), and
 * the one rule of whether the shell may delete one: only a shell path ([isShellPath]), and only while it is disjoint from
 * the owner's folder as recorded at that moment, by [Disjointness.of] over the external storage provider's document ids
 * ([ancestry]). An owner's folder of another provider cannot be compared, so the deletion is refused: the check fails
 * closed, as spec 22.9.1's does. Every path that this object judges must be canonical by the provider's one rule
 * ([ExternalStorageIds.isCanonical]: no empty, `.` or `..` segment), so that no path names another folder than its shape
 * says (plan 8D, the fix round after Task 9).
 */
internal object ShellFolders {
    const val EXTERNAL = ExternalStorageIds.AUTHORITY

    // A test's folder `Documents/KestrelTest-<8 hex>`, one below `Documents/KestrelEval/`, a session's
    // `Documents/KestrelEval/<32 hex>`, each also by the `-moved` name that a test's rename gives it, or a folder below one.
    // Its shape only: a dot segment matches it, and [isShellPath] refuses it by the canonical rule.
    private val SHAPE = Regex("Documents/(KestrelTest-[0-9a-f]{8}(-moved)?|KestrelEval/(KestrelTest-[0-9a-f]{8}(-moved)?|[0-9a-f]{32}(-moved)?))(/[A-Za-z0-9._-]+)*")

    /** Whether [path] is a folder that a test or a series may make and delete with the shell: of its shape, and canonical. */
    fun isShellPath(path: String): Boolean = SHAPE.matches(path) && canonical(path)

    /** [path] as the external storage provider names it, by its root document id `primary:<path>`; a shell's folder has no grant, so its address is none. */
    fun tree(path: String): FolderTree = FolderTree("shell:$path", EXTERNAL, "primary:$path")

    /** Whether [tree] is one of [folders], by the provider's identity: the external storage provider and the folder's root document id. */
    fun owns(folders: List<String>, tree: FolderTree): Boolean = tree.authority == EXTERNAL && folders.any { "primary:$it" == tree.root }

    /** The external storage provider's ancestry by its document ids ([ExternalStorageIds]); null for another provider. */
    val ancestry = object : TreeRelations {
        override suspend fun contains(parent: FolderTree, child: FolderTree): Boolean? = ExternalStorageIds.contains(parent, child)
    }

    /**
     * Whether [path], a canonical path, is apart from [owner], the owner's folder by its record now; any canonical folder is
     * apart when he has none.
     */
    suspend fun apart(path: String, owner: FolderTree?): Boolean =
        canonical(path) && (owner == null || Disjointness.of(tree(path), owner, ancestry) == Relation.DISJOINT)

    /** Whether the shell may delete [path]: a shell path, disjoint from [owner] when the owner has a folder. */
    suspend fun deletable(path: String, owner: FolderTree?): Boolean = isShellPath(path) && apart(path, owner)

    /**
     * The one shell command that deletes [path], with its path quoted and after `--`, or null when [path] is not
     * [deletable] from [owner] now; the caller holds the lock of folders' ownership and reserves [path] before it runs it.
     */
    suspend fun deletion(path: String, owner: FolderTree?): String? = if (deletable(path, owner)) "rm -rf -- ${quoted(path)}" else null

    /** [path] below the primary storage as one quoted word of the device's shell; a shell path holds no quote. */
    fun quoted(path: String): String {
        require('\'' !in path) { "A shell's folder path holds no quote" }
        return "'/sdcard/$path'"
    }

    private fun canonical(path: String): Boolean = ExternalStorageIds.isCanonical(tree(path).root)
}
