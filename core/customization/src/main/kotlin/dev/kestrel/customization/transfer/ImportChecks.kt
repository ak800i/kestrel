package dev.kestrel.customization.transfer

import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.Limits
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.PathRefusal
import dev.kestrel.customization.store.StagedFile
import java.io.IOException
import java.io.InputStream

/** What the pick's source itself says against one of its files, before its path is checked; each is left out for [reason]. */
enum class EntryFlaw(val reason: LeftOutReason) {
    /** A zip's symbolic link. */
    LINK(LeftOutReason.LINK),

    /**
     * A zip's name that its readers read differently: no UTF-8, another name in its Unicode Path field, or another name in
     * its local header.
     */
    AMBIGUOUS_NAME(LeftOutReason.UNSAFE),

    /** A zip's entry packed by a method other than stored or deflated, whose decoder Kestrel never runs. */
    UNSUPPORTED_METHOD(LeftOutReason.UNSUPPORTED),
}

/**
 * One file of a pick, a zip's entry or a picked folder's document: its path below the pick's root, what its source says
 * against it, and its bytes, streamed.
 */
class ImportEntry(val path: String, val flaw: EntryFlaw? = null, val open: () -> InputStream) {
    override fun toString(): String = "ImportEntry(path=${path.length} chars, flaw=$flaw)"
}

/** Why a file of a pick was left out (spec 22.3.6 and 22.3.8), which the import's last screen names. */
enum class LeftOutReason(val wire: String) {
    UNSAFE("unsafe"),
    LINK("link"),
    HIDDEN("hidden"),
    TOO_DEEP("too-deep"),
    NOT_INSTRUCTIONS("not-instructions"),
    OTHER_DOMAIN("other-domain"),
    NOT_MEMORY("not-memory"),
    STORE_ONLY("store-only"),

    /** A file directly in `skills/`, outside every skill folder (plan 8F). */
    NOT_SKILL("not-skill"),

    /** In a folder of `skills/` whose name is no skill's name (plan 8F). */
    SKILL_NAME("skill-name"),

    /** A published copy of an item (spec 22.4.5), Kestrel's own file beside it in a folder, never an item of its own. */
    PUBLISHED_COPY("published-copy"),

    UNSUPPORTED("unsupported"),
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

    /** The pick's provider refused to give it or to list it, or failed while it did. */
    UNREADABLE("unreadable"),
}

/** A pick as read: the files to stage, in their order, those left out, and why nothing was read when [problem] is set. */
class ImportRead(val files: List<StagedFile>, val leftOut: List<LeftOut>, val problem: ImportProblem? = null) {
    override fun toString(): String = "ImportRead(files=${files.size}, leftOut=${leftOut.size}, problem=$problem)"
}

/**
 * The one rule of a pick (spec 22.3.6 and 22.3.8; plan 8C), a zip's or a folder's: a path that could leave the pick
 * ([Layout.unsafe]) and a file that its source flags ([EntryFlaw]) are refused; a path more than [Layout.DEPTH] folders
 * below the pick's root is too deep; the metadata folder that macOS's Finder adds to a zip (`__MACOSX/`) is hidden; when
 * every other path lies in one folder that is neither hidden nor a folder of the layout, as a zip of a whole folder
 * does, the layout is read below it; a path outside the layout is named, never opened. Each file is read streamed and
 * stops at [Limits.FILE] plus one byte; the pick opens at most [Limits.IMPORT_FILES] files and reads at most
 * [Limits.IMPORT_BYTES] in all, counting every byte that a file gave, also a file that then failed or was too large.
 */
object ImportChecks {
    private val DOMAINS = setOf("instructions", "memory", "skills")
    private const val FINDER = "__MACOSX/"

    fun read(entries: List<ImportEntry>): ImportRead {
        val root = commonRoot(entries.map { it.path }.filterNot { it.startsWith(FINDER) })
        val files = mutableListOf<StagedFile>()
        val leftOut = mutableListOf<LeftOut>()
        var opened = 0
        var read = 0L
        for (entry in entries) {
            val reason = refusal(entry, root)
            if (reason != null) {
                leftOut += LeftOut(entry.path, reason)
                continue
            }
            if (opened >= Limits.IMPORT_FILES) {
                leftOut += LeftOut(entry.path, LeftOutReason.TOO_MANY)
                continue
            }
            if (read >= Limits.IMPORT_BYTES) {
                leftOut += LeftOut(entry.path, LeftOutReason.OVER_TOTAL)
                continue
            }
            val fileLimit = Limits.forPath(below(entry.path, root))
            val limit = minOf(fileLimit.toLong(), Limits.IMPORT_BYTES - read).toInt()
            opened++
            val result = readAtMost(entry.open, limit)
            read += result.count
            when (result) {
                is Read.Whole -> files += StagedFile(below(entry.path, root), result.bytes)
                is Read.Failed -> leftOut += LeftOut(entry.path, LeftOutReason.UNREADABLE)
                is Read.Over -> leftOut += LeftOut(entry.path, if (limit < fileLimit) LeftOutReason.OVER_TOTAL else LeftOutReason.TOO_LARGE)
            }
        }
        return ImportRead(files, leftOut)
    }

    /**
     * Whether [path] lies more than [Layout.DEPTH] folders below the pick's own root, before a common root is taken off:
     * such a file is named as too deep and never opened. A picked folder's walk lists by this rule how far down it must
     * go, so that every file one level too deep is named.
     */
    fun tooDeep(path: String): Boolean = path.count { it == '/' } > Layout.DEPTH

    // Why [entry] is left out without being opened, or null.
    private fun refusal(entry: ImportEntry, root: String?): LeftOutReason? {
        if (Layout.unsafe(entry.path)) return LeftOutReason.UNSAFE
        entry.flaw?.let { return it.reason }
        if (entry.path.startsWith(FINDER)) return LeftOutReason.HIDDEN
        if (tooDeep(entry.path)) return LeftOutReason.TOO_DEEP
        return when (val check = Layout.check(below(entry.path, root))) {
            is PathCheck.Item -> null
            is PathCheck.Refused -> when (check.reason) {
                PathRefusal.UNSAFE -> LeftOutReason.UNSAFE
                PathRefusal.HIDDEN -> LeftOutReason.HIDDEN
                PathRefusal.TOO_DEEP -> LeftOutReason.TOO_DEEP
                PathRefusal.NOT_INSTRUCTIONS -> LeftOutReason.NOT_INSTRUCTIONS
                PathRefusal.NOT_MEMORY -> LeftOutReason.NOT_MEMORY
                PathRefusal.STORE_ONLY -> LeftOutReason.STORE_ONLY
                PathRefusal.OTHER_DOMAIN -> LeftOutReason.OTHER_DOMAIN
                PathRefusal.PUBLISHED_COPY -> LeftOutReason.PUBLISHED_COPY
                PathRefusal.NOT_SKILL -> LeftOutReason.NOT_SKILL
                PathRefusal.SKILL_NAME -> LeftOutReason.SKILL_NAME
            }
        }
    }

    // The one folder that holds every path, when it is neither hidden nor a folder of the layout: "Kestrel/" of a zipped
    // folder. A hidden folder is no root, so that its files stay hidden.
    private fun commonRoot(paths: List<String>): String? {
        val first = paths.firstOrNull()?.substringBefore('/', "") ?: return null
        if (first.isEmpty() || Layout.hidden(first) || first in DOMAINS) return null
        return "$first/".takeIf { prefix -> paths.all { it.startsWith(prefix) && it.length > prefix.length } }
    }

    private fun below(path: String, root: String?): String = root?.let { path.removePrefix(it) } ?: path

    // How one file's read ended, with how many bytes its stream gave, which all count against the import's total.
    private sealed interface Read {
        val count: Int

        class Whole(val bytes: ByteArray) : Read {
            override val count: Int get() = bytes.size
        }

        /** The stream held more than the limit; it gave the limit plus one byte. */
        class Over(override val count: Int) : Read

        class Failed(override val count: Int) : Read
    }

    // At most [limit] bytes of [open]'s stream; it reads one byte past the limit at most.
    private fun readAtMost(open: () -> InputStream, limit: Int): Read {
        val buffer = ByteArray(limit + 1)
        var count = 0
        return try {
            open().use { input ->
                while (count < buffer.size) {
                    val n = input.read(buffer, count, buffer.size - count)
                    if (n < 0) break
                    count += n
                }
            }
            if (count > limit) Read.Over(count) else Read.Whole(buffer.copyOf(count))
        } catch (e: IOException) {
            Read.Failed(count)
        }
    }
}
