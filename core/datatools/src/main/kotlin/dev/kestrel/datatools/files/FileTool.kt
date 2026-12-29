package dev.kestrel.datatools.files

import dev.kestrel.agent.port.Apk
import dev.kestrel.agent.port.ApkLookup
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.FileItem
import dev.kestrel.agent.port.FileLookup
import dev.kestrel.agent.port.FileSort
import dev.kestrel.agent.port.FileType
import dev.kestrel.agent.port.InstalledApp
import dev.kestrel.commands.text.ByteSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.TimeSource

/**
 * The files of one round (D56; spec 11.5): the numbers `f1`, `f2`, … that `list_files` gives, each of which names the
 * file that was listed for the round, and what the file tools do with them. [places] says anew at each call where they may
 * work, [now] is the phone's time in its zone, [offer] gives another app a file, [apks] reads APKs, and [mayOpenInstaller] says whether Android lets Kestrel open the installer.
 */
class FileTool(
    private val places: suspend () -> FilePlaces,
    private val now: () -> ZonedDateTime,
    private val offer: FileOffer,
    private val apks: ApkReader,
    private val mayOpenInstaller: () -> Boolean,
    private val time: TimeSource = TimeSource.Monotonic,
) {
    /** What [number] names: the [entry] as the newest listing showed it. */
    private class Listed(val number: String, val entry: Entry)

    // What each number names, by its path; a number is never given twice.
    private val numbers = LinkedHashMap<String, Listed>()
    private var given = 0

    /** `list_files`: page [page] of the folder [folder], a path or a number, or of what [name] finds in it and below it. */
    suspend fun list(folder: String?, name: String?, type: FileType?, sort: FileSort, page: Int): DataResult = withContext(Dispatchers.IO) {
        val places = places()
        if (replaced(folder, places)) return@withContext DataResult.Failed(CHANGED)
        val start = places.file(folder?.let { pathOf(it, places) }.orEmpty()) ?: return@withContext DataResult.Failed(CLOSED)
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
        val shown = pages.getOrNull(page - 1).orEmpty()
        val downloads = (listOf(places.path(start)) + shown.map { it.path }).any { it.substringBefore('/') == DOWNLOAD }
        DataResult.Ok(shown.map { line(it, inFolder = name != null) }, footer = footer(listing, entries.size, page, pages.size, downloads))
    }

    private fun line(entry: Entry, inFolder: Boolean): DataLine {
        val kind = if (entry.isFolder) "folder" else FileKind.of(entry.name).word
        val size = ByteSize.text(entry.size).takeUnless { entry.isFolder }
        val folder = DataField("in", entry.folder.ifEmpty { "/" }).takeIf { inFolder }
        return DataLine(
            listOfNotNull(number(entry), kind, changed(entry.modified), size).joinToString(" · "),
            listOfNotNull(DataField("name", entry.name), folder),
        )
    }

    private fun footer(listing: FileListing, count: Int, page: Int, pages: Int, downloads: Boolean): String? = listOfNotNull(
        // Without it, the completion audit took this folder for another one than the owner's "Downloads".
        "\"$DOWNLOAD\" is the phone's Downloads folder.".takeIf { downloads },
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

    // A path keeps its number, which from now on names what this listing shows there.
    private fun number(entry: Entry): String = (numbers[entry.path]?.number ?: "f${++given}").also { numbers[entry.path] = Listed(it, entry) }

    private fun listed(number: String): Map.Entry<String, Listed>? = numbers.entries.firstOrNull { it.value.number == number }

    private fun entryAt(path: String, places: FilePlaces): Entry? = try {
        places.file(path)?.let { Entry.of(path, it.toPath()) }
    } catch (e: IOException) {
        null
    }

    // Whether [folder] is a number, and another file or folder took the place of the one that it names.
    private fun replaced(folder: String?, places: FilePlaces): Boolean {
        val (path, listed) = folder?.let { listed(it.trim()) } ?: return false
        return entryAt(path, places)?.isStill(listed.entry) == false
    }

    // A folder that the model names: by its number, or by a path, which it may also write from the phone's root, and with the
    // name "Downloads" that people give Android's folder Download.
    private fun pathOf(folder: String, places: FilePlaces): String {
        val text = folder.trim()
        listed(text)?.let { return it.key }
        val path = (ROOTS.firstOrNull { text == it || text.startsWith("$it/") }?.let(text::removePrefix) ?: text).removePrefix("/")
        val top = path.substringBefore('/')
        return if (top.equals(DOWNLOADS, ignoreCase = true) && places.file(top)?.exists() != true) DOWNLOAD + path.removePrefix(top) else path
    }

    /**
     * The file or folder that [number] names, while it is still the one that was listed: a download or a sync may have put
     * another file in its place, or may still be writing it.
     */
    suspend fun find(number: String): FileLookup = withContext(Dispatchers.IO) {
        val (path, listed) = listed(number) ?: return@withContext FileLookup.Failed("list_files gave no $number in this task")
        val places = places()
        if (places.file(path) == null) return@withContext FileLookup.Failed(CLOSED)
        val entry = entryAt(path, places) ?: return@withContext FileLookup.Failed("$number is no longer there; list the folder again")
        if (!entry.isStill(listed.entry)) return@withContext FileLookup.Failed(CHANGED)
        FileLookup.Found(FileItem(number, path, entry.isFolder, entry.size, entry.modified))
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

    /** Where [item] would go: into [folder], a path or a number, or where it is, and as [name], or with its own name. */
    suspend fun target(item: FileItem, folder: String?, name: String?): FileLookup = withContext(Dispatchers.IO) {
        val places = places()
        if (replaced(folder, places)) return@withContext FileLookup.Failed(CHANGED)
        val into = places.file(folder?.let { pathOf(it, places) } ?: item.folder) ?: return@withContext FileLookup.Failed(CLOSED)
        val newName = name?.trim() ?: item.name
        when {
            item.isFolder && places.fixed(item.path) -> FileLookup.Failed("this folder stays where it is: Android's or Kestrel's own files are in it")
            !into.exists() -> FileLookup.Failed(NO_FOLDER)
            !into.isDirectory -> FileLookup.Failed("the place to move to is a file and no folder")
            !isName(newName) -> FileLookup.Failed("that is no name for a file")
            else -> {
                val target = item.copy(path = listOf(places.path(into), newName).filter { it.isNotEmpty() }.joinToString("/"))
                refusal(item, target, places)?.let { FileLookup.Failed(it) } ?: FileLookup.Found(target)
            }
        }
    }

    private fun isName(name: String) = name.isNotEmpty() && name != "." && name != ".." && name.none { it == '/' || it.isISOControl() } && name.toByteArray().size <= NAME_BYTES

    // Why [item] cannot become [target], or null.
    private fun refusal(item: FileItem, target: FileItem, places: FilePlaces): String? {
        val file = places.file(target.path) ?: return CLOSED
        val from = places.file(item.path) ?: return CLOSED
        return when {
            target.path == item.path -> "it is already there under that name"
            item.isFolder && file != from && file.startsWith(from) -> "a folder cannot go into itself"
            file.exists() && !isRecased(from, file) -> TAKEN
            else -> null
        }
    }

    // Whether [to] is [from] itself under a name that differs only in its letters' case, which the phone's storage does not tell apart.
    private fun isRecased(from: File, to: File): Boolean = from.path.equals(to.path, ignoreCase = true) && to.exists() && Files.isSameFile(from.toPath(), to.toPath())

    suspend fun move(item: FileItem, target: FileItem): DataResult = unchanged(item) { file, places ->
        refusal(item, target, places)?.let { return@unchanged DataResult.Failed("$it; nothing was moved") }
        val to = checkNotNull(places.file(target.path))
        try {
            // Files.move never replaces a file that took the name since the check, and does nothing when only letters' case changes.
            if (!isRecased(file, to)) {
                Files.move(file.toPath(), to.toPath())
            } else if (!file.renameTo(File(to.parentFile, target.name))) {
                return@unchanged DataResult.Failed(NOT_DONE)
            }
        } catch (e: FileAlreadyExistsException) {
            return@unchanged DataResult.Failed("$TAKEN; nothing was moved")
        }
        // The numbers go on naming the moved files.
        for ((path, listed) in numbers.toMap()) {
            if (path == item.path || path.startsWith("${item.path}/")) {
                numbers -= path
                numbers[target.path + path.removePrefix(item.path)] = listed
            }
        }
        // Android copies a file that goes to another file system, which gives it a new key there.
        entryAt(target.path, places)?.let { numbers[target.path] = Listed(item.number, it) }
        DataResult.Ok(listOf(DataLine("moved ${item.number}", listOf(DataField("name", target.name), DataField("in", target.folder.ifEmpty { "/" })))))
    }

    /** Why [item] cannot be deleted, or null: only a file or an empty folder can. */
    suspend fun undeletable(item: FileItem): String? = withContext(Dispatchers.IO) {
        val file = places().file(item.path)
        when {
            file == null -> CLOSED
            item.isFolder && file.list()?.isEmpty() != true -> FULL
            else -> null
        }
    }

    suspend fun delete(item: FileItem): DataResult = unchanged(item) { file, _ ->
        try {
            Files.delete(file.toPath())
        } catch (e: DirectoryNotEmptyException) {
            return@unchanged DataResult.Failed(FULL)
        }
        numbers -= item.path
        DataResult.Ok(listOf(DataLine("deleted ${item.number}", listOf(DataField("name", item.name)))))
    }

    // Runs [change] on the file of [item] when it is still as the owner agreed to it.
    private suspend fun unchanged(item: FileItem, change: (File, FilePlaces) -> DataResult): DataResult {
        if ((find(item.number) as? FileLookup.Found)?.item != item) return DataResult.Failed("${item.number} changed or went meanwhile; nothing was done. List the folder again")
        return withContext(Dispatchers.IO) {
            val places = places()
            try {
                places.file(item.path)?.let { change(it, places) } ?: DataResult.Failed(CLOSED)
            } catch (e: IOException) {
                DataResult.Failed(NOT_DONE)
            }
        }
    }

    /** `open_file`: the intent that shows the file in an app. */
    suspend fun open(item: FileItem): DataResult = withContext(Dispatchers.IO) {
        val file = places().file(item.path)
        when {
            file == null -> DataResult.Failed(CLOSED)
            item.isFolder -> DataResult.Failed(IS_FOLDER)
            isApk(item) -> DataResult.Failed("${item.number} is an APK; use install_apk")
            else -> DataResult.Opens(offer.view(file), "Kestrel opened the file.")
        }
    }

    /**
     * What `install_apk` needs of [item]. Kestrel looks first whether it may open the installer at all, because Android would
     * otherwise show a question of its own.
     */
    suspend fun apk(item: FileItem): ApkLookup = withContext(Dispatchers.IO) {
        val file = places().file(item.path)
        when {
            !mayOpenInstaller() -> ApkLookup.Failed(NO_INSTALLER)
            file == null -> ApkLookup.Failed(CLOSED)
            else -> apks.read(file)?.takeIf { isApk(item) }?.let { apk ->
                ApkLookup.Found(Apk(apk.app, apk.packageName, apk.version, apk.code, apks.installed(apk.packageName), offer.view(file)))
            } ?: ApkLookup.Failed("${item.number} is no file that Kestrel can read as an APK, such as a split package or a damaged file")
        }
    }

    suspend fun installed(packageName: String): InstalledApp? = withContext(Dispatchers.IO) { apks.installed(packageName) }

    private fun isApk(item: FileItem) = !item.isFolder && FileKind.of(item.name) == FileKind.APK

    /** Drops every number of the round. */
    fun forget() = numbers.clear()

    override fun toString(): String = "FileTool(files=${numbers.size})"

    companion object {
        const val PAGE = 50
        const val CHANGED = "This file changed since it was listed. List the folder again."
        const val CLOSED = "Kestrel's file tools don't work in this folder"
        const val NO_FOLDER = "there is no such folder; list_files without folder names the ones at the top"
        const val TAKEN = "there is already a file or a folder with that name"
        const val FULL = "the folder is not empty, also when it holds only hidden files; Kestrel deletes only an empty one"
        private const val NOT_DONE = "Android did not let Kestrel do this; nothing was done"
        private const val NAME_BYTES = 255
        const val NO_INSTALLER = "Kestrel may not open Android's installer; the owner can allow it in Kestrel's settings under All files access"
        const val IS_FOLDER = "that is a folder; list it with list_files"
        const val GUESSED = "Kestrel guessed the text's encoding."
        const val UNREADABLE = "Android does not let Kestrel read this folder"

        // The names of the shared storage from the phone's root, which a path can start with.
        private val ROOTS = listOf("/storage/emulated/0", "/sdcard")
        private const val DOWNLOAD = "Download"
        private const val DOWNLOADS = "Downloads"
        private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    }
}
