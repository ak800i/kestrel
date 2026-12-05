package dev.kestrel.customization.format

import dev.kestrel.agent.guidance.SkillName
import dev.kestrel.commands.text.Normalizer

/** Why a path is no item's path (spec 22.3.8 and 22.4.4): each is its fixed word. */
enum class PathRefusal(val wire: String) {
    /** Absolute, with `..`, a backslash, an empty segment or a control character: a zip slip or a broken name. */
    UNSAFE("unsafe"),

    /** A segment that starts with a dot, such as a sync app's `.stfolder`. */
    HIDDEN("hidden"),

    /** More than [Layout.DEPTH] folders below the root. */
    TOO_DEEP("too-deep"),

    /** In `instructions/`, but neither `kestrel-instructions.md` nor `*.instructions.md`. */
    NOT_INSTRUCTIONS("not-instructions"),

    /** In `memory/`, but not `memory/<name>.md` directly in it, or a name with a published copy's mark that is no copy of an item (plan 8E). */
    NOT_MEMORY("not-memory"),

    /** A structured `facts` item's path, `memory/<name>.facts`, which only Kestrel's store holds (spec 22.5.6; plan 8E). */
    STORE_ONLY("store-only"),

    /** Another folder than the layout's domains, or the root. */
    OTHER_DOMAIN("other-domain"),

    /** A file directly in `skills/`, outside every skill folder (plan 8F). */
    NOT_SKILL("not-skill"),

    /** In a folder of `skills/` whose name is no skill's name ([SkillName.valid]; plan 8F). */
    SKILL_NAME("skill-name"),

    /**
     * A published copy of an item's path (spec 22.4.5; [Layout.copyOf]): Kestrel's own file beside the item, which no
     * import, scan or editor takes for an item of its own, whatever the item's kind (plan 8D).
     */
    PUBLISHED_COPY("published-copy"),
}

/** A path's place in the layout. toString prints only lengths. */
sealed interface PathCheck {
    /**
     * A path of an item that Kestrel reads (plan 8D): the import, the folder's scan and the store take every one, so that
     * plans 8E and 8F add their domains beside [Instructions] by [Layout] alone.
     */
    sealed interface Item : PathCheck

    /** An instructions file whose name, without `.instructions.md` or `.md`, is [name]. */
    data class Instructions(val name: String) : Item {
        override fun toString(): String = "Instructions(${name.length} chars)"
    }

    /** A memory file `memory/<name>.md` (plan 8E): an item's path, which the import, the folder's scan and the editor take. */
    data class Memory(val name: String) : Item {
        override fun toString(): String = "Memory(${name.length} chars)"
    }

    /** A skill's `skills/<skill>/SKILL.md` (spec 22.6.1; plan 8F). */
    data class Skill(val skill: String) : Item {
        override fun toString(): String = "Skill(${skill.length} chars)"
    }

    /** A routine's `skills/<skill>/routine.json` (spec 22.6.4; plan 8F). */
    data class Routine(val skill: String) : Item {
        override fun toString(): String = "Routine(${skill.length} chars)"
    }

    /** Any other file of the skill folder `skills/<skill>/`, by its path [file] relative to that folder (spec 22.6.1; plan 8F). */
    data class SkillFile(val skill: String, val file: String) : Item {
        override fun toString(): String = "SkillFile(${skill.length} chars, ${file.length} chars)"
    }

    data class Refused(val reason: PathRefusal) : PathCheck
}

/**
 * The one rule of where a file of Kestrel's folder or of an import belongs (spec 22.4.4; plans 8C, 8D, 8E and 8F): the
 * instructions files, `instructions/kestrel-instructions.md`, `instructions/<name>.instructions.md` and
 * `instructions/apps/<package>.instructions.md` (and any folder below `instructions/` within [DEPTH]), the memory
 * files `memory/<name>.md`, and every file of a skill folder `skills/<name>/`: its `SKILL.md`, its `routine.json` and any
 * other file within [DEPTH], each a [PathCheck.Item]; the store's own `facts` items `memory/<name>.facts` are refused as
 * [PathRefusal.STORE_ONLY], and only [factsName] names them. A path is relative, with `/` between its segments. A
 * published copy of an item's path ([copyOf]) is no item: [check] refuses it as [PathRefusal.PUBLISHED_COPY], so that
 * every reader of the layout agrees on it (plan 8D).
 */
object Layout {
    const val INSTRUCTIONS = "instructions/"
    const val ALWAYS_ON = "instructions/kestrel-instructions.md"
    const val SUFFIX = ".instructions.md"
    const val MEMORY = "memory/"
    const val MEMORY_SUFFIX = ".md"
    const val FACTS_SUFFIX = ".facts"

    /** The memory file of `add` and of "remember" when the owner names none (spec 22.5.5). */
    const val OWNER_MEMORY = "memory/owner.md"

    /** The `facts` item of the conversion (spec 22.5.6). */
    const val CONVERTED_FACTS = "memory/converted.facts"

    /** The skill folders' domain (spec 22.4.4; plan 8F). */
    const val SKILLS = "skills/"

    /** A skill's own file in its folder (spec 22.6.1). */
    const val SKILL_FILE = "SKILL.md"

    /** A routine's file in its skill folder (spec 22.6.4). */
    const val ROUTINE_FILE = "routine.json"

    /** At most this many folders below the root (spec 22.3.6). */
    const val DEPTH = 4

    /** Kestrel's own file at the folder's root (spec 22.4.4): what the folder is; never read into a prompt and never staged. */
    const val README = "README.md"

    private const val COPY_MARK = ".kestrel"

    // A published copy's name: the item's name, `.kestrel`, perhaps a provider's " (n)" for a taken name, and its
    // extension, which a skill's other file may lack, as `LICENSE` has `LICENSE.kestrel` (plan 8F).
    private val COPY_NAME = Regex("""^(.+)\.kestrel(?: \(\d+\))?((?:\.[^./ ]+)?)$""")

    // A sync app's conflict copy (spec 22.4.4): Syncthing's, and Dropbox's and Nextcloud's.
    private val CONFLICT_MARKS = listOf(".sync-conflict-", "conflicted copy")

    /**
     * The path of the published copy of the item at [path] (spec 22.4.5): `.kestrel` before the name's last extension, so
     * `memory/owner.md` has `memory/owner.kestrel.md`. The provider may give the copy another name when this one is taken;
     * Kestrel records the name that it got.
     */
    fun copyPath(path: String): String {
        val folder = path.substringBeforeLast('/', "")
        val name = path.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        val copy = if (dot <= 0) name + COPY_MARK else name.substring(0, dot) + COPY_MARK + name.substring(dot)
        return if (folder.isEmpty()) copy else "$folder/$copy"
    }

    /** The item's path that [path] is a published copy of, also with a provider's " (n)"; null for any other path. */
    fun copyOf(path: String): String? {
        val match = COPY_NAME.matchEntire(path.substringAfterLast('/')) ?: return null
        val folder = path.substringBeforeLast('/', "")
        val name = match.groupValues[1] + match.groupValues[2]
        val original = if (folder.isEmpty()) name else "$folder/$name"
        return original.takeIf { shapeRefusal(it) == null && place(it) is PathCheck.Item }
    }

    /** Whether [name] is a sync app's conflict copy, which the screen names so that the owner can merge it (spec 22.4.4). */
    fun conflictCopy(name: String): Boolean = CONFLICT_MARKS.any { it in name }

    /** Whether a file's or folder's [name] is hidden (spec 22.4.4): it starts with a dot, as a sync app's `.stfolder`. */
    fun hidden(name: String): Boolean = name.startsWith(".")

    fun check(path: String): PathCheck {
        shapeRefusal(path)?.let { return PathCheck.Refused(it) }
        if (copyOf(path) != null) return PathCheck.Refused(PathRefusal.PUBLISHED_COPY)
        return place(path)
    }

    // What refuses a path whatever its domain and name: a path that could leave its root, a hidden name, or too many folders.
    private fun shapeRefusal(path: String): PathRefusal? {
        if (unsafe(path)) return PathRefusal.UNSAFE
        val segments = path.split('/')
        if (segments.any(::hidden)) return PathRefusal.HIDDEN
        if (segments.size - 1 > DEPTH) return PathRefusal.TOO_DEEP
        return null
    }

    // A sound path's place by its domain and name, without the published copies, which [check] refuses before it and
    // [copyOf] reads it for.
    private fun place(path: String): PathCheck {
        if (path.startsWith(MEMORY)) return memory(path.split('/'))
        if (path.startsWith(SKILLS)) return skill(path.split('/'))
        if (!path.startsWith(INSTRUCTIONS)) return PathCheck.Refused(PathRefusal.OTHER_DOMAIN)
        val name = path.substringAfterLast('/')
        return when {
            path == ALWAYS_ON -> PathCheck.Instructions(name.removeSuffix(".md"))
            name.endsWith(SUFFIX) && name.length > SUFFIX.length -> PathCheck.Instructions(name.removeSuffix(SUFFIX))
            else -> PathCheck.Refused(PathRefusal.NOT_INSTRUCTIONS)
        }
    }

    // A memory file directly in memory/ (spec 22.4.4). A facts item's path is the store's own, and a published copy's name
    // (plan 8D's COPY_NAME) is never a memory file of its own, so that an import or a scan takes it for its original.
    private fun memory(segments: List<String>): PathCheck {
        val name = segments.last()
        return when {
            segments.size != 2 -> PathCheck.Refused(PathRefusal.NOT_MEMORY)
            factsFile(name) -> PathCheck.Refused(PathRefusal.STORE_ONLY)
            COPY_NAME.matches(name) -> PathCheck.Refused(PathRefusal.NOT_MEMORY)
            name.endsWith(MEMORY_SUFFIX) && name.length > MEMORY_SUFFIX.length -> PathCheck.Memory(name.removeSuffix(MEMORY_SUFFIX))
            else -> PathCheck.Refused(PathRefusal.NOT_MEMORY)
        }
    }

    // Whether a file's [name] in memory/ is a facts item's: `<name>.facts`.
    private fun factsFile(name: String): Boolean = name.endsWith(FACTS_SUFFIX) && name.length > FACTS_SUFFIX.length

    // A file of a skill folder `skills/<name>/` (spec 22.4.4 and 22.6.1; plan 8F): its SKILL.md, its routine.json, or any
    // other file at any depth that [shapeRefusal] allows. A file directly in skills/ belongs to no skill, and a folder whose
    // name is no skill's name could never hold one, because the name must equal its SKILL.md's.
    private fun skill(segments: List<String>): PathCheck {
        if (segments.size == 2) return PathCheck.Refused(PathRefusal.NOT_SKILL)
        val name = segments[1]
        if (!SkillName.valid(name)) return PathCheck.Refused(PathRefusal.SKILL_NAME)
        return when (val file = segments.drop(2).joinToString("/")) {
            SKILL_FILE -> PathCheck.Skill(name)
            ROUTINE_FILE -> PathCheck.Routine(name)
            else -> PathCheck.SkillFile(name, file)
        }
    }

    /** The skill folder's name of a skill's item path ([PathCheck.Skill], [PathCheck.Routine], [PathCheck.SkillFile]); null for any other path. */
    fun skillOf(path: String): String? = when (val check = check(path)) {
        is PathCheck.Skill -> check.skill
        is PathCheck.Routine -> check.skill
        is PathCheck.SkillFile -> check.skill
        else -> null
    }

    /** The `SKILL.md` of the skill folder [name], which must be [SkillName.valid]. */
    fun skillPath(name: String): String = "${folder(name)}$SKILL_FILE"

    /** The `routine.json` of the skill folder [name], which must be [SkillName.valid]. */
    fun routinePath(name: String): String = "${folder(name)}$ROUTINE_FILE"

    private fun folder(name: String): String {
        require(SkillName.valid(name)) { "No skill's name" }
        return "$SKILLS$name/"
    }

    /**
     * The name of the store's `facts` item at [path] (`memory/<name>.facts`), or null for any other path (plan 8E): the
     * name of a path that [check] refuses as [PathRefusal.STORE_ONLY] and for no other, so that a facts item's path has
     * [check]'s shape rules too. `ItemKinds.ofPath`, the write gate and the conversion read it.
     */
    fun factsName(path: String): String? =
        if (check(path) == PathCheck.Refused(PathRefusal.STORE_ONLY)) path.substringAfterLast('/').removeSuffix(FACTS_SUFFIX) else null

    /** The memory file of the name that `add` gives ([dev.kestrel.agent.guidance.MemoryChange.FILE_NAME]). */
    fun memoryFile(name: String): String = "$MEMORY$name$MEMORY_SUFFIX"

    /**
     * Whether [path] could leave its root or is no name (a zip slip, spec 22.3.8): absolute, a drive, `..` or `.`, a
     * backslash, an empty segment, a control character or a line break of the one line rule ([Normalizer.isLineBreak],
     * U+2028 and U+2029 too), because a path enters the model's request in a file's header and as a default name. The
     * import checks a zip's own paths by it too.
     */
    fun unsafe(path: String): Boolean {
        val segments = path.split('/')
        return path.startsWith("/") || '\\' in path || segments.any { it.isEmpty() || it == "." || it == ".." } ||
            path.any { it.isISOControl() || Normalizer.isLineBreak(it.code) } || segments.first().endsWith(":")
    }
}

/** The limits of what comes from outside, an import or the folder (spec 22.3.6). */
object Limits {
    /** An instructions or memory file, and every other path that no other limit names. */
    const val FILE = 64 * 1024

    /** A skill's `SKILL.md` (spec 22.3.6; plan 8F), which an import reads before it knows the skill's folder. */
    const val SKILL = FILE

    /** A memory entry in a Markdown file, in characters (spec 22.3.6). */
    const val ENTRY = 1_000

    /** An import, unpacked. */
    const val IMPORT_BYTES = 4 * 1024 * 1024

    /** The files of one import. */
    const val IMPORT_FILES = 200

    /** New files, no item's path and no published copy, that one scan of the folder reads and stages (plan 8D). */
    const val NEW_FILES_PER_SCAN = 500

    /** Unchanged known files that one scan reads again, in bytes (spec 22.4.3). */
    const val ROTATION_BYTES = 1024 * 1024

    /** A skill's `routine.json` (spec 22.3.6; plan 8F). */
    const val ROUTINE = 256 * 1024

    /** A skill's file other than its `SKILL.md` and its `routine.json` (spec 22.3.6; plan 8F). */
    const val SKILL_OTHER = 128 * 1024

    /**
     * The read limit of a file of the folder or an import by its [path] (spec 22.3.6; plan 8F): [ROUTINE] for a
     * `routine.json`, [SKILL] for a `SKILL.md`, [SKILL_OTHER] for a skill's other files, and [FILE] for every other
     * path, instructions and memory files. A published copy has its original's limit ("Changes to the design" 14 of
     * plan 8F), so that the folder reads a copy back whole whenever its original fits.
     */
    fun forPath(path: String): Int = when (Layout.check(Layout.copyOf(path) ?: path)) {
        is PathCheck.Skill -> SKILL
        is PathCheck.Routine -> ROUTINE
        is PathCheck.SkillFile -> SKILL_OTHER
        else -> FILE
    }
}
