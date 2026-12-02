package dev.kestrel.app.debug

import android.content.ContentResolver
import dev.kestrel.app.customization.folder.SafFolder
import dev.kestrel.customization.folder.DocumentBytes
import dev.kestrel.customization.folder.FolderPaths
import dev.kestrel.customization.folder.FolderPort
import dev.kestrel.customization.folder.FolderTree
import java.io.IOException

/**
 * Every file of a folder with its bytes (plan 8D), in debug builds only: the canaries' scan of a session's folder reads
 * it. It reads each file within [LIMIT], by the folder's walk; [files] are the files that it read whole, and [unread]
 * counts those that it could not read whole (too large, or a read that failed), so that the scan never takes a file that
 * it did not read for one without a canary (the fix round after Task 11, M4). It prints and keeps nothing.
 */
internal class FolderListing(val files: List<Pair<String, ByteArray>>, val unread: Int) {
    override fun toString(): String = "FolderListing(files=${files.size}, unread=$unread)"

    companion object {
        const val LIMIT = 256 * 1024

        /** The folder's files through [port]; a listing that fails fails the whole listing. */
        suspend fun of(port: FolderPort): FolderListing {
            val files = mutableListOf<Pair<String, ByteArray>>()
            var unread = 0
            suspend fun walk(id: String?, prefix: String) {
                for (entry in port.children(id).sortedBy { it.name }) {
                    val path = prefix + entry.name
                    if (entry.directory) {
                        if (FolderPaths.unwalked(path) == null) walk(entry.id, "$path/")
                        continue
                    }
                    val bytes = try {
                        port.read(entry.id, LIMIT)
                    } catch (e: IOException) {
                        null
                    }
                    if (bytes is DocumentBytes.Whole) files += path to bytes.bytes else unread++
                }
            }
            walk(null, "")
            return FolderListing(files, unread)
        }

        /** The files of [tree] through the documents provider. */
        suspend fun read(resolver: ContentResolver, tree: FolderTree): FolderListing = of(SafFolder(resolver, tree))
    }
}
