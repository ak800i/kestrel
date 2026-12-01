package dev.kestrel.app.customization.transfer

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.transfer.ImportChecks
import dev.kestrel.customization.transfer.ImportEntry
import dev.kestrel.customization.transfer.ImportProblem
import dev.kestrel.customization.transfer.ImportRead
import dev.kestrel.customization.transfer.ZipImport
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** A file or a folder of a picked tree. */
internal interface PickedNode {
    val name: String
    val folder: Boolean

    fun children(): List<PickedNode>

    fun open(): InputStream
}

/** A picked folder's files, by their paths below it, and whether the listing stopped at its cap. */
internal class PickedTree(val entries: List<ImportEntry>, val cut: Boolean) {
    override fun toString(): String = "PickedTree(entries=${entries.size}, cut=$cut)"
}

/**
 * Reads what the owner picked for an import (spec 22.3.6 and 22.3.8; plan 8C), within the activity that holds the pick's
 * transient grant: a zip, read into memory to [ZipImport.ZIP_LIMIT] bytes plus one, so that a provider whose file can
 * only be streamed works too; or a folder, walked by name to one level below [Layout.DEPTH], never into a hidden folder,
 * and at most [MAX_LISTED] files, whose files [ImportChecks] then reads one by one. It takes no persistable grant.
 */
internal object PickReader {
    const val MAX_LISTED = 1_000
    private const val NAME_LIMIT = 64

    fun zip(resolver: ContentResolver, uri: Uri): ImportRead {
        val bytes = try {
            val input = resolver.openInputStream(uri) ?: return ImportRead(emptyList(), emptyList(), ImportProblem.NOT_A_ZIP)
            input.use { bounded(it, ZipImport.ZIP_LIMIT) } ?: return ImportRead(emptyList(), emptyList(), ImportProblem.TOO_LARGE)
        } catch (e: IOException) {
            return ImportRead(emptyList(), emptyList(), ImportProblem.NOT_A_ZIP)
        } catch (e: SecurityException) {
            return ImportRead(emptyList(), emptyList(), ImportProblem.NOT_A_ZIP)
        }
        return ZipImport.read(SeekableInMemoryByteChannel(bytes))
    }

    fun folder(resolver: ContentResolver, tree: Uri): Pair<ImportRead, Boolean> {
        val walked = walk(DocumentNode(resolver, tree, DocumentsContract.getTreeDocumentId(tree), "", folder = true))
        return ImportChecks.read(walked.entries) to walked.cut
    }

    /** [root]'s files by path, its children in the order of their names. */
    fun walk(root: PickedNode, cap: Int = MAX_LISTED): PickedTree {
        val entries = mutableListOf<ImportEntry>()
        var cut = false
        fun visit(node: PickedNode, prefix: String, depth: Int) {
            for (child in node.children().sortedBy { it.name }) {
                if (entries.size == cap) {
                    cut = true
                    return
                }
                val path = prefix + child.name
                when {
                    !child.folder -> entries += ImportEntry(path, open = child::open)
                    depth <= Layout.DEPTH && !child.name.startsWith(".") -> visit(child, "$path/", depth + 1)
                }
            }
        }
        visit(root, "", 0)
        return PickedTree(entries, cut)
    }

    /** The pick's name for its group on the screen, from its provider's display name. */
    fun name(resolver: ContentResolver, uri: Uri, tree: Boolean): String {
        val document = if (tree) DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri)) else uri
        val raw = try {
            resolver.query(document, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (e: SecurityException) {
            null
        }
        return clean(raw)
    }

    fun clean(raw: String?): String = raw.orEmpty().filterNot { it.isISOControl() }.trim().take(NAME_LIMIT).ifEmpty { "an import" }

    /** [input]'s bytes when they are at most [limit], read to [limit] plus one byte; null when there are more. */
    fun bounded(input: InputStream, limit: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (out.size() <= limit) {
            val read = input.read(buffer, 0, minOf(buffer.size, limit + 1 - out.size()))
            if (read < 0) return out.toByteArray()
            out.write(buffer, 0, read)
        }
        return null
    }

    // A document of a picked tree, read through the documents provider with the pick's transient grant.
    private class DocumentNode(
        private val resolver: ContentResolver,
        private val tree: Uri,
        private val id: String,
        override val name: String,
        override val folder: Boolean,
    ) : PickedNode {
        override fun children(): List<PickedNode> {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
            return resolver.query(children, columns, null, null, null)?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val mime = cursor.getString(2)
                        add(DocumentNode(resolver, tree, cursor.getString(0), cursor.getString(1).orEmpty(), mime == DocumentsContract.Document.MIME_TYPE_DIR))
                    }
                }
            }.orEmpty()
        }

        override fun open(): InputStream =
            resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id)) ?: throw IOException("A picked file could not be opened")

        override fun toString(): String = "DocumentNode(folder=$folder)"
    }
}
