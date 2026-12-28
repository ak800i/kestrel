package dev.kestrel.datatools.files

import dev.kestrel.agent.port.FileSort
import dev.kestrel.agent.port.FileType
import dev.kestrel.commands.text.Normalizer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * An entry of a listing: a file or a folder at [path], with its size in bytes and the time that it changed, in milliseconds,
 * and the [key] by which the file system knows it, when it gives one.
 */
internal class Entry(val path: String, val isFolder: Boolean, val size: Long, val modified: Long, private val key: Any?) {
    val name: String get() = path.substringAfterLast('/')
    val folder: String get() = path.substringBeforeLast('/', "")

    /**
     * Whether [other], read at the same place, is still this entry and no file that took its place or went on growing. What
     * goes into a folder changes the folder's time, so a folder is told by its key alone.
     */
    fun isStill(other: Entry): Boolean = isFolder == other.isFolder && size == other.size && (isFolder || modified == other.modified) && key == other.key

    override fun toString(): String = "Entry(folder=$isFolder)"

    companion object {
        /** The entry at [file], whose path is [path], without following a link; an [IOException] when there is none. */
        fun of(path: String, file: Path): Entry = of(path, Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS))

        fun of(path: String, attributes: BasicFileAttributes): Entry =
            Entry(path, attributes.isDirectory, if (attributes.isDirectory) 0 else attributes.size(), attributes.lastModifiedTime().toMillis(), attributes.fileKey())
    }
}

/**
 * One reading of a folder for `list_files` (D56): its own entries, or with [name] every entry below it too, of the kind
 * [type]. It follows no link, passes over the closed [places] and leaves out hidden files, and counts what it left out. It
 * stops after [LIMIT] or [MAX_ENTRIES] entries ([stopped]), and with its caller.
 */
internal class FileListing(private val places: FilePlaces, name: String?, private val type: FileType?, private val time: TimeSource) {
    private val words = name?.let { Normalizer.words(it) }.orEmpty()
    private val searches = name != null
    private val wanted = name?.trim().orEmpty()
    private val found = mutableListOf<Entry>()
    private var seen = 0

    var leftOut = 0
        private set
    var stopped = false
        private set

    /** The entries of [folder] in the order [sort]; an [IOException] when Android does not let Kestrel read [folder] itself. */
    suspend fun read(folder: File, sort: FileSort): List<Entry> {
        val start = time.markNow()
        val folders = ArrayDeque(listOf(folder.toPath()))
        while (folders.isNotEmpty() && !stopped) {
            val next = folders.removeFirst()
            try {
                Files.newDirectoryStream(next).use { entries ->
                    for (entry in entries) {
                        currentCoroutineContext().ensureActive()
                        if (seen == MAX_ENTRIES || start.elapsedNow() >= LIMIT) {
                            stopped = true
                            break
                        }
                        seen++
                        if (add(entry) && searches) folders.addLast(entry)
                    }
                }
            } catch (e: IOException) {
                if (next == folder.toPath()) throw e
            } catch (e: DirectoryIteratorException) {
                if (next == folder.toPath()) throw e.cause ?: e
            }
        }
        return found.sortedWith(ORDERS.getValue(sort))
    }

    // Adds [entry] when it is wanted; whether it is an open folder.
    private fun add(entry: Path): Boolean {
        val attributes = try {
            Files.readAttributes(entry, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (e: IOException) {
            return false
        }
        val path = places.path(entry.toFile())
        val name = entry.fileName.toString()
        if (name.startsWith('.') || !(attributes.isRegularFile || attributes.isDirectory) || places.closed(path)) {
            leftOut++
            return false
        }
        val kind = if (attributes.isDirectory) FileType.FOLDERS else FileKind.of(name).type
        if ((type == null || kind == type) && matches(name)) found += Entry.of(path, attributes)
        return attributes.isDirectory
    }

    // Every word of the search is one of the name's, or a part of one; a search without a word, such as an emoji, is read as it is.
    private fun matches(name: String): Boolean {
        if (!searches) return true
        if (words.isEmpty()) return wanted in name
        val folded = Normalizer.normalize(name)
        return words.all { it in folded }
    }

    override fun toString(): String = "FileListing(seen=$seen, found=${found.size})"

    companion object {
        const val MAX_ENTRIES = 20_000
        val LIMIT = 5.seconds
        private val BY_NAME = compareBy(String.CASE_INSENSITIVE_ORDER, Entry::name).thenBy(Entry::path)
        private val ORDERS = mapOf(
            FileSort.NEWEST to compareByDescending(Entry::modified).then(BY_NAME),
            FileSort.NAME to BY_NAME,
            FileSort.LARGEST to compareByDescending(Entry::size).then(BY_NAME),
        )
    }
}
