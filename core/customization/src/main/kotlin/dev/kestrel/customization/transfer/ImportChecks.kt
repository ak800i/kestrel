package dev.kestrel.customization.transfer

import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.Limits
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.PathRefusal
import dev.kestrel.customization.store.StagedFile
import java.io.IOException
import java.io.InputStream

/** One file of a pick, a zip's entry or a picked folder's document: its path below the pick's root, and its bytes, streamed. */
class ImportEntry(val path: String, val link: Boolean, val open: () -> InputStream) {
    override fun toString(): String = "ImportEntry(path=${path.length} chars, link=$link)"
}

/** Why a file of a pick was left out (spec 22.3.6 and 22.3.8), which the import's last screen names. */
enum class LeftOutReason(val wire: String) {
    UNSAFE("unsafe"),
    LINK("link"),
    HIDDEN("hidden"),
    TOO_DEEP("too-deep"),
    NOT_INSTRUCTIONS("not-instructions"),
    OTHER_DOMAIN("other-domain"),
    TOO_LARGE("too-large"),
    TOO_MANY("too-many"),
    OVER_TOTAL("over-total"),
    UNREADABLE("unreadable"),
}

/** A file that the pick held and Kestrel left out, by its path in the pick. toString prints only the reason. */
data class LeftOut(val path: String, val reason: LeftOutReason) {
    override fun toString(): String = "LeftOut($reason)"
}

/** Why a whole pick was not read. */
enum class ImportProblem(val wire: String) {
    NOT_A_ZIP("not-a-zip"),
    TOO_LARGE("too-large"),
}

/** A pick as read: the files to stage, in their order, those left out, and why nothing was read when [problem] is set. */
class ImportRead(val files: List<StagedFile>, val leftOut: List<LeftOut>, val problem: ImportProblem? = null) {
    override fun toString(): String = "ImportRead(files=${files.size}, leftOut=${leftOut.size}, problem=$problem)"
}

/**
 * The one rule of a pick (spec 22.3.6 and 22.3.8; plan 8C), a zip's or a folder's: a path that could leave the pick
 * ([Layout.unsafe]) and a symbolic link are refused; a path more than [Layout.DEPTH] folders below the pick's root is
 * too deep; when every path lies in one folder that is no folder of the layout, as a zip of a whole folder does, the
 * layout is read below it; a path outside the layout is named, never opened; each file is read streamed and stops at
 * [Limits.FILE] plus one byte; the pick holds at most [Limits.IMPORT_FILES] files and [Limits.IMPORT_BYTES] in all, and
 * reading stops there.
 */
object ImportChecks {
    private val DOMAINS = setOf("instructions", "memory", "skills")

    fun read(entries: List<ImportEntry>): ImportRead {
        val root = commonRoot(entries.map { it.path })
        val files = mutableListOf<StagedFile>()
        val leftOut = mutableListOf<LeftOut>()
        // Every byte read counts, also of a file that is then too large, so that no pick inflates more than its limit.
        var read = 0L
        for (entry in entries) {
            val reason = refusal(entry, root)
            if (reason != null) {
                leftOut += LeftOut(entry.path, reason)
                continue
            }
            if (files.size >= Limits.IMPORT_FILES) {
                leftOut += LeftOut(entry.path, LeftOutReason.TOO_MANY)
                continue
            }
            if (read >= Limits.IMPORT_BYTES) {
                leftOut += LeftOut(entry.path, LeftOutReason.OVER_TOTAL)
                continue
            }
            val limit = minOf(Limits.FILE.toLong(), Limits.IMPORT_BYTES - read).toInt()
            val bytes = try {
                readAtMost(entry.open, limit)
            } catch (e: IOException) {
                leftOut += LeftOut(entry.path, LeftOutReason.UNREADABLE)
                continue
            }
            read += bytes?.size?.toLong() ?: (limit + 1L)
            when {
                bytes != null -> files += StagedFile(below(entry.path, root), bytes)
                limit < Limits.FILE -> leftOut += LeftOut(entry.path, LeftOutReason.OVER_TOTAL)
                else -> leftOut += LeftOut(entry.path, LeftOutReason.TOO_LARGE)
            }
        }
        return ImportRead(files, leftOut)
    }

    // Why [entry] is left out without being opened, or null.
    private fun refusal(entry: ImportEntry, root: String?): LeftOutReason? {
        if (Layout.unsafe(entry.path)) return LeftOutReason.UNSAFE
        if (entry.link) return LeftOutReason.LINK
        if (entry.path.count { it == '/' } > Layout.DEPTH) return LeftOutReason.TOO_DEEP
        return when (val check = Layout.check(below(entry.path, root))) {
            is PathCheck.Instructions -> null
            is PathCheck.Refused -> when (check.reason) {
                PathRefusal.UNSAFE -> LeftOutReason.UNSAFE
                PathRefusal.HIDDEN -> LeftOutReason.HIDDEN
                PathRefusal.TOO_DEEP -> LeftOutReason.TOO_DEEP
                PathRefusal.NOT_INSTRUCTIONS -> LeftOutReason.NOT_INSTRUCTIONS
                PathRefusal.OTHER_DOMAIN -> LeftOutReason.OTHER_DOMAIN
            }
        }
    }

    // The one folder that holds every path, when it is no folder of the layout: "Kestrel/" of a zipped folder.
    private fun commonRoot(paths: List<String>): String? {
        val first = paths.firstOrNull()?.substringBefore('/', "") ?: return null
        if (first.isEmpty() || first in DOMAINS) return null
        return "$first/".takeIf { prefix -> paths.all { it.startsWith(prefix) && it.length > prefix.length } }
    }

    private fun below(path: String, root: String?): String = root?.let { path.removePrefix(it) } ?: path

    // At most [limit] bytes of [open]'s stream, or null when it holds more; it reads one byte past the limit at most.
    private fun readAtMost(open: () -> InputStream, limit: Int): ByteArray? = open().use { input ->
        val buffer = ByteArray(limit + 1)
        var read = 0
        while (read < buffer.size) {
            val n = input.read(buffer, read, buffer.size - read)
            if (n < 0) break
            read += n
        }
        if (read > limit) null else buffer.copyOf(read)
    }
}
