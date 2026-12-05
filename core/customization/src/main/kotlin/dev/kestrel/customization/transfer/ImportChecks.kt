package dev.kestrel.customization.transfer

import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.Limits
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.PathRefusal
import dev.kestrel.customization.format.SkillFormat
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

    /**
     * In a folder of `skills/` whose name is no skill's name, or in a pick's skill folder whose `SKILL.md` gives no valid
     * name or the name that another skill folder of the pick gives too, which leaves its skill out whole (plan 8F,
     * "Changes to the design" 17; fix 93).
     */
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
 * The one rule of a pick (spec 22.3.6 and 22.3.8; plans 8C and 8F), a zip's or a folder's: a path that could leave the
 * pick ([Layout.unsafe]) and a file that its source flags ([EntryFlaw]) are refused; a path more than [Layout.DEPTH]
 * folders below the pick's root is too deep; the metadata folder that macOS's Finder adds to a zip (`__MACOSX/`) is
 * hidden; when every other path lies in one folder that is neither hidden nor a folder of the layout, as a zip of a
 * whole folder does, the pick's root is below it. A root that holds `SKILL.md` is one skill folder, and a root that
 * holds only folders that each hold `SKILL.md` (VS Code's `.github/skills/`) is several ("Changes to the design" 17 of
 * plan 8F): each is filed under `skills/<name>/` by its `SKILL.md`'s `name`, which is read first, and a skill without a
 * valid name, or with the name that another skill folder of the pick gives too, is left out whole; any other root holds
 * the layout. Each path is then checked where it is filed, so that its depth counts there; a path outside the layout is
 * named, never opened. Each file is read streamed and stops at its path's limit ([Limits.forPath]) plus one byte; the
 * pick opens at most [Limits.IMPORT_FILES] files and reads at most [Limits.IMPORT_BYTES] in all, counting every byte
 * that a file gave, also a file that then failed or was too large.
 */
object ImportChecks {
    private val DOMAINS = setOf("instructions", "memory", "skills")
    private const val FINDER = "__MACOSX/"

    fun read(entries: List<ImportEntry>): ImportRead {
        val paths = entries.map { it.path }.filterNot { it.startsWith(FINDER) }
        val root = commonRoot(paths).orEmpty()
        val budget = Budget()
        val skills = unshared(skillFolders(paths, root).associateWith { folder -> named(entries.firstOrNull { it.path == folder + Layout.SKILL_FILE }, budget) })
        val files = mutableListOf<StagedFile>()
        val leftOut = mutableListOf<LeftOut>()
        for (entry in entries) {
            when (val outcome = take(entry, root, skills, budget)) {
                is Outcome.Staged -> files += outcome.file
                is Outcome.Out -> leftOut += LeftOut(entry.path, outcome.reason)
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

    // [entry] staged at the path where the pick files it, or left out with its reason. A SKILL.md that [named] read gives
    // the bytes that it read, and is not opened again.
    private fun take(entry: ImportEntry, root: String, skills: Map<String, Named>, budget: Budget): Outcome {
        before(entry)?.let { return Outcome.Out(it) }
        val folder = skills.keys.firstOrNull { entry.path.startsWith(it) }
        val path = if (folder == null) {
            entry.path.removePrefix(root)
        } else {
            val named = skills.getValue(folder)
            if (entry === named.entry && named.read is Outcome.Out) return named.read
            val name = named.name ?: return Outcome.Out(LeftOutReason.SKILL_NAME)
            Layout.SKILLS + name + "/" + entry.path.removePrefix(folder)
        }
        refusal(Layout.check(path))?.let { return Outcome.Out(it) }
        val early = folder?.let(skills::getValue)?.takeIf { it.entry === entry }?.read
        return when (val read = early ?: budget.read(entry, Limits.forPath(path))) {
            is Taken.Bytes -> Outcome.Staged(StagedFile(path, read.bytes))
            is Outcome.Out -> read
        }
    }

    // Why [entry] is left out before the pick files it: what its own path or its source says against it.
    private fun before(entry: ImportEntry): LeftOutReason? = when {
        Layout.unsafe(entry.path) -> LeftOutReason.UNSAFE
        entry.flaw != null -> entry.flaw.reason
        entry.path.startsWith(FINDER) -> LeftOutReason.HIDDEN
        tooDeep(entry.path) -> LeftOutReason.TOO_DEEP
        else -> null
    }

    private fun refusal(check: PathCheck): LeftOutReason? = when (check) {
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

    // The one folder that holds every path, when it is neither hidden nor a folder of the layout: "Kestrel/" of a zipped
    // folder. A hidden folder is no root, so that its files stay hidden.
    private fun commonRoot(paths: List<String>): String? {
        val first = paths.firstOrNull()?.substringBefore('/', "") ?: return null
        if (first.isEmpty() || Layout.hidden(first) || first in DOMAINS) return null
        return "$first/".takeIf { prefix -> paths.all { it.startsWith(prefix) && it.length > prefix.length } }
    }

    // The skill folders of a pick whose root is [root] ("" for none), each as the prefix of its paths: the root itself when
    // it holds SKILL.md, or each folder in it when every path that is not hidden lies in a folder that holds SKILL.md;
    // none otherwise, and the root then holds the layout.
    private fun skillFolders(paths: List<String>, root: String): List<String> {
        if (root + Layout.SKILL_FILE in paths) return listOf(root)
        val inside = paths.filter { it.startsWith(root) }.map { it.removePrefix(root) }.filterNot { Layout.hidden(it.substringBefore('/')) }
        if (inside.isEmpty() || inside.any { '/' !in it }) return emptyList()
        val folders = inside.map { it.substringBefore('/') }.distinct()
        return if (folders.all { "$it/${Layout.SKILL_FILE}" in inside }) folders.map { "$root$it/" } else emptyList()
    }

    // A skill folder's SKILL.md [entry], read once before the folder's other files, and the name that it gives the folder;
    // an entry that its own path or source refuses is never opened, and its folder has no name.
    private fun named(entry: ImportEntry?, budget: Budget): Named {
        if (entry == null || before(entry) != null) return Named(entry, null, null)
        val read = budget.read(entry, Limits.SKILL)
        return Named(entry, read, (read as? Taken.Bytes)?.let { SkillFormat.name(it.bytes) })
    }

    // [skills] without the name of each folder whose name another folder of the pick gives too (plan 8F, fix 93): filed
    // under one name, they would merge into one skill, so each of them is left out whole, as a folder without a name is.
    private fun unshared(skills: Map<String, Named>): Map<String, Named> {
        val shared = skills.values.mapNotNull { it.name }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        return skills.mapValues { (_, named) -> if (named.name in shared) Named(named.entry, named.read, null) else named }
    }

    // A skill folder's SKILL.md entry, its read, and the folder's name, null when it has none.
    private class Named(val entry: ImportEntry?, val read: Taken?, val name: String?)

    // What became of one file of the pick: staged where the pick files it, or left out.
    private sealed interface Outcome {
        class Staged(val file: StagedFile) : Outcome

        class Out(val reason: LeftOutReason) : Outcome, Taken
    }

    // What one read within the pick's limits gave: the file's bytes, or why it was left out ([Outcome.Out]).
    private sealed interface Taken {
        class Bytes(val bytes: ByteArray) : Taken
    }

    // The pick's limits of files opened and bytes read (spec 22.3.6), which every read of the pick counts.
    private class Budget {
        private var opened = 0
        private var read = 0L

        // [entry]'s bytes, at most [fileLimit] of them, or why it was left out.
        fun read(entry: ImportEntry, fileLimit: Int): Taken {
            if (opened >= Limits.IMPORT_FILES) return Outcome.Out(LeftOutReason.TOO_MANY)
            if (read >= Limits.IMPORT_BYTES) return Outcome.Out(LeftOutReason.OVER_TOTAL)
            val limit = minOf(fileLimit.toLong(), Limits.IMPORT_BYTES - read).toInt()
            opened++
            val result = readAtMost(entry.open, limit)
            read += result.count
            return when (result) {
                is Read.Whole -> Taken.Bytes(result.bytes)
                is Read.Failed -> Outcome.Out(LeftOutReason.UNREADABLE)
                is Read.Over -> Outcome.Out(if (limit < fileLimit) LeftOutReason.OVER_TOTAL else LeftOutReason.TOO_LARGE)
            }
        }
    }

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
