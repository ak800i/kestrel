package dev.kestrel.datatools.files

import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.FileItem
import dev.kestrel.agent.port.FileLookup
import dev.kestrel.agent.port.FileSort
import dev.kestrel.agent.port.FileType
import dev.kestrel.commands.text.ByteSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.TimeSource

/**
 * The files of one round (D56; spec 11.5): the numbers `f1`, `f2`, … that `list_files` gives, each of which keeps naming
 * its file for the round, and what the file tools do with them. [places] says anew at each call where they may work, and
 * [now] is the phone's time in its zone.
 */
class FileTool(
    private val places: suspend () -> FilePlaces,
    private val now: () -> ZonedDateTime,
    private val time: TimeSource = TimeSource.Monotonic,
) {
    private val numbers = LinkedHashMap<String, String>()

    /** `list_files`: page [page] of the folder [folder], a path or a number, or of what [name] finds in it and below it. */
    suspend fun list(folder: String?, name: String?, type: FileType?, sort: FileSort, page: Int): DataResult = withContext(Dispatchers.IO) {
        val places = places()
        val start = places.file(folder?.let(::pathOf).orEmpty()) ?: return@withContext DataResult.Failed(CLOSED)
        if (!start.exists()) return@withContext DataResult.Failed(NO_FOLDER)
        if (!start.isDirectory) return@withContext DataResult.Failed("that is a file and no folder")
        val listing = FileListing(places, name, type, time)
        val entries = try {
            listing.read(start, sort)
        } catch (e: IOException) {
            return@withContext DataResult.Failed(UNREADABLE)
        }
        val pages = entries.chunked(PAGE)
        if (page > maxOf(1, pages.size)) return@withContext DataResult.Failed(if (pages.size < 2) "the list has only 1 page" else "the list has only ${pages.size} pages")
        val lines = pages.getOrNull(page - 1).orEmpty().map { line(it, inFolder = name != null) }
        DataResult.Ok(lines, footer = footer(listing, entries.size, page, pages.size))
    }

    private fun line(entry: Entry, inFolder: Boolean): DataLine {
        val kind = if (entry.isFolder) "folder" else FileKind.of(entry.name).word
        val size = ByteSize.text(entry.size).takeUnless { entry.isFolder }
        val folder = DataField("in", entry.folder.ifEmpty { "/" }).takeIf { inFolder }
        return DataLine(
            listOfNotNull(number(entry.path), kind, changed(entry.modified), size).joinToString(" · "),
            listOfNotNull(DataField("name", entry.name), folder),
        )
    }

    private fun footer(listing: FileListing, count: Int, page: Int, pages: Int): String? = listOfNotNull(
        "Page $page of $pages, $count entries in all${if (page < pages) "; page ${page + 1} goes on" else ""}.".takeIf { pages > 1 },
        "Kestrel left out ${if (listing.leftOut == 1) "1 entry that is" else "${listing.leftOut} entries that are"} hidden or closed to its file tools.".takeIf { listing.leftOut > 0 },
        "The list is not complete: Kestrel stopped after ${FileListing.LIMIT.inWholeSeconds} s or ${"%,d".format(Locale.ROOT, FileListing.MAX_ENTRIES)} entries. Look in a folder further down.".takeIf { listing.stopped },
    ).joinToString(" ").ifEmpty { null }

    // When a file changed, as the owner would say it: "today 14:02".
    private fun changed(millis: Long): String {
        val now = now()
        val at = Instant.ofEpochMilli(millis).atZone(now.zone)
        val day = when (at.toLocalDate()) {
            now.toLocalDate() -> "today"
            now.toLocalDate().minusDays(1) -> "yesterday"
            else -> DateTimeFormatter.ISO_LOCAL_DATE.format(at.toLocalDate())
        }
        return "changed $day ${TIME.format(at)}"
    }

    private fun number(path: String): String = numbers.getOrPut(path) { "f${numbers.size + 1}" }

    // A folder that the model names: by its number, or by a path, which it may also write from the phone's root.
    private fun pathOf(folder: String): String {
        val text = folder.trim()
        numbers.entries.firstOrNull { it.value == text }?.let { return it.key }
        return ROOTS.firstOrNull { text == it || text.startsWith("$it/") }?.let(text::removePrefix) ?: text
    }

    /** The file or folder that [number] names, as it is now. */
    suspend fun find(number: String): FileLookup = withContext(Dispatchers.IO) {
        val path = numbers.entries.firstOrNull { it.value == number }?.key ?: return@withContext FileLookup.Failed("list_files gave no $number in this task")
        val file = places().file(path) ?: return@withContext FileLookup.Failed(CLOSED)
        if (!file.exists()) return@withContext FileLookup.Failed("$number is no longer there; list the folder again")
        FileLookup.Found(FileItem(number, path, file.isDirectory, if (file.isDirectory) 0 else file.length(), file.lastModified()))
    }

    /** `read_file`: the start of the file's text, whole and not redacted, which the agent redacts and pages. */
    suspend fun read(item: FileItem): DataResult = withContext(Dispatchers.IO) {
        if (item.isFolder) return@withContext DataResult.Failed(IS_FOLDER)
        val file = places().file(item.path) ?: return@withContext DataResult.Failed(CLOSED)
        val named = listOf(DataField("name", item.name))
        try {
            when (val text = FileText.of(file)) {
                is FileText.Plain -> DataResult.Text(DataLine(item.number, named), text.text, cut = text.cut, note = GUESSED.takeIf { text.guessed })
                FileText.Empty -> DataResult.Ok(listOf(DataLine("${item.number} is empty", named)))
                FileText.PrivateKey -> DataResult.Failed("the file holds a private key, which Kestrel gives to no AI provider")
                FileText.Binary -> DataResult.Failed(
                    "${item.number} is ${FileKind.of(item.name).one} (${ByteSize.text(item.size)}); read_file reads only plain text. Open it with ${if (isApk(item)) "install_apk" else "open_file and read the screen"}",
                )
            }
        } catch (e: IOException) {
            DataResult.Failed("Android does not let Kestrel read this file")
        }
    }

    private fun isApk(item: FileItem) = !item.isFolder && FileKind.of(item.name) == FileKind.APK

    /** Drops every number of the round. */
    fun forget() = numbers.clear()

    override fun toString(): String = "FileTool(files=${numbers.size})"

    companion object {
        const val PAGE = 50
        const val CLOSED = "Kestrel's file tools don't work in this folder"
        const val NO_FOLDER = "there is no such folder; list_files without folder names the ones at the top"
        const val IS_FOLDER = "that is a folder; list it with list_files"
        const val GUESSED = "Kestrel guessed the text's encoding."
        const val UNREADABLE = "Android does not let Kestrel read this folder"

        // The names of the shared storage from the phone's root, which a path can start with.
        private val ROOTS = listOf("/storage/emulated/0", "/sdcard")
        private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    }
}
