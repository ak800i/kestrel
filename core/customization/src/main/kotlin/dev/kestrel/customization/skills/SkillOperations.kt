package dev.kestrel.customization.skills

import dev.kestrel.agent.guidance.RoutineWrites
import dev.kestrel.agent.memory.Routine
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.format.RoutineRead
import dev.kestrel.customization.format.SkillNames
import dev.kestrel.customization.format.SkillRead
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Decoded
import dev.kestrel.customization.store.Item
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.ItemRead
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.RowCodec
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UsageRow
import dev.kestrel.customization.store.deleteItems
import dev.kestrel.customization.transfer.ExportPlan
import dev.kestrel.customization.transfer.ZipExport

/** A skill that the owner may start with `/` (spec 22.6.3; plan 8F): its name and description. toString prints only lengths. */
class SkillChoice(val name: String, val description: String) {
    override fun toString(): String = "SkillChoice(name=${name.length} chars, description=${description.length} chars)"
}

/**
 * The skills' and routines' operations of one store (spec 22.6; section 11.9; plan 8F), each one transaction of
 * [store]'s: the approved routines, a routine that Kestrel saves, the signatures' counts, a skill folder's deletion,
 * the skills that the owner may start, and the skill folders as the Skills tab shows them with a skill's share. Every
 * routine is Kestrel's own revision, approved at once (spec 22.3.4): a new one is private, like every item whose origin
 * is the owner's memory (spec 22.6.4), and a new revision of a routine with the same name keeps its item's privacy by
 * the store's one rule ([Privacy.INHERIT]).
 */
class SkillOperations internal constructor(private val store: CustomizationStore) {
    /** The approved routines that Kestrel can use, in the store's order. */
    suspend fun approvedRoutines(): List<Routine> = store.reading { read -> routines(read).map { it.second } }

    /**
     * These routines as the agent's port (spec 22.6.4; plan 8F): a command's guidance and `save that as` of this store's
     * context write through it.
     */
    val routineWrites: RoutineWrites = object : RoutineWrites {
        override suspend fun approved(): List<Routine> = approvedRoutines()

        override suspend fun save(routine: Routine): String = saveRoutine(routine)

        override suspend fun countSignature(signature: String): Int = this@SkillOperations.countSignature(signature)

        override fun toString(): String = "RoutineWrites(${store.context::class.simpleName})"
    }

    /**
     * Saves [routine] and returns its `routine.json`'s path: a new revision of the approved routine with the same name by
     * [Normalizer] at its path, or a new private item in a new skill folder whose name no active item's folder has
     * ([SkillNames.slug]). It is Kestrel's own edit, approved at once by the rules of every change of what is approved, in
     * one [CustomizationStore.kestrelWrites] transaction, which reads the routines and the folders that it commits against.
     */
    suspend fun saveRoutine(routine: Routine): String = store.kestrelWrites { writes ->
        val text = RoutineFormat.write(routine).decodeToString()
        val name = Normalizer.normalize(routine.name)
        val same = writes.routineItems().firstOrNull { (_, saved) -> Normalizer.normalize(saved.name) == name }?.first
        val path = same?.path ?: Layout.routinePath(SkillNames.slug(routine.name, writes.paths().mapNotNull(Layout::skillOf).toSet()))
        // "Save that as" is the owner's own request, so the routine is his (plan 8H).
        val result = writes.commit(OwnEdit(same?.id, path, text, same?.approved), if (same != null) Privacy.INHERIT else Privacy.PRIVATE, LineOrigin.OWNER)
        // In its one transaction nothing can change the item's base, take the new folder's path or change its kind.
        check(result is ChangeResult.Done) { "A routine's save was refused: $result" }
        path
    }

    /** Counts one more `FINISHED` run of a task with [signature] and returns the new count, in one write transaction. */
    suspend fun countSignature(signature: String): Int = store.writing { write ->
        val counts = write.tables.usage(UsageIds.ROUTINE_SIGNATURES)?.payload?.let(RowCodec::signatures)?.counts.orEmpty()
        val count = (counts[signature] ?: 0) + 1
        write.tables.putUsage(UsageRow(UsageIds.ROUTINE_SIGNATURES, RowCodec.signaturesPayload(RowCodec.Signatures(counts + (signature to count)))))
        count
    }

    /**
     * Deletes the skill folder [name] (spec 22.3.8; plan 8F, "Changes to the design" 18) in one transaction, by the store's
     * one deletion: only while its active items are exactly [shown]'s, each at its shown approved revision; [fingerprints]
     * gives, per item, the folder's bytes to keep as ignored. Returns whether it deleted them.
     */
    suspend fun deleteSkill(name: String, shown: Map<String, String?>, fingerprints: Map<String, Set<String>>): Boolean =
        store.writing { write -> write.deleteItems(shown, members(write.read, name).map { it.id }.toSet(), fingerprints) }

    /** The approved skills that the owner may start with `/` (spec 22.6.3): each folder that is [SkillFolder.startable], by name. */
    suspend fun startable(): List<SkillChoice> = store.reading { read ->
        SkillFolders.of(read).filter(SkillFolder::startable).mapNotNull { folder -> folder.head?.let { SkillChoice(folder.name, it.description) } }
    }

    /** The skill folders as the Skills tab shows them (spec 22.3.7; plan 8F, Task 7), by name, in one read. */
    suspend fun folders(): List<SkillFolder> = store.reading(SkillFolders::of)

    /**
     * The share of the skill folder [name] (spec 22.3.8 and 22.6.5): its members' approved revisions that the write gate
     * passes, at their paths in the layout, and those that it left out, each with what kept it back.
     */
    suspend fun sharePlan(name: String): ExportPlan = ZipExport.plan(store.approvedFiles().filter { Layout.skillOf(it.path) == name })

    override fun toString(): String = "SkillOperations"

    internal companion object {
        /** The active items of the skill folder [name] in [read]'s transaction: the members that its deletion must hold exactly. */
        fun members(read: Decoded, name: String): List<Item> = read.active().filter { Layout.skillOf(it.path) == name }

        /** The approved routines that Kestrel can use in [read]'s transaction, with their items, in the store's order. */
        fun routines(read: Decoded): List<Pair<Item, Routine>> =
            read.active().filter { it.kind == ItemKind.ROUTINE }.sortedWith(compareBy(CustomizationStore.ORDER) { it.path }).mapNotNull { item ->
                val revision = item.approved?.let(read::revision) ?: return@mapNotNull null
                (RoutineFormat.read(revision.content) as? RoutineRead.Used)?.let { item to it.routine }
            }
    }
}
