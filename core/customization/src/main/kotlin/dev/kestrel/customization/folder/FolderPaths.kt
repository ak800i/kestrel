package dev.kestrel.customization.folder

import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.PathRefusal
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Why Kestrel does not use a file of its folder (spec 22.4.4), as the Customizations screen names it; each is its fixed word. */
@Serializable
enum class NotUsedKind {
    @SerialName("unsafe") UNSAFE,

    @SerialName("hidden") HIDDEN,

    @SerialName("too-deep") TOO_DEEP,

    @SerialName("not-instructions") NOT_INSTRUCTIONS,

    @SerialName("other-domain") OTHER_DOMAIN,

    @SerialName("not-memory") NOT_MEMORY,

    /** A file directly in `skills/`, outside every skill folder (plan 8F). */
    @SerialName("not-skill") NOT_SKILL,

    /** In a folder of `skills/` whose name is no skill's name (plan 8F). */
    @SerialName("skill-name") SKILL_NAME,

    /** A structured `facts` item's name, which only Kestrel's store holds (plan 8E). */
    @SerialName("store-only") STORE_ONLY,

    @SerialName("conflict-copy") CONFLICT_COPY,

    /** Larger than its limit (spec 22.3.6): Kestrel stopped reading at the limit plus one byte. */
    @SerialName("too-large") TOO_LARGE,

    /** Its provider would not give its bytes at the last scan; the next scan reads it again (plan 8D). */
    @SerialName("unreadable") UNREADABLE,
}

/** A file of the folder by its place in the layout (spec 22.4.4). toString prints only kinds. */
sealed interface FolderPath {
    val path: String

    /** An item's file, which a scan reads and stages. */
    data class Item(override val path: String, val check: PathCheck.Item) : FolderPath {
        override fun toString(): String = "Item"
    }

    /** A published copy of the item at [of] (spec 22.4.5). */
    data class Copy(override val path: String, val of: String) : FolderPath {
        override fun toString(): String = "Copy"
    }

    /** Kestrel's own README, never read into a prompt and never staged. */
    data class Readme(override val path: String) : FolderPath {
        override fun toString(): String = "Readme"
    }

    /** A file that Kestrel lists as "Not used" and never stages. */
    data class NotUsed(override val path: String, val kind: NotUsedKind) : FolderPath {
        override fun toString(): String = "NotUsed($kind)"
    }
}

/**
 * The one rule of where a file of Kestrel's folder belongs (spec 22.4.4; plan 8D), over [Layout], which the import uses
 * too: Kestrel's README at the root; a hidden name anywhere, such as a sync app's `.stfolder` or Kestrel's own probe; a
 * sync app's conflict copy; a published copy of an item; an item's path; and every other file with the reason that
 * [Layout] gives it.
 */
object FolderPaths {
    fun of(path: String): FolderPath {
        if (path == Layout.README) return FolderPath.Readme(path)
        if (path.split('/').any(Layout::hidden)) return FolderPath.NotUsed(path, NotUsedKind.HIDDEN)
        if (Layout.conflictCopy(path.substringAfterLast('/'))) return FolderPath.NotUsed(path, NotUsedKind.CONFLICT_COPY)
        return when (val check = Layout.check(path)) {
            is PathCheck.Item -> FolderPath.Item(path, check)
            is PathCheck.Refused -> refused(path, check.reason)
        }
    }

    /**
     * Why a scan does not list the folder at [folder] (a path below the root, without a slash at its end), or null when it
     * lists it: [NotUsedKind.HIDDEN] for a hidden one, and [NotUsedKind.TOO_DEEP] once a file in it would be more than one
     * level too deep, so that the scan names every file one level too deep and opens no deeper folder, as the import does
     * (`ImportChecks.tooDeep`).
     */
    fun unwalked(folder: String): NotUsedKind? {
        val segments = folder.split('/')
        return when {
            segments.any(Layout::hidden) -> NotUsedKind.HIDDEN
            segments.size > Layout.DEPTH + 1 -> NotUsedKind.TOO_DEEP
            else -> null
        }
    }

    private fun refused(path: String, reason: PathRefusal): FolderPath = when (reason) {
        PathRefusal.PUBLISHED_COPY -> FolderPath.Copy(path, checkNotNull(Layout.copyOf(path)))
        PathRefusal.UNSAFE -> FolderPath.NotUsed(path, NotUsedKind.UNSAFE)
        PathRefusal.HIDDEN -> FolderPath.NotUsed(path, NotUsedKind.HIDDEN)
        PathRefusal.TOO_DEEP -> FolderPath.NotUsed(path, NotUsedKind.TOO_DEEP)
        PathRefusal.NOT_INSTRUCTIONS -> FolderPath.NotUsed(path, NotUsedKind.NOT_INSTRUCTIONS)
        PathRefusal.NOT_MEMORY -> FolderPath.NotUsed(path, NotUsedKind.NOT_MEMORY)
        PathRefusal.STORE_ONLY -> FolderPath.NotUsed(path, NotUsedKind.STORE_ONLY)
        PathRefusal.OTHER_DOMAIN -> FolderPath.NotUsed(path, NotUsedKind.OTHER_DOMAIN)
        PathRefusal.NOT_SKILL -> FolderPath.NotUsed(path, NotUsedKind.NOT_SKILL)
        PathRefusal.SKILL_NAME -> FolderPath.NotUsed(path, NotUsedKind.SKILL_NAME)
    }
}
