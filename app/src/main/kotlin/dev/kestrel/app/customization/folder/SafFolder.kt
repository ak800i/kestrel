package dev.kestrel.app.customization.folder

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import dev.kestrel.customization.folder.Created
import dev.kestrel.customization.folder.DocumentBytes
import dev.kestrel.customization.folder.FolderEntry
import dev.kestrel.customization.folder.FolderFailure
import dev.kestrel.customization.folder.FolderFlags
import dev.kestrel.customization.folder.FolderPort
import dev.kestrel.customization.folder.FolderTree
import dev.kestrel.customization.folder.Probe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * A picked folder through Android's documents provider (main spec 22.10; plan 8D): `DocumentsContract`'s child queries,
 * streamed reads, `createDocument` and a write into the document that it made, and the probe. It keeps the port's rule:
 * it writes only into a document that it made in this object, once, and deletes only its own probe. Each call runs on
 * the IO dispatcher; a read checks for cancellation between its chunks. A failure of the root's query or of a listing is
 * the folder's state (spec 22.4.2): a `SecurityException` is Revoked; a root that the provider does not find (a
 * `FileNotFoundException`, an `IllegalArgumentException`, which the external storage provider throws for a path that it
 * cannot resolve, or no row, which spike S11 recorded for a moved folder) is Missing; any other failure is Unavailable.
 * A read's failure is that one file's.
 */
internal class SafFolder(private val resolver: ContentResolver, private val tree: FolderTree) : FolderPort {
    private val treeUri = Uri.parse(tree.uri)
    private val made = ConcurrentHashMap.newKeySet<String>()
    private val written = ConcurrentHashMap.newKeySet<String>()
    private val probes = ConcurrentHashMap.newKeySet<String>()

    override suspend fun flags(): FolderFlags = folderCall {
        query(document(tree.root), arrayOf(Document.COLUMN_FLAGS)) { cursor ->
            if (!cursor.moveToFirst()) throw FolderFailure.Missing()
            FolderFlags(canCreate = cursor.getInt(0) and Document.FLAG_DIR_SUPPORTS_CREATE != 0)
        }
    }

    override suspend fun children(folderId: String?): List<FolderEntry> = folderCall {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, folderId ?: tree.root)
        query(children, COLUMNS) { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        FolderEntry(
                            id = cursor.getString(0),
                            name = cursor.getString(1).orEmpty(),
                            directory = cursor.getString(2) == Document.MIME_TYPE_DIR,
                            size = if (cursor.isNull(3)) null else cursor.getLong(3),
                            modifiedMillis = if (cursor.isNull(4)) null else cursor.getLong(4),
                        ),
                    )
                }
            }
        }
    }

    override suspend fun read(id: String, limit: Int): DocumentBytes = withContext(Dispatchers.IO) {
        val input = try {
            resolver.openInputStream(document(id)) ?: throw IOException("The provider gave no stream")
        } catch (e: SecurityException) {
            throw FolderFailure.Revoked(e)
        } catch (e: RuntimeException) {
            throw IOException("The provider refused the read", e)
        }
        input.use {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(CHUNK)
            while (out.size() <= limit) {
                coroutineContext.ensureActive()
                val n = it.read(buffer, 0, minOf(buffer.size, limit + 1 - out.size()))
                if (n < 0) return@withContext DocumentBytes.Whole(out.toByteArray())
                out.write(buffer, 0, n)
            }
            DocumentBytes.TooLarge
        }
    }

    override suspend fun create(path: String, mime: String): Created = documentCall {
        val segments = path.split('/')
        var parent = tree.root
        for (name in segments.dropLast(1)) parent = childFolder(parent, name) ?: newDocument(parent, Document.MIME_TYPE_DIR, name)
        val id = newDocument(parent, mime, segments.last())
        made += id
        Created(id, (segments.dropLast(1) + displayName(id)).joinToString("/"))
    }

    override suspend fun write(created: Created, bytes: ByteArray) = withContext(Dispatchers.IO) {
        check(created.id in made) { "Only a document that this folder made is written" }
        check(written.add(created.id)) { "A new document is written once" }
        try {
            val output = resolver.openOutputStream(document(created.id), "w") ?: throw IOException("The provider gave no stream")
            output.use { it.write(bytes) }
        } catch (e: SecurityException) {
            throw FolderFailure.Revoked(e)
        } catch (e: RuntimeException) {
            throw IOException("The provider refused the write", e)
        }
    }

    override suspend fun createProbe(bytes: ByteArray): Probe {
        val name = ".kestrel-probe-" + ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) } + ".tmp"
        val created = create(name, "application/octet-stream")
        write(created, bytes)
        probes += created.id
        return Probe(created.id, bytes)
    }

    override suspend fun deleteProbe(probe: Probe): Boolean = withContext(Dispatchers.IO) {
        check(probe.id in probes) { "Only a probe that this folder made is deleted" }
        try {
            DocumentsContract.deleteDocument(resolver, document(probe.id))
        } catch (e: Exception) {
            false
        }
    }

    private fun document(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)

    private fun childFolder(parent: String, name: String): String? =
        query(DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parent), COLUMNS) { cursor ->
            generateSequence { if (cursor.moveToNext()) cursor else null }
                .firstOrNull { it.getString(1) == name && it.getString(2) == Document.MIME_TYPE_DIR }?.getString(0)
        }

    private fun newDocument(parent: String, mime: String, name: String): String {
        val uri = DocumentsContract.createDocument(resolver, document(parent), mime, name) ?: throw IOException("The provider made no document")
        return DocumentsContract.getDocumentId(uri)
    }

    private fun displayName(id: String): String =
        query(document(id), arrayOf(Document.COLUMN_DISPLAY_NAME)) { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else throw IOException("No name") }

    private fun <T> query(uri: Uri, columns: Array<String>, read: (Cursor) -> T): T =
        (resolver.query(uri, columns, null, null, null) ?: throw FolderFailure.Missing()).use(read)

    // The folder's own calls: their failures are the folder's states (spec 22.4.2). The exception classes of a moved
    // folder's query are those that spike S11 recorded in spec 19.1.
    private suspend fun <T> folderCall(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: FolderFailure) {
            throw e
        } catch (e: SecurityException) {
            throw FolderFailure.Revoked(e)
        } catch (e: FileNotFoundException) {
            throw FolderFailure.Missing(e)
        } catch (e: IllegalArgumentException) {
            throw FolderFailure.Missing(e)
        } catch (e: IOException) {
            throw FolderFailure.Unavailable(e)
        } catch (e: RuntimeException) {
            throw FolderFailure.Unavailable(e)
        }
    }

    // A call about one document, a create: a lost grant is the folder's, any other failure only that document's.
    private suspend fun <T> documentCall(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: FolderFailure) {
            throw e
        } catch (e: SecurityException) {
            throw FolderFailure.Revoked(e)
        } catch (e: IOException) {
            throw e
        } catch (e: RuntimeException) {
            throw IOException("The provider refused the document", e)
        }
    }

    override fun toString(): String = "SafFolder"

    private companion object {
        const val CHUNK = 8 * 1024
        val COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        val random = SecureRandom()
    }
}
