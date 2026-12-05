package dev.kestrel.customization.skills

import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.NotUsedReason
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.format.RoutineProblem
import dev.kestrel.customization.format.RoutineRead
import dev.kestrel.customization.format.RoutineText
import dev.kestrel.customization.format.SkillHead
import dev.kestrel.customization.format.SkillLinks
import dev.kestrel.customization.format.SkillRead
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Decoded
import dev.kestrel.customization.store.Item
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.ItemRead
import dev.kestrel.customization.store.Revision

/** How the Skills tab shows a file of a skill folder (spec 22.3.7 and 22.6.1; plan 8F). */
enum class FileState {
    /** A `SKILL.md` or a `routine.json` that Kestrel uses, or a text that `SKILL.md` links to, which the model loads. */
    LOADABLE,

    /** A file that the model never reads, such as an image: kept as it is. */
    KEPT,

    /** A file under `scripts/` (D46): kept, and never run; the model reads it only as text that `SKILL.md` links to. */
    SCRIPT,

    /** A `SKILL.md` or a `routine.json` that Kestrel does not use; its folder says why ([SkillFolder.notUsed], [RoutineView.notUsed]). */
    NOT_USED,

    /** A text that the model could read, but `SKILL.md` does not link to it. */
    NOT_LINKED,
}

/**
 * A file of a skill folder as the Skills tab shows it: its item's [path], its [item] and [approved] revision, which the
 * folder's deletion compares, its [kind], its [state], and whether it is [private]. toString prints only kinds and flags.
 */
class SkillFolderFile(val path: String, val item: String, val approved: String?, val kind: ItemKind, val state: FileState, val private: Boolean) {
    override fun toString(): String = "SkillFolderFile(kind=$kind, state=$state, private=$private)"
}

/**
 * A skill folder's routine as the Skills tab shows it (spec 22.3.4 and 22.6.4): its [name], its [phrasings] and its steps
 * in Kestrel's words ([RoutineText]), or, when Kestrel does not use it, the folder's name and why ([notUsed]). toString
 * prints only counts.
 */
class RoutineView(val name: String, val phrasings: List<String>, val steps: List<String>, val notUsed: RoutineProblem?) {
    override fun toString(): String = "RoutineView(phrasings=${phrasings.size}, steps=${steps.size}, notUsed=$notUsed)"
}

/**
 * A skill folder `skills/<name>/` as the Skills tab shows it (spec 22.3.7): its [name], its `SKILL.md`'s [head] when
 * Kestrel uses it, or why it does not ([notUsed]; both null for a folder without a `SKILL.md`, such as a routine's alone),
 * its [files], every active item of the folder in the store's order, and its [routine]. toString prints only counts.
 */
class SkillFolder(val name: String, val head: SkillHead?, val notUsed: NotUsedReason?, val files: List<SkillFolderFile>, val routine: RoutineView?) {
    /**
     * Whether the owner may start this skill with `/` (spec 22.6.3): a `SKILL.md` that Kestrel uses without
     * `user-invocable: false`. The one rule of the `/` list ([SkillOperations.startable]) and of the Skills tab's "Run".
     */
    val startable: Boolean get() = head?.userInvocable == true

    /** The folder's members by their items, each at the approved revision that the tab shows, which its deletion checks (plan 8F, Task 7). */
    val members: Map<String, String?> get() = files.associate { it.item to it.approved }

    override fun toString(): String = "SkillFolder(head=${head != null}, notUsed=$notUsed, files=${files.size}, routine=$routine)"
}

/**
 * The skill folders of one transaction's store (spec 22.3.7, 22.6.1 and 22.6.4; plan 8F, Task 7), by name: each groups
 * the active items that the layout puts in it ([Layout.skillOf], the rule of a folder's members) and reads their approved
 * revisions as Kestrel uses them.
 */
internal object SkillFolders {
    fun of(read: Decoded): List<SkillFolder> =
        read.active().mapNotNull { item -> Layout.skillOf(item.path)?.let { it to item } }
            .groupBy({ it.first }, { it.second })
            .toSortedMap()
            .map { (name, items) -> folder(read, name, items) }

    private fun folder(read: Decoded, name: String, items: List<Item>): SkillFolder {
        val approved = items.sortedWith(compareBy(CustomizationStore.ORDER) { it.path }).map { it to it.approved?.let(read::revision) }
        val skill = approved.firstOrNull { (item, _) -> item.kind == ItemKind.SKILL }?.let { (item, revision) -> revision?.let { (ItemRead.of(item.path, it.content) as? ItemRead.Skill)?.read } }
        val routine = approved.firstOrNull { (item, _) -> item.kind == ItemKind.ROUTINE }?.second?.let { RoutineFormat.read(it.content) }
        val prefix = Layout.SKILLS + name + "/"
        val files = approved.map { (item, revision) ->
            // A revision that the store cannot read is used by nothing, and leaves for no export.
            val state = revision?.let { state(item, it, prefix.length, skill as? SkillRead.Used, routine) } ?: FileState.NOT_USED
            SkillFolderFile(item.path, item.id, item.approved, item.kind, state, revision?.private ?: true)
        }
        return SkillFolder(name, (skill as? SkillRead.Used)?.head, (skill as? SkillRead.NotUsed)?.reason, files, routine?.let { view(name, it) })
    }

    // A file's state (spec 22.6.1): its SKILL.md's or routine's use, else a script, a file that the model cannot read,
    // or a text that the model loads only when the used SKILL.md links to it.
    private fun state(item: Item, revision: Revision, folder: Int, skill: SkillRead.Used?, routine: RoutineRead?): FileState = when (item.kind) {
        ItemKind.SKILL -> if (skill != null) FileState.LOADABLE else FileState.NOT_USED
        ItemKind.ROUTINE -> if (routine is RoutineRead.Used) FileState.LOADABLE else FileState.NOT_USED
        else -> {
            val file = item.path.substring(folder)
            when {
                SkillLinks.script(file) -> FileState.SCRIPT
                !SkillLinks.loadable(file, revision.content) -> FileState.KEPT
                skill != null && file in skill.links -> FileState.LOADABLE
                else -> FileState.NOT_LINKED
            }
        }
    }

    private fun view(name: String, read: RoutineRead): RoutineView = when (read) {
        is RoutineRead.Used -> RoutineView(read.routine.name, read.routine.phrasings, RoutineText.steps(read.routine), null)
        is RoutineRead.NotUsed -> RoutineView(name, emptyList(), emptyList(), read.problem)
    }
}
