package dev.kestrel.datatools.files

import java.io.File
import java.io.IOException

/**
 * Where the file tools work (D56): below [root], the phone's main shared storage, but not in Kestrel's own folder, which
 * [own] names by its paths, not in `Android/data` and `Android/obb`, and not in the media folder of an agent-free app
 * ([isAgentFree]). It is the one rule of every file tool, for a file's real place, after links and `..` are resolved. A
 * path is relative to [root], with `/` between its parts, and empty for [root] itself.
 */
class FilePlaces(root: File, own: Collection<String>, private val isAgentFree: (String?) -> Boolean) {
    private val root = root.canonicalFile
    private val own = (own + KESTREL).map(::parts)

    /** The real file at [path], which need not exist, or null when the place is closed. */
    fun file(path: String): File? {
        val real = try {
            File(root, path).canonicalFile
        } catch (e: IOException) {
            return null
        }
        return real.takeIf { inside(it) && !closed(path(it)) }
    }

    /** The path of [file], a real file below the root. */
    fun path(file: File): String = file.relativeTo(root).invariantSeparatorsPath

    fun closed(path: String): Boolean {
        val parts = parts(path)
        return own.any { parts.within(it) } || CLOSED.any { parts.within(it) } || (parts.within(MEDIA) && isAgentFree(parts.getOrNull(MEDIA.size)))
    }

    /** Whether the folder at [path] stays where it is: Android's own folders, and one that holds Kestrel's. */
    fun fixed(path: String): Boolean {
        val parts = parts(path)
        return own.any { it.within(parts) } || (parts.within(ANDROID) && parts.size <= MEDIA.size + 1)
    }

    private fun inside(file: File): Boolean = file.toPath().startsWith(root.toPath())

    private fun parts(path: String): List<String> = path.split('/').filter { it.isNotEmpty() }

    // The shared storage does not tell letter case apart.
    private fun List<String>.within(folder: List<String>): Boolean = size >= folder.size && folder.indices.all { this[it].equals(folder[it], ignoreCase = true) }

    override fun toString(): String = "FilePlaces"

    private companion object {
        /** Kestrel's folder where its picker proposes it (D37); the owner may have chosen another one besides. */
        const val KESTREL = "Documents/Kestrel"
        val ANDROID = listOf("Android")
        val MEDIA = ANDROID + "media"
        val CLOSED = listOf(ANDROID + "data", ANDROID + "obb")
    }
}
