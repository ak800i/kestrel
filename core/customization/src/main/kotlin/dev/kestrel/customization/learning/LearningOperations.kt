package dev.kestrel.customization.learning

import dev.kestrel.customization.format.InstructionsRead
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.format.RoutineRead
import dev.kestrel.customization.format.SkillRead
import dev.kestrel.customization.skills.SkillOperations
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.DueFolder
import dev.kestrel.customization.store.EntryUsage
import dev.kestrel.customization.store.Item
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.ItemLines
import dev.kestrel.customization.store.ItemRead
import dev.kestrel.customization.store.RemovalKind
import dev.kestrel.customization.store.RemovalLedger
import dev.kestrel.customization.store.RemovalRecord
import dev.kestrel.customization.store.RemovalSummary
import dev.kestrel.customization.store.RemovedFile
import dev.kestrel.customization.store.Revision
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.store.removeItems
import dev.kestrel.customization.store.with

/** What a listed unit of the learning loop is (spec 22.8.2; plan 8H, decision 2), by a fixed word. */
enum class UnitKind(val wire: String) {
    ENTRY("entry"),
    ROUTE_LINE("route-line"),
    FILE("file"),
    SKILL("skill"),
}

/**
 * A unit that "May be out of date" (spec 22.8.2): its [unit] (its usage row's id, which Keep names), its [kind], its
 * [item] and that item's [path], its [text] (an entry's canonical line, [EntryText.line], which may differ from the
 * file's own writing of it; a route line as its app file writes it; a file's or a skill's name) and its failed runs since
 * its last successful use ([failedRuns]). toString prints only kinds and counts.
 */
class OutOfDate(val unit: String, val kind: UnitKind, val item: String, val path: String, val text: String, val failedRuns: Int) {
    override fun toString(): String = "OutOfDate(kind=$kind, text=${text.length} chars, failedRuns=$failedRuns)"
}

/**
 * A routine that its own replays turned off (spec 22.8.2): its [item], its `routine.json`'s [path], its [name] and the
 * [step] at which its replay failed last. toString prints only the step.
 */
class StoppedRoutine(val item: String, val path: String, val name: String, val step: Int) {
    override fun toString(): String = "StoppedRoutine(step=$step)"
}

/**
 * What the Review tab lists of the learning loop (spec 22.3.7 and 22.8.2): the units that [outOfDate], the routines that
 * [stopped], and the learning loop's [removals], oldest first, each with "Put back" (plan 8H, Task 5).
 */
class LearningView(val outOfDate: List<OutOfDate>, val stopped: List<StoppedRoutine>, val removals: List<RemovalSummary>) {
    override fun toString(): String = "LearningView(outOfDate=${outOfDate.size}, stopped=${stopped.size}, removals=${removals.size})"
}

/**
 * The learning loop's reports and the owner's answers to them (spec 22.3.7 and 22.8.2; D49; plan 8H, Tasks 3 and 5),
 * each one transaction of [store]: what "May be out of date", the stopped routines and the removals list ([view]), Keep
 * ([keep]), "Turn on again" ([turnOn]) and "Put back" ([putBack]); and the removal of a skill folder that expiry marked
 * ([dueFolders], [removeDue]), which `:app` runs after the command's end inside the folder's lock. A routine is never
 * listed as out of date: its own rule turns it off.
 */
class LearningOperations(private val store: CustomizationStore) {
    /**
     * The units at [MAY_BE_OUT_OF_DATE_AT] failed runs or more, in the store's order of their items and then their lines'
     * order, an item's own unit before its lines, and the routines that are off, in the store's order; only active items'
     * units and lines that their approved revisions hold.
     */
    suspend fun view(): LearningView = store.reading { read ->
        val entries = UseRows.entries(read.tables).entries.groupBy { it.value.item }
        val items = UseRows.items(read.tables).entries.associate { it.value.of to (it.key to it.value) }
        val outOfDate = mutableListOf<OutOfDate>()
        val stopped = mutableListOf<StoppedRoutine>()
        for (item in read.active().sortedWith(compareBy(CustomizationStore.ORDER) { it.path })) {
            val approved = item.approved?.let(read::revision) ?: continue
            val own = items[item.id]
            if (item.kind == ItemKind.ROUTINE) {
                own?.second?.replays?.off?.let { stopped += StoppedRoutine(item.id, item.path, routineName(item, approved), it.step) }
                continue
            }
            val kind = wholeKind(item.kind)
            if (own != null && kind != null && own.second.failedRuns >= MAY_BE_OUT_OF_DATE_AT) {
                outOfDate += OutOfDate(own.first, kind, item.id, item.path, name(item, approved), own.second.failedRuns)
            }
            outOfDate += lines(item, approved, entries[item.id].orEmpty().map { it.key to it.value })
        }
        LearningView(outOfDate, stopped, RemovalLedger.of(read.tables).records(read.now).map(RemovalRecord::summary))
    }

    /** Keep (spec 22.8.2): unit [unit]'s failed runs go back to none; false when no usage row has that id. */
    suspend fun keep(unit: String): Boolean = store.writing { write ->
        val tables = write.tables
        UseRows.entries(tables)[unit]?.let { UseRows.putEntry(tables, unit, it.with(failedRuns = 0)) }
            ?: UseRows.items(tables)[unit]?.let { UseRows.putItem(tables, unit, it.with(failedRuns = 0)) }
            ?: return@writing false
        true
    }

    /** "Turn on again" (spec 22.8.2): routine [item]'s own failures and its off state go; false when it was not off. */
    suspend fun turnOn(item: String): Boolean = store.writing { write ->
        val (id, usage) = UseRows.itemRow(write.tables, item)?.takeIf { it.second.replays?.off != null } ?: return@writing false
        UseRows.putItem(write.tables, id, usage.with(replays = null))
        true
    }

    /** The skill folders that expiry marked as due (plan 8H, decision 18), each with its members at the revisions that the mark saw. */
    suspend fun dueFolders(): List<DueFolder> = store.reading { RemovalLedger.of(it.tables).marks() }

    /**
     * Removes the due skill folder [folder] (spec 22.8.2; plan 8H, decision 18) by the store's one deletion, with
     * [fingerprints], the folder's documents to keep as ignored by item, and records the removal with the members' files
     * and the versions that the deletion kept as ignored, all in one transaction; only while [folder] is still marked and
     * its active members are exactly its marked ones at their marked revisions. It unmarks [folder] either way. Returns
     * whether it removed it.
     */
    suspend fun removeDue(folder: DueFolder, fingerprints: Map<String, Set<String>>): Boolean = store.writing { write ->
        val read = write.read
        val ledger = RemovalLedger.of(write.tables)
        val marked = folder in ledger.marks()
        ledger.unmark(folder.name)
        if (!marked) return@writing false
        // Review I1 of Task 5: a use since the mark (a replay, or a record outside the full scope, which marks nothing)
        // may have made the folder no longer due, so its removal checks the mark's rule again, now.
        val active = SkillOperations.members(read, folder.name)
        val usages = UseRows.items(write.tables).values.associateBy { it.of }
        if (!Expiry.dueFolder(active, usages::get, read.now, UseRows.verified(write.tables))) return@writing false
        val files = folder.shown.keys.mapNotNull { id -> read.item(id)?.let { item -> write.approvedOf(item)?.let { item to it } } }
            .sortedWith(compareBy(CustomizationStore.ORDER) { it.first.path })
        val members = active.map { it.id }.toSet()
        val ignored = write.removeItems(folder.shown, members, fingerprints) ?: return@writing false
        val item = files.firstOrNull { it.first.kind == ItemKind.SKILL }?.first?.id ?: folder.shown.keys.first()
        val removed = files.map { (member, approved) -> RemovedFile(member.path, approved.content, approved.private) }
        ledger.add(listOf(RemovalRecord(write.newId(), RemovalKind.SKILL, item, Layout.skillPath(folder.name), null, removed, ignored, read.now)), read.now)
        true
    }

    /**
     * "Put back" of removal [removal] (spec 22.8.2; plan 8H, decision 18): see [PuttingBack] and [PutBack].
     */
    suspend fun putBack(removal: String): PutBack = store.writing { PuttingBack(it).putBack(removal) }

    // [item]'s lines at [MAY_BE_OUT_OF_DATE_AT] failed runs or more, in the order of its approved revision's units.
    private fun lines(item: Item, approved: Revision, rows: List<Pair<String, EntryUsage>>): List<OutOfDate> {
        val kind = when (item.kind) {
            ItemKind.MEMORY, ItemKind.FACTS -> UnitKind.ENTRY
            ItemKind.INSTRUCTIONS -> UnitKind.ROUTE_LINE
            else -> return emptyList()
        }
        val due = rows.filter { it.second.failedRuns >= MAY_BE_OUT_OF_DATE_AT }.associateBy { it.second.line }
        if (due.isEmpty()) return emptyList()
        val units = ItemLines.of(approved.path, approved.content).let { it.entries + it.routes }
        return units.distinctBy(UseRows::lineFingerprint).mapNotNull { line ->
            val (id, usage) = due[UseRows.lineFingerprint(line)] ?: return@mapNotNull null
            OutOfDate(id, kind, item.id, item.path, line, usage.failedRuns)
        }
    }

    override fun toString(): String = "LearningOperations"

    companion object {
        /** How many failed runs since a unit's last successful use list it as "May be out of date" (spec 22.8.2). */
        const val MAY_BE_OUT_OF_DATE_AT = 3

        // The kind of an item's own unit: an instructions file's text, or a skill's SKILL.md; a routine has its own rule.
        private fun wholeKind(kind: ItemKind): UnitKind? = when (kind) {
            ItemKind.INSTRUCTIONS -> UnitKind.FILE
            ItemKind.SKILL -> UnitKind.SKILL
            else -> null
        }

        // The name that the screen shows of a file or a skill: its own, or else its path's.
        private fun name(item: Item, approved: Revision): String = when (val read = ItemRead.of(item.path, approved.content)) {
            is ItemRead.Instructions -> (read.read as? InstructionsRead.Used)?.name
            is ItemRead.Skill -> (read.read as? SkillRead.Used)?.head?.name
            else -> null
        } ?: Layout.skillOf(item.path) ?: item.path.substringAfterLast('/')

        // A routine's name, or else its skill folder's.
        private fun routineName(item: Item, approved: Revision): String =
            (RoutineFormat.read(approved.content) as? RoutineRead.Used)?.routine?.name ?: Layout.skillOf(item.path) ?: item.path
    }
}
