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

    override fun forget() = Unit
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
