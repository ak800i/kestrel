package dev.kestrel.customization.format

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

    /** Another domain's folder, or the root: memory, skills and the README arrive with later plans (plan 8C). */
    OTHER_DOMAIN("other-domain"),
}

/** A path's place in the layout. toString prints only lengths. */
sealed interface PathCheck {
    /** An instructions file whose name, without `.instructions.md` or `.md`, is [name]. */
    data class Instructions(val name: String) : PathCheck {
        override fun toString(): String = "Instructions(${name.length} chars)"
    }

    data class Refused(val reason: PathRefusal) : PathCheck
}

/**
 * The one rule of where a file of Kestrel's folder or of an import belongs (spec 22.4.4; plan 8C): this plan knows the
 * instructions files, `instructions/kestrel-instructions.md`, `instructions/<name>.instructions.md` and
 * `instructions/apps/<package>.instructions.md` (and any folder below `instructions/` within [DEPTH]); plans 8E and 8F add
 * `memory/` and `skills/`. A path is relative, with `/` between its segments.
 */
object Layout {
    const val INSTRUCTIONS = "instructions/"
    const val ALWAYS_ON = "instructions/kestrel-instructions.md"
    const val SUFFIX = ".instructions.md"

    /** At most this many folders below the root (spec 22.3.6). */
    const val DEPTH = 4

    fun check(path: String): PathCheck {
        if (unsafe(path)) return PathCheck.Refused(PathRefusal.UNSAFE)
        val segments = path.split('/')
        if (segments.any { it.startsWith(".") }) return PathCheck.Refused(PathRefusal.HIDDEN)
        if (segments.size - 1 > DEPTH) return PathCheck.Refused(PathRefusal.TOO_DEEP)
        if (!path.startsWith(INSTRUCTIONS)) return PathCheck.Refused(PathRefusal.OTHER_DOMAIN)
        val name = segments.last()
        return when {
            path == ALWAYS_ON -> PathCheck.Instructions(name.removeSuffix(".md"))
            name.endsWith(SUFFIX) && name.length > SUFFIX.length -> PathCheck.Instructions(name.removeSuffix(SUFFIX))
            else -> PathCheck.Refused(PathRefusal.NOT_INSTRUCTIONS)
        }
    }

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

/** The limits of what comes from outside, an import or (plan 8D) the folder (spec 22.3.6). */
object Limits {
    /** An instructions, memory or `SKILL.md` file. */
    const val FILE = 64 * 1024

    /** An import, unpacked. */
    const val IMPORT_BYTES = 4 * 1024 * 1024

    /** The files of one import. */
    const val IMPORT_FILES = 200
}
