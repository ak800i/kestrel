package dev.kestrel.app.debug

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import dev.kestrel.customization.folder.FolderTree
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.security.MessageDigest

/**
 * Every file of a folder for the preservation proof (spec 22.9.1; plan 8D, review round 3, I5), apart from the scan's
 * rules: the walk goes into every folder, hidden or deep, and each file is read whole as a stream into SHA-256, with its
 * real size, however large; nothing is left out by a limit. [files] are `<path> <size> <sha-256>`, sorted; [complete] is
 * false when any listing or read failed, and such an inventory proves nothing.
 */
internal class FolderInventory(val files: List<String>, val complete: Boolean) {
    override fun toString(): String = "FolderInventory(files=${files.size}, complete=$complete)"

    /** A folder's documents as the inventory reads them: the provider through the documents contract, or a test's fake. */
    interface Port {
        class Entry(val id: String, val name: String, val directory: Boolean)

        suspend fun children(folderId: String): List<Entry>

        suspend fun open(id: String): InputStream
    }

    companion object {
        suspend fun of(port: Port, rootId: String): FolderInventory {
            val files = mutableListOf<String>()
            var complete = true
            suspend fun walk(id: String, prefix: String) {
                val children = try {
                    port.children(id)
                } catch (e: Exception) {
                    complete = false
                    return
                }
                for (entry in children.sortedBy { it.name }) {
                    val path = prefix + entry.name
                    if (entry.directory) {
                        walk(entry.id, "$path/")
                        continue
                    }
                    try {
                        port.open(entry.id).use { input ->
                            val digest = MessageDigest.getInstance("SHA-256")
                            val buffer = ByteArray(64 * 1024)
                            var size = 0L
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                digest.update(buffer, 0, read)
                                size += read
                            }
                            files += "$path $size ${digest.digest().joinToString("") { "%02x".format(it) }}"
                        }
                    } catch (e: Exception) {
                        complete = false
                    }
                }
            }
            walk(rootId, "")
            return FolderInventory(files.sorted(), complete)
        }

        /** The inventory of [tree] through the documents provider; incomplete when the provider refuses any part of it. */
        suspend fun read(resolver: ContentResolver, tree: FolderTree): FolderInventory = withContext(Dispatchers.IO) {
            val treeUri = Uri.parse(tree.uri)
            of(
                object : Port {
                    override suspend fun children(folderId: String): List<Port.Entry> =
                        resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, folderId), arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null, null, null)!!
                            .use { cursor -> generateSequence { if (cursor.moveToNext()) Port.Entry(cursor.getString(0), cursor.getString(1), cursor.getString(2) == Document.MIME_TYPE_DIR) else null }.toList() }

                    override suspend fun open(id: String): InputStream =
                        resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(treeUri, id))!!
                },
                tree.root,
            )
        }
    }
}
