package dev.kestrel.customization.learning

import dev.kestrel.agent.guidance.ReplayOutcome
import dev.kestrel.agent.guidance.RoutineUse
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.guidance.RunUse
import dev.kestrel.agent.guidance.UseRecorder
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.EntryUsage
import dev.kestrel.customization.store.Item
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.ItemLines
import dev.kestrel.customization.store.ItemState
import dev.kestrel.customization.store.ItemUsage
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.Replays
import dev.kestrel.customization.store.Revision
import dev.kestrel.customization.store.RoutineOff
import dev.kestrel.customization.store.StoreWrite
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.store.UseStamp
import dev.kestrel.customization.store.with

/**
 * The store's recorder of a run's use (spec 22.8.2 and 22.8.3; D47 and D49; plan 8H, "Changes to the design" 1, 6 to 11
 * and 24): each [record] is one transaction of [store], with no folder I/O. It stamps every row that has no stamp yet with
 * now and the count of verified tasks before its own; then a [RunCourse.VERIFIED] run counts one verified task and gives
 * each present unit a use, stamped now with the new count, and no failed runs; a [RunCourse.AGENT_FAILED] run gives each
 * present unit one failed run, a route line only where a step of the run acted in its app; [RunCourse.REPLAYED] and
 * [RunCourse.OUTSIDE] change no unit. Whatever the course, the replayed routine counts its own outcome, and two failures of
 * its own in a row turn it off ([TURNS_OFF_AT]). The run names what it used by its pinned revisions, which the store maps
 * to their items here; a unit whose item the store let go or deleted, or whose line the item's approved revision no longer
 * holds, is left out, and a unit without a row gets one, the owner's, only when its counts change. In the [LearningScope.FULL]
 * scope, a verified run's record then expires the learned units that are due ([Expiring]; plan 8H, Task 5).
 */
class UseLedger(private val store: CustomizationStore, private val scope: LearningScope) : UseRecorder {
    override suspend fun record(use: RunUse) = store.writing { write -> Recording(write, use, scope).record() }

    override fun toString(): String = "UseLedger($scope)"

    companion object {
        /** How many failures of a routine's own replay in a row turn it off (spec 22.8.2). */
        const val TURNS_OFF_AT = 2
    }
}

// One unit that a run used: a memory entry's or a route line's line of an item, or an item's own text (decision 2).
private sealed interface UsedUnit {
    data class Line(val item: String, val line: String) : UsedUnit

    data class Whole(val item: String) : UsedUnit
}

// A pinned revision whose item is still active, read once per record (review I1): the fingerprints of the entries and
// route lines that the run read ([entries], [routes]) and whether it read the item's own text ([own]), each against the
// item's approved revision now ([holds]).
private class Present(val item: Item, val revision: Revision, pinned: ItemLines.Lines, approved: ItemLines.Lines) {
    private val held: Set<String> = (approved.entries + approved.routes).map(UseRows::lineFingerprint).toSet()

    val entries: List<String> = pinned.entries.map(UseRows::lineFingerprint)

    /** The route lines that the run read and the approved revision still holds. */
    val routes: List<String> = pinned.routes.map(UseRows::lineFingerprint).filter(::holds)

    val own: Boolean = pinned.own && approved.own

    /** Whether the approved revision still holds the line with fingerprint [line]. */
    fun holds(line: String): Boolean = line in held
}

// The one transaction of a record. It reads the usage rows once ([rows]) and each revision and its units once
// ([revision], [present]), because each read of a usage row decrypts it (review I1, decision 23's bound).
private class Recording(private val write: StoreWrite, private val use: RunUse, private val scope: LearningScope) {
    private val read = write.read
    private val tables = write.tables
    private val rows = UseRows.snapshot(tables)
    private val revisions = mutableMapOf<String, Revision?>()
    private val lines = mutableMapOf<String, ItemLines.Lines>()
    private val presents = mutableMapOf<String, Present?>()

    fun record() {
        rows.stampAll(UseStamp(read.now, UseRows.verified(tables)))
        val tasks = if (use.course == RunCourse.VERIFIED) UseRows.countVerified(tables) else UseRows.verified(tables)
        val stamp = UseStamp(read.now, tasks)
        when (use.course) {
            RunCourse.VERIFIED -> for (unit in units { true }) count(unit, stamp) { it.used(stamp) }
            RunCourse.AGENT_FAILED -> for (unit in units { it in use.actedApps }) count(unit, stamp) { it.struck() }
            RunCourse.REPLAYED, RunCourse.OUTSIDE -> Unit
        }
        use.routine?.let { replay(it, stamp) }
        // Spec 22.8.2 (plan 8H, decision 17): only the full scope removes what the owner did not write, after the counts.
        if (scope == LearningScope.FULL && use.course == RunCourse.VERIFIED) Expiring(write, rows, tasks).run()
    }

    // The units that the run used, each once: the route lines of each present file whose app [acted] (decision 8) and
    // its own text, each present entry, and each present skill.
    private fun units(acted: (String) -> Boolean): Set<UsedUnit> {
        val units = linkedSetOf<UsedUnit>()
        for (file in use.files) {
            val present = present(file.revision, INSTRUCTIONS) ?: continue
            val app = RouteLines.packageOf(present.revision.path)
            if (app != null && acted(app)) present.routes.forEach { units += UsedUnit.Line(present.item.id, it) }
            if (present.own) units += UsedUnit.Whole(present.item.id)
        }
        for (entry in use.entries) {
            val present = present(entry.revision, MEMORY) ?: continue
            val line = present.entries.getOrNull(entry.index)?.takeIf(present::holds) ?: continue
            units += UsedUnit.Line(present.item.id, line)
        }
        for (skill in use.skills) present(skill.revision, SKILL)?.let { units += UsedUnit.Whole(it.item.id) }
        return units
    }

    // Pinned revision [revision] while its item is active and of one of [kinds]; null once the store let either go.
    private fun present(revision: String, kinds: Set<ItemKind>): Present? {
        val present = if (revision in presents) presents[revision] else presentOf(revision).also { presents[revision] = it }
        return present?.takeIf { it.item.kind in kinds }
    }

    // [presents]' one reading of a pinned revision, also when it finds none.
    private fun presentOf(id: String): Present? {
        val pinned = revision(id) ?: return null
        val item = read.item(pinned.item)?.takeIf { it.state == ItemState.ACTIVE } ?: return null
        val approved = item.approved?.let(::revision) ?: return null
        return Present(item, pinned, linesOf(pinned), linesOf(approved))
    }

    private fun revision(id: String): Revision? = if (id in revisions) revisions[id] else read.revision(id).also { revisions[id] = it }

    private fun linesOf(revision: Revision): ItemLines.Lines = lines.getOrPut(revision.id) { ItemLines.of(revision.path, revision.content) }

    // [unit]'s counts changed by [change]; a unit without a row gets the owner's, stamped as made now ([stamp]).
    private fun count(unit: UsedUnit, stamp: UseStamp, change: (Counts) -> Counts) = when (unit) {
        is UsedUnit.Line -> {
            val (id, usage) = rows.entry(unit.item, unit.line) ?: (write.newId() to EntryUsage(unit.item, unit.line, Provenance.OWNER, 0, 0, since = stamp))
            val counts = change(Counts(usage.uses, usage.since, usage.failedRuns))
            rows.putEntry(id, usage.with(counts.uses, counts.since, counts.failedRuns))
        }
        is UsedUnit.Whole -> {
            val (id, usage) = rows.item(unit.item) ?: (write.newId() to ItemUsage(unit.item, Provenance.OWNER, since = stamp))
            val counts = change(Counts(usage.uses, usage.since, usage.failedRuns))
            rows.putItem(id, usage.with(uses = counts.uses, since = counts.since, failedRuns = counts.failedRuns))
        }
    }

    // The replayed routine's own outcome (decision 9), counted only while the revision that ran is still its approved one,
    // so that a failure of steps that the owner has changed since never turns his new steps off.
    private fun replay(routine: RoutineUse, stamp: UseStamp) {
        val outcome = routine.outcome
        if (outcome == ReplayOutcome.NotCounted) return
        val present = present(routine.revision, ROUTINE)?.takeIf { it.item.approved == it.revision.id } ?: return
        val (id, usage) = rows.item(present.item.id) ?: (write.newId() to ItemUsage(present.item.id, Provenance.OWNER, since = stamp))
        val off = usage.replays?.off
        val next = when (outcome) {
            ReplayOutcome.Replayed -> usage.with(uses = usage.uses + 1, since = stamp, replays = off?.let { Replays(0, it) })
            is ReplayOutcome.FailedAtOwnStep -> {
                val inRow = (usage.replays?.failedInRow ?: 0) + 1
                usage.with(replays = Replays(inRow, off ?: RoutineOff(outcome.step, read.now).takeIf { inRow >= UseLedger.TURNS_OFF_AT }))
            }
            ReplayOutcome.NotCounted -> return
        }
        rows.putItem(id, next)
    }
    private companion object {
        val INSTRUCTIONS = setOf(ItemKind.INSTRUCTIONS)
        val MEMORY = setOf(ItemKind.MEMORY, ItemKind.FACTS)
        val SKILL = setOf(ItemKind.SKILL)
        val ROUTINE = setOf(ItemKind.ROUTINE)
    }
}

// A unit's counts, which a record changes.
private class Counts(val uses: Int, val since: UseStamp?, val failedRuns: Int) {
    // A successful use: one more, stamped [stamp], and no failed runs since.
    fun used(stamp: UseStamp) = Counts(uses + 1, stamp, 0)

    // One more failed run since the last successful use.
    fun struck() = Counts(uses, since, failedRuns + 1)
}
