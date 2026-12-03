package dev.kestrel.customization.folder

/** How two picked folders stand to each other (spec 22.9.1). */
enum class Relation { DISJOINT, SAME, OVERLAP, UNKNOWN }

/**
 * Whether one picked tree holds another, by its provider's own ancestry (spec 22.9.1): `:app`'s `SafTreeRelations` asks
 * `DocumentsContract.isChildDocument`, and `findDocumentPath` where the provider offers it. Null when the provider cannot
 * answer.
 */
interface TreeRelations {
    suspend fun contains(parent: FolderTree, child: FolderTree): Boolean?
}

/**
 * The one rule of whether two folders overlap (spec 22.9.1; plan 8D): never by their addresses' text, but by the
 * provider's identity and ancestry: another provider is unknown; the same root document is the same folder; one holding
 * the other in either direction is an overlap; only two answers of "no" are disjoint. Unknown counts as an overlap
 * wherever the answer protects the owner's folder: the check fails closed.
 */
object Disjointness {
    suspend fun of(a: FolderTree, b: FolderTree, relations: TreeRelations): Relation {
        if (a.authority != b.authority) return Relation.UNKNOWN
        if (a.root == b.root) return Relation.SAME
        val down = relations.contains(a, b)
        val up = relations.contains(b, a)
        return when {
            down == true || up == true -> Relation.OVERLAP
            down == false && up == false -> Relation.DISJOINT
            else -> Relation.UNKNOWN
        }
    }
}

/**
 * The external storage provider's document ids, as a provider-specific contract (spike S11, spec 19.1; plan 8D, review
 * rounds 3 and 4): `<volume>:<path below the volume>`, where the volume is `primary` or a removable volume's `XXXX-XXXX`
 * id and the path is a canonical relative path (no empty, `.` or `..` segment, no leading or trailing slash). The
 * provider derives such an id from the folder's place (AOSP's `ExternalStorageProvider.getDocIdForFileMaybeCreate`), so
 * one folder holds another exactly when the other's id is on the same volume and its path continues this one's by whole
 * segments. `:app`'s `SafTreeRelations` falls back to it only when the provider does not answer its queries (a folder
 * without a grant, or one that is gone), and the debug builds' shell deletions use it; spike S11 checks it on
 * kestrel-api37 for both cases (Task 1's question 5). Any other provider, and any id that is not in this canonical form,
 * is unknown (null), so the disjointness check fails closed.
 */
object ExternalStorageIds {
    const val AUTHORITY = "com.android.externalstorage.documents"
    private const val PRIMARY = "primary"
    private val VOLUME = Regex("$PRIMARY|[0-9A-F]{4}-[0-9A-F]{4}")

    fun contains(parent: FolderTree, child: FolderTree): Boolean? {
        if (parent.authority != AUTHORITY || child.authority != AUTHORITY) return null
        val (parentVolume, parentPath) = canonical(parent.root) ?: return null
        val (childVolume, childPath) = canonical(child.root) ?: return null
        return parentVolume == childVolume && childPath != parentPath && (parentPath.isEmpty() || childPath.startsWith("$parentPath/"))
    }

    /** Whether [id] is a document id in the provider's canonical form; the one rule of a canonical path below a volume. */
    fun isCanonical(id: String): Boolean = canonical(id) != null

    /** The document id of [path] below the primary storage volume, `primary:<path>`: the one rule of that id. */
    fun primaryId(path: String): String = "$PRIMARY:$path"

    /**
     * The path below the primary storage volume that [tree] names, the reverse of [primaryId]; null for another provider,
     * another volume, or an id that is not canonical.
     */
    fun primaryPath(tree: FolderTree): String? {
        if (tree.authority != AUTHORITY) return null
        val (volume, path) = canonical(tree.root) ?: return null
        return path.takeIf { volume == PRIMARY }
    }

    // The id's volume and path, or null when it is not in the provider's canonical form.
    private fun canonical(id: String): Pair<String, String>? {
        val parts = id.split(':', limit = 2).takeIf { it.size == 2 } ?: return null
        val (volume, path) = parts
        if (!VOLUME.matches(volume)) return null
        if (path.isNotEmpty() && path.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
        return volume to path
    }
}
