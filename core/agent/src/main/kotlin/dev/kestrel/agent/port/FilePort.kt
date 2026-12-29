package dev.kestrel.agent.port

/**
 * The file tools' side of the phone's main shared storage (D56). They work only while Android gives Kestrel All-files
 * access, which the owner can take back at any time, so each call asks [allowed] first.
 */
interface FilePort {
    /** Whether Android gives Kestrel All-files access now. */
    fun allowed(): Boolean

    /**
     * `list_files`: page [page] of the entries of [folder], a path below the shared storage or a number, null for the whole
     * storage; with [name] also of all folders below it. Each entry gets a number for the round, such as `f1`.
     */
    suspend fun list(folder: String?, name: String?, type: FileType?, sort: FileSort, page: Int): DataResult

    /** The file or folder that [number] names, as it is now. */
    suspend fun find(number: String): FileLookup

    /** `read_file`: the text of [item], whole and not redacted ([DataResult.Text]). */
    suspend fun read(item: FileItem): DataResult

    /**
     * Where `move_file` would put [item]: in [folder], a path or a number, or where it is when null, and as [name], or with its
     * own name when null; or why it cannot go there.
     */
    suspend fun target(item: FileItem, folder: String?, name: String?): FileLookup

    /** Moves [item] to [target], both as the owner agreed to them; when either changed since, nothing happens. */
    suspend fun move(item: FileItem, target: FileItem): DataResult

    /** Why [item] cannot be deleted, or null. */
    suspend fun undeletable(item: FileItem): String?

    /** Deletes [item] for good, as the owner agreed to it; when it changed since, nothing happens. */
    suspend fun delete(item: FileItem): DataResult

    /** What opens [item] in an app that may read this one file ([DataResult.Opens]); an APK only the installer opens. */
    suspend fun open(item: FileItem): DataResult

    /** What the APK [item] says of itself, and what of its app is installed; or why Kestrel cannot open the installer for it. */
    suspend fun apk(item: FileItem): ApkLookup

    /** The installed app [packageName], or null when Android shows Kestrel none: it may hide one that has no icon. */
    suspend fun installed(packageName: String): InstalledApp?

    /** Drops the round's numbers. */
    fun forget()

    companion object {
        /** What a call of a file tool gets without the access. */
        const val OFF = "All-files access is off; the owner can turn it on in Kestrel's settings under All files access."
    }
}

/** The file tools of a round that has none, such as the one that saves a routine. */
object NoFiles : FilePort {
    override fun allowed(): Boolean = false

    override suspend fun list(folder: String?, name: String?, type: FileType?, sort: FileSort, page: Int): DataResult = DataResult.Failed(FilePort.OFF)

    override suspend fun find(number: String): FileLookup = FileLookup.Failed(FilePort.OFF)

    override suspend fun read(item: FileItem): DataResult = DataResult.Failed(FilePort.OFF)

    override suspend fun target(item: FileItem, folder: String?, name: String?): FileLookup = FileLookup.Failed(FilePort.OFF)

    override suspend fun move(item: FileItem, target: FileItem): DataResult = DataResult.Failed(FilePort.OFF)

    override suspend fun undeletable(item: FileItem): String = FilePort.OFF

    override suspend fun delete(item: FileItem): DataResult = DataResult.Failed(FilePort.OFF)

    override suspend fun open(item: FileItem): DataResult = DataResult.Failed(FilePort.OFF)

    override suspend fun apk(item: FileItem): ApkLookup = ApkLookup.Failed(FilePort.OFF)

    override suspend fun installed(packageName: String): InstalledApp? = null

    override fun forget() = Unit
}

/**
 * The file or folder that [number] names, as it was when Kestrel looked: its [path] below the shared storage, its [size] in
 * bytes and the time that it was [modified], in milliseconds. Its name is untrusted text.
 */
data class FileItem(val number: String, val path: String, val isFolder: Boolean, val size: Long, val modified: Long) {
    val name: String get() = path.substringAfterLast('/')

    /** The path of the folder that it is in, empty for the storage itself. */
    val folder: String get() = path.substringBeforeLast('/', "")

    /** Whether [other] is a file with the same content, as far as its size and its time tell. */
    fun sameContent(other: FileItem): Boolean = size == other.size && modified == other.modified

    override fun toString(): String = "FileItem(number=$number, path=${path.length} chars, folder=$isFolder)"
}

sealed interface FileLookup {
    data class Found(val item: FileItem) : FileLookup

    /** [reason] is one of Kestrel's sentences and holds no name. */
    data class Failed(val reason: String) : FileLookup
}

/** An installed app: its [version] as it names it, the version's [code], and when it was last [updated], in milliseconds. */
data class InstalledApp(val version: String, val code: Long, val updated: Long)

/**
 * An APK as its file describes it, all untrusted: the [app]'s name, its [packageName] and its [version] with the version's
 * [code]. [installed] is the app as it is on the phone now, and [installer] what opens the file in Android's installer.
 */
data class Apk(val app: String, val packageName: String, val version: String, val code: Long, val installed: InstalledApp?, val installer: IntentSpec) {
    override fun toString(): String = "Apk(app=${app.length} chars, installed=${installed != null})"
}

sealed interface ApkLookup {
    data class Found(val apk: Apk) : ApkLookup

    /** [reason] is one of Kestrel's fixed sentences. */
    data class Failed(val reason: String) : ApkLookup
}

/** What `list_files` narrows a folder's entries to, by its fixed words. */
enum class FileType(val wire: String) {
    FOLDERS("folders"),
    IMAGES("images"),
    VIDEOS("videos"),
    AUDIO("audio"),
    DOCUMENTS("documents"),
    APKS("apks"),
}

/** The order of a listing, by the fixed words of `list_files`. */
enum class FileSort(val wire: String) {
    NEWEST("newest"),
    NAME("name"),
    LARGEST("largest"),
}
