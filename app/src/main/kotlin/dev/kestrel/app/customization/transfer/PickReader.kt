package dev.kestrel.app.customization.transfer

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import dev.kestrel.commands.text.Normalizer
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

    /** This folder's children; an [IOException] when its provider cannot list it. */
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
 * only be streamed works too; or a folder, walked by name as deep as [ImportChecks.tooDeep] names a file as too deep,
 * never into a hidden folder, and at most [MAX_LISTED] files, whose files [ImportChecks] then reads one by one. It takes
 * no persistable grant. A provider that refuses or fails, by any exception, makes its pick [ImportProblem.UNREADABLE], or
 * the one file that it would not open unreadable, so that the screen says what happened.
 */
internal object PickReader {
    const val MAX_LISTED = 1_000
    private const val NAME_LIMIT = 64

    fun zip(resolver: ContentResolver, uri: Uri): ImportRead {
        val bytes = try {
            val input = resolver.openInputStream(uri) ?: return unreadable()
            input.use { bounded(it, ZipImport.ZIP_LIMIT) } ?: return ImportRead(emptyList(), emptyList(), ImportProblem.TOO_LARGE)
        } catch (e: IOException) {
            return unreadable()
        } catch (e: RuntimeException) {
            return unreadable()
        }
        return ZipImport.read(SeekableInMemoryByteChannel(bytes))
    }

    /** A picked folder's files as read, and whether its listing stopped at [MAX_LISTED]. */
    fun folder(resolver: ContentResolver, tree: Uri): Pair<ImportRead, Boolean> {
        val walked = try {
            walk(DocumentNode(resolver, tree, DocumentsContract.getTreeDocumentId(tree), "", folder = true))
        } catch (e: IOException) {
            return unreadable() to false
        } catch (e: RuntimeException) {
            return unreadable() to false
        }
        return ImportChecks.read(walked.entries) to walked.cut
    }

    /**
     * [root]'s files by path, its children in the order of their names. It lists a folder only while a file in it is at
     * most one level too deep by [ImportChecks.tooDeep], the import's one rule of depth, which counts from the pick and
     * so also inside a zipped folder's wrapper; so the import names every file one level too deep, and opens no deeper folder.
     */
    fun walk(root: PickedNode, cap: Int = MAX_LISTED): PickedTree {
        val entries = mutableListOf<ImportEntry>()
        var cut = false
        fun visit(node: PickedNode, prefix: String) {
            for (child in node.children().sortedBy { it.name }) {
                if (entries.size == cap) {
                    cut = true
                    return
                }
                val path = prefix + child.name
                when {
                    !child.folder -> entries += ImportEntry(path, open = child::open)
                    !Layout.hidden(child.name) && !ImportChecks.tooDeep(path) -> visit(child, "$path/")
                }
            }
        }
        visit(root, "")
        return PickedTree(entries, cut)
    }

    private fun unreadable() = ImportRead(emptyList(), emptyList(), ImportProblem.UNREADABLE)

    /** The pick's name for its group on the screen, from its provider's display name. */
    fun name(resolver: ContentResolver, uri: Uri, tree: Boolean): String {
        val document = if (tree) DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri)) else uri
        val raw = try {
            resolver.query(document, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (e: RuntimeException) {
            null
        }
        return clean(raw)
    }

    /**
     * The name that the review's group shows: without the characters that a model would not read ([Normalizer.visible]:
     * the bidirectional controls, the zero-width characters and the others), which could disguise which file it was, and
     * without control characters, at most [NAME_LIMIT] characters, never cutting a character in two.
     */
    fun clean(raw: String?): String {
        val shown = Normalizer.visible(raw.orEmpty()).filterNot { it.isISOControl() }.trim()
        val end = if (shown.length > NAME_LIMIT && shown[NAME_LIMIT - 1].isHighSurrogate()) NAME_LIMIT - 1 else NAME_LIMIT
        return shown.take(end).ifEmpty { "an import" }
    }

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
            val cursor = resolver.query(children, columns, null, null, null) ?: throw IOException("A picked folder could not be listed")
            return cursor.use {
                buildList {
                    while (cursor.moveToNext()) {
                        val mime = cursor.getString(2)
                        add(DocumentNode(resolver, tree, cursor.getString(0), cursor.getString(1).orEmpty(), mime == DocumentsContract.Document.MIME_TYPE_DIR))
                    }
                }
            }
        }

        // ImportChecks counts an IOException of one file as that file's being unreadable; a provider's refusal is one too.
        override fun open(): InputStream = try {
            resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id)) ?: throw IOException("A picked file could not be opened")
        } catch (e: RuntimeException) {
            throw IOException("A picked file could not be opened", e)
        }

        override fun toString(): String = "DocumentNode(folder=$folder)"
    }
}
