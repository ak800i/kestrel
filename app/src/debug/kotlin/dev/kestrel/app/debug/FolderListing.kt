package dev.kestrel.app.debug

import android.content.ContentResolver
import dev.kestrel.app.customization.folder.SafFolder
import dev.kestrel.customization.folder.DocumentBytes
import dev.kestrel.customization.folder.FolderPaths
import dev.kestrel.customization.folder.FolderTree

/**
 * Every file of a folder with its bytes (plan 8D), in debug builds only: the canaries' scan of a session's folder reads
 * it. It reads each file within 256 KB, by the folder's walk; it prints and keeps nothing.
 */
internal object FolderListing {
    private const val LIMIT = 256 * 1024

    suspend fun files(resolver: ContentResolver, tree: FolderTree): List<Pair<String, ByteArray>> {
        val port = SafFolder(resolver, tree)
        val files = mutableListOf<Pair<String, ByteArray>>()
        suspend fun walk(id: String?, prefix: String) {
            for (entry in port.children(id).sortedBy { it.name }) {
                val path = prefix + entry.name
                if (entry.directory) {
                    if (FolderPaths.unwalked(path) == null) walk(entry.id, "$path/")
                } else {
                    val bytes = (port.read(entry.id, LIMIT) as? DocumentBytes.Whole)?.bytes ?: ByteArray(0)
                    files += path to bytes
                }
            }
        }
        walk(null, "")
        return files
    }
}
