package dev.kestrel.customization.testing

import dev.kestrel.customization.folder.Created
import dev.kestrel.customization.folder.DocumentBytes
import dev.kestrel.customization.folder.FolderEntry
import dev.kestrel.customization.folder.FolderFailure
import dev.kestrel.customization.folder.FolderFlags
import dev.kestrel.customization.folder.FolderPort
import dev.kestrel.customization.folder.Probe
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

/**
 * A document provider's folder in memory, for the JVM tests (plan 8D). The owner's side changes it as a file manager
 * would ([put], [delete], [move]); Kestrel's side is the [FolderPort], which keeps its rules: [create] gives a taken
 * name the provider's " (1)", [write] takes only this folder's new documents, once, and [deleteProbe] only its probes.
 * The seams make a test's race or failure happen at a known point:
 * - [metadata]: false makes every listing report no size and no time;
 * - [failure]: the failure of the root's query and every listing;
 * - [unreadable]: paths whose reads fail with an [IOException];
 * - [onRead]: runs before each read with its path, and may suspend, so that a test cancels a scan half-way;
 * - [onCreate]: runs after each create with its path, so that a test changes a file while Kestrel publishes beside it;
 * - [cutWrite]: a write that stores only the first half of its bytes, as a write that went wrong;
 * - [failWrite]: a write that fails with an [IOException] and stores nothing;
 * - [endAfterCreate]: a create that throws right after the document is made, as a process that ended there.
 * Each change of a file gives it the next time of a counter, so that a changed file has a new time.
 */
class MemoryFolder(var canCreate: Boolean = true) : FolderPort {
    private class Document(val id: String, var bytes: ByteArray, var time: Long)

    private val files = sortedMapOf<String, Document>()
    private val folders = sortedSetOf<String>()
    private val written = mutableSetOf<String>()
    private val made = mutableSetOf<String>()
    private val probes = mutableSetOf<String>()
    private var next = 0
    private var time = 0L

    var metadata = true
    var failure: FolderFailure? = null
    val unreadable = mutableSetOf<String>()
    var onRead: suspend (String) -> Unit = {}
    var onCreate: (String) -> Unit = {}
    var cutWrite = false
    var failWrite = false
    var endAfterCreate = false

    /** How many reads this folder answered. */
    var reads = 0
        private set

    fun put(path: String, text: String, keepTime: Boolean = false) = put(path, text.encodeToByteArray(), keepTime)

    /** Puts [bytes] at [path]; [keepTime] keeps an existing file's time, as a provider that keeps its size and time may. */
    fun put(path: String, bytes: ByteArray, keepTime: Boolean = false) {
        addFolders(path)
        val existing = files[path]
        if (existing == null) {
            files[path] = Document(newId(), bytes, ++time)
        } else {
            existing.bytes = bytes
            if (!keepTime) existing.time = ++time
        }
    }

    fun delete(path: String) {
        files.remove(path)
    }

    /** Moves the file at [from] over [to], as a file manager's "replace" does: the moved document keeps its id. */
    fun move(from: String, to: String) {
        val document = files.remove(from) ?: return
        addFolders(to)
        document.time = ++time
        files[to] = document
    }

    fun text(path: String): String? = files[path]?.bytes?.decodeToString()

    fun paths(): List<String> = files.keys.toList()

    fun idOf(path: String): String? = files[path]?.id

    override suspend fun flags(): FolderFlags {
        failure?.let { throw it }
        return FolderFlags(canCreate)
    }

    override suspend fun children(folderId: String?): List<FolderEntry> {
        failure?.let { throw it }
        val prefix = folderId?.removePrefix(FOLDER)?.let { "$it/" } ?: ""
        val names = (files.keys + folders).filter { it.startsWith(prefix) && it.length > prefix.length }
            .map { it.removePrefix(prefix).substringBefore('/') }.distinct()
        return names.map { name ->
            val path = prefix + name
            val document = files[path]
            if (document == null) {
                FolderEntry(FOLDER + path, name, directory = true, size = null, modifiedMillis = null)
            } else {
                FolderEntry(document.id, name, directory = false, size = document.bytes.size.toLong().takeIf { metadata }, modifiedMillis = document.time.takeIf { metadata })
            }
        }
    }

    override suspend fun read(id: String, limit: Int): DocumentBytes {
        onRead(pathOf(id) ?: throw IOException("No such document"))
        currentCoroutineContext().ensureActive()
        // The test may move or delete the document while the read waits, so it is found again by its id.
        val path = pathOf(id) ?: throw IOException("The document is gone")
        if (path in unreadable) throw IOException("The provider refused the read")
        reads++
        val bytes = files.getValue(path).bytes
        return if (bytes.size > limit) DocumentBytes.TooLarge else DocumentBytes.Whole(bytes.copyOf())
    }

    private fun pathOf(id: String): String? = files.entries.firstOrNull { it.value.id == id }?.key

    override suspend fun create(path: String, mime: String): Created {
        failure?.let { throw it }
        if (!canCreate) throw IOException("The folder does not support creating documents")
        val folder = path.substringBeforeLast('/', "")
        val name = path.substringAfterLast('/')
        var given = path
        var n = 1
        while (given in files) {
            val dot = name.lastIndexOf('.')
            val renamed = if (dot <= 0) "$name ($n)" else "${name.substring(0, dot)} ($n)${name.substring(dot)}"
            given = if (folder.isEmpty()) renamed else "$folder/$renamed"
            n++
        }
        addFolders(given)
        val document = Document(newId(), ByteArray(0), ++time)
        files[given] = document
        made += document.id
        onCreate(given)
        if (endAfterCreate) throw IllegalStateException("The process ended after the create")
        return Created(document.id, given)
    }

    override suspend fun write(created: Created, bytes: ByteArray) {
        check(created.id in made) { "Only a document that this folder made is written" }
        check(written.add(created.id)) { "A new document is written once" }
        val document = files.values.firstOrNull { it.id == created.id } ?: throw IOException("The document is gone")
        if (failWrite) throw IOException("The provider refused the write")
        document.bytes = if (cutWrite) bytes.copyOf(bytes.size / 2) else bytes.copyOf()
        document.time = ++time
    }

    override suspend fun createProbe(bytes: ByteArray): Probe {
        val created = create(".kestrel-probe-${next + 1}.tmp", "application/octet-stream")
        write(created, bytes)
        probes += created.id
        return Probe(created.id, bytes)
    }

    override suspend fun deleteProbe(probe: Probe): Boolean {
        check(probe.id in probes) { "Only a probe that this folder made is deleted" }
        return files.entries.removeIf { it.value.id == probe.id }
    }

    private fun addFolders(path: String) {
        val segments = path.split('/').dropLast(1)
        for (i in segments.indices) folders += segments.take(i + 1).joinToString("/")
    }

    private fun newId(): String = "doc-${++next}"

    override fun toString(): String = "MemoryFolder(files=${files.size})"

    private companion object {
        const val FOLDER = "folder:"
    }
}
