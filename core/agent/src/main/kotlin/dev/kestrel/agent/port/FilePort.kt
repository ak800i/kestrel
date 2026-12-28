package dev.kestrel.agent.port

/**
 * The file tools' side of the phone's main shared storage (D56). They work only while Android gives Kestrel All-files
 * access, which the owner can take back at any time, so each call asks [allowed] first.
 */
interface FilePort {
    /** Whether Android gives Kestrel All-files access now. */
    fun allowed(): Boolean

    companion object {
        /** What a call of a file tool gets without the access. */
        const val OFF = "All-files access is off; the owner can turn it on in Kestrel's settings under All files access."
    }
}

/** The file tools of a round that has none, such as the one that saves a routine. */
object NoFiles : FilePort {
    override fun allowed(): Boolean = false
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
