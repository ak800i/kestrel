package dev.kestrel.customization.learning

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.EntryUse
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.guidance.RunUse
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.DueFolder
import dev.kestrel.customization.store.EntryUsage
import dev.kestrel.customization.store.ItemUsage
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.LineSeed
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.RemovalKind
import dev.kestrel.customization.store.RemovalSummary
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.store.UseStamp
import dev.kestrel.customization.store.with
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Expiry of learned items in a verified run's record (spec 22.8.2; plan 8H, Task 5, "Changes to the design" 17 and 18). */
class ExpiryTest {
    private var now = 100 * DAY
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, MemoryRows(), { now }, { "id${++ids}" })
    private val ledger = UseLedger(store, LearningScope.FULL)
    private val operations = LearningOperations(store)

    // Kestrel's revision of [text] at [path] whose [learned] lines are learned; a new private item.
    private suspend fun learned(path: String, text: String, vararg learned: String) = store.commitKestrel(
        OwnEdit(null, path, text, null),
        Privacy.PRIVATE,
        LineOrigin.ByLine(Provenance.OWNER, learned.associateWith { LineSeed(Provenance.LEARNED) }),
    ) as ChangeResult.Done

    // The owner's own [text] at [path]: a new item, or [done]'s next revision.
    private suspend fun owner(path: String, text: String, done: ChangeResult.Done? = null) =
        store.save(OwnEdit(done?.item, path, text, done?.revision)) as ChangeResult.Done

    private suspend fun line(item: String, line: String): EntryUsage? =
        store.reading { UseRows.entries(it.tables) }.values.singleOrNull { it.item == item && it.line == UseRows.lineFingerprint(line) }

    private suspend fun text(done: ChangeResult.Done): String? = store.itemDetail(done.item)?.text

    // The store's count of verified tasks set to [count].
    private suspend fun verifiedTo(count: Long) = store.writing { write -> while (UseRows.verified(write.tables) < count) UseRows.countVerified(write.tables) }

    // Every line row of [item] (or of every item) and every item row stamped [stamp].
    private suspend fun stampAll(stamp: UseStamp, item: String? = null) = store.writing { write ->
        for ((id, usage) in UseRows.entries(write.tables)) if (item == null || usage.item == item) UseRows.putEntry(write.tables, id, usage.with(since = stamp))
        for ((id, usage) in UseRows.items(write.tables)) if (item == null || usage.of == item) UseRows.putItem(write.tables, id, usage.with(since = stamp))
    }

    // The row of line [line] of [item] stamped [stamp].
    private suspend fun stamp(item: String, line: String, stamp: UseStamp) = store.writing { write ->
        val (id, usage) = UseRows.entries(write.tables).entries.single { it.value.item == item && it.value.line == UseRows.lineFingerprint(line) }
        UseRows.putEntry(write.tables, id, usage.with(since = stamp))
    }

    // A learned row of the whole item [done], stamped [since].
    private suspend fun learnedItem(done: ChangeResult.Done, since: UseStamp) =
        store.writing { UseRows.putItem(it.tables, "u-${done.item}", ItemUsage(done.item, Provenance.LEARNED, since = since)) }

    private fun verified(
        files: List<GuidanceReference> = emptyList(),
        entries: List<EntryUse> = emptyList(),
    ) = RunUse(RunCourse.VERIFIED, files, entries, emptyList(), emptySet(), null)

    // Behaviour 1: a learned entry stays at 60 days and 19 verified tasks after its use, and at 59 days and 20 tasks; at
    // 60 days and 20 tasks, the verified record removes it by one Kestrel revision of its file, and lists its removal.
    @Test
    fun aLearnedEntryExpiresOnlyAfterSixtyDaysAndTwentyVerifiedTasks() = runTest {
        val memory = learned(MEMORY, "- tea\n- coffee\n- milk\n- water\n", "- tea", "- coffee", "- milk")
        verifiedTo(19)
        stamp(memory.item, "- tea", UseStamp(now - 60 * DAY, 1))
        stamp(memory.item, "- coffee", UseStamp(now - 59 * DAY, 0))
        stamp(memory.item, "- milk", UseStamp(now - 60 * DAY, 0))

        ledger.record(verified())

        val detail = store.itemDetail(memory.item)!!
        assertEquals("- tea\n- coffee\n- water\n", detail.text)
        assertEquals(Origin.Kestrel, detail.approved!!.origin)
        assertEquals(memory.revision, detail.previous!!.id)
        assertNull(line(memory.item, "- milk"))
        assertEquals(listOf(Provenance.LEARNED, Provenance.LEARNED), listOf("- tea", "- coffee").map { line(memory.item, it)!!.provenance })
        assertEquals(listOf(listOf(RemovalKind.ENTRY, MEMORY, "- milk", now)), operations.view().removals.map { listOf(it.kind, it.path, it.text, it.removed) })
    }

    // Behaviour 2: the owner's entries and route lines never expire, and neither does a learned entry that the owner
    // edited, whose row became his.
    @Test
    fun theOwnersEntriesAndRouteLinesNeverExpire() = runTest {
        val memory = owner(MEMORY, "- tea\n")
        val app = owner(TELEGRAM, app(TELEGRAM_APP, ROUTE_CHATS))
        val travel = learned(TRAVEL, "- Rome\n", "- Rome")
        val edited = owner(TRAVEL, "- Roma\n", travel)
        ledger.record(verified(listOf(GuidanceReference(TELEGRAM, app.revision)), listOf(EntryUse(MEMORY, memory.revision, 0))))
        assertEquals(listOf(Provenance.OWNER, Provenance.OWNER, Provenance.OWNER), listOf(line(memory.item, "- tea"), line(app.item, ROUTE_CHATS), line(travel.item, "- Roma")).map { it!!.provenance })
        stampAll(UseStamp(0, 0))
        verifiedTo(40)

        ledger.record(verified())

        assertEquals(listOf("- tea\n", app(TELEGRAM_APP, ROUTE_CHATS), "- Roma\n"), listOf(memory, app, edited).map { text(it) })
        assertEquals(emptyList<RemovalSummary>(), operations.view().removals)
    }

    // Behaviour 3: a learned route line's removal keeps its app file's privacy, its other lines and their rows.
    @Test
    fun aLearnedRouteLinesRemovalKeepsItsFilesPrivacyAndItsOtherLines() = runTest {
        val app = owner(TELEGRAM, app(TELEGRAM_APP, ROUTE_CHATS))
        val added = store.commitKestrel(
            OwnEdit(app.item, TELEGRAM, app(TELEGRAM_APP, ROUTE_CHATS, ROUTE_SAVED, ROUTE_SEARCH), app.revision),
            Privacy.INHERIT,
            LineOrigin.ByLine(Provenance.OWNER, listOf(ROUTE_SAVED, ROUTE_SEARCH).associateWith { LineSeed(Provenance.LEARNED) }),
        ) as ChangeResult.Done
        ledger.record(verified(listOf(GuidanceReference(TELEGRAM, added.revision))))
        verifiedTo(20)
        stampAll(UseStamp(now - 60 * DAY, 0), app.item)
        stamp(app.item, ROUTE_SEARCH, UseStamp(now - 10 * DAY, 0))
        val kept = listOf(ROUTE_CHATS, ROUTE_SEARCH).map { line(app.item, it)!!.provenance }

        ledger.record(verified())

        val detail = store.itemDetail(app.item)!!
        assertEquals(app(TELEGRAM_APP, ROUTE_CHATS, ROUTE_SEARCH), detail.text)
        assertFalse(detail.approved!!.private)
        assertNull(line(app.item, ROUTE_SAVED))
        assertEquals(kept, listOf(ROUTE_CHATS, ROUTE_SEARCH).map { line(app.item, it)!!.provenance })
        assertEquals(listOf(listOf(RemovalKind.ROUTE_LINE, TELEGRAM, ROUTE_SAVED)), operations.view().removals.map { listOf(it.kind, it.path, it.text) })
    }

    // Plan 8H's whole-plan review: a YAML comment "## Routes" in the app file's front matter is no heading, so a due learned
    // line under the body's "Routes" is removed, and the front matter stays byte for byte.
    @Test
    fun aDueRouteLineIsRemovedFromTheBodyWhenTheFrontMatterHoldsRoutes() = runTest {
        val text = "---\n${RouteLines.HEADING}\napplyTo: 'app:$TELEGRAM_APP'\n---\nUse the search.\n${RouteLines.HEADING}\n$ROUTE_CHATS\n$ROUTE_SAVED\n"
        val app = learned(TELEGRAM, text, ROUTE_SAVED)
        verifiedTo(20)
        stampAll(UseStamp(now - 60 * DAY, 0), app.item)

        ledger.record(verified())

        assertEquals(text.replace("$ROUTE_SAVED\n", ""), text(app))
        assertEquals(listOf(listOf(RemovalKind.ROUTE_LINE, TELEGRAM, ROUTE_SAVED)), operations.view().removals.map { listOf(it.kind, it.path, it.text) })
    }

    // Behaviour 4: a skill folder whose learned SKILL.md and routine are both due is marked with its members' revisions;
    // a folder with one member that is not due is not.
    @Test
    fun aSkillFolderIsMarkedOnlyWhenEveryLearnedMemberIsDue() = runTest {
        val photos = owner(PHOTOS, skill("photos"))
        val photosRoutine = owner(PHOTOS_ROUTINE, routine("photos"))
        val maps = owner(MAPS, skill("maps"))
        val mapsRoutine = owner(MAPS_ROUTINE, routine("maps"))
        verifiedTo(19)
        learnedItem(photos, UseStamp(now - 60 * DAY, 0))
        learnedItem(photosRoutine, UseStamp(now - 61 * DAY, 0))
        learnedItem(maps, UseStamp(now - 60 * DAY, 0))
        learnedItem(mapsRoutine, UseStamp(now - 60 * DAY, 1))

        ledger.record(verified())

        assertEquals(
            listOf("photos" to mapOf(photos.item to photos.revision, photosRoutine.item to photosRoutine.revision)),
            operations.dueFolders().map { it.name to it.shown },
        )
        assertEquals(4, store.view().items.size)
    }

    // Behaviour 5: a folder whose SKILL.md the owner edited, or to which he added a file, is never marked.
    @Test
    fun aFolderThatTheOwnerChangedIsNeverMarked() = runTest {
        val photos = owner(PHOTOS, skill("photos"))
        val maps = owner(MAPS, skill("maps"))
        owner(MAPS_NOTES, "Notes.\n")
        learnedItem(photos, UseStamp(0, 0))
        learnedItem(maps, UseStamp(0, 0))
        owner(PHOTOS, skill("photos") + "More steps.\n", photos)
        verifiedTo(40)

        ledger.record(verified())

        assertEquals(emptyList<DueFolder>(), operations.dueFolders())
    }

    // Behaviour 6: with the scope COUNTS, nothing expires and nothing is marked.
    @Test
    fun withCountsNothingExpiresAndNothingIsMarked() = runTest {
        val memory = learned(MEMORY, "- tea\n", "- tea")
        val photos = owner(PHOTOS, skill("photos"))
        learnedItem(photos, UseStamp(0, 0))
        stampAll(UseStamp(0, 0))
        verifiedTo(40)

        UseLedger(store, LearningScope.COUNTS).record(verified())

        assertEquals("- tea\n", text(memory))
        assertEquals(emptyList<DueFolder>(), operations.dueFolders())
        assertEquals(41L, store.reading { UseRows.verified(it.tables) })
    }

    // Behaviour 7: a wall time before a unit's stamp expires nothing, however many verified tasks came since.
    @Test
    fun aWallTimeBeforeAUnitsStampExpiresNothing() = runTest {
        val memory = learned(MEMORY, "- tea\n", "- tea")
        val photos = owner(PHOTOS, skill("photos"))
        learnedItem(photos, UseStamp(now + 90 * DAY, 0))
        stampAll(UseStamp(now + 90 * DAY, 0))
        verifiedTo(40)

        ledger.record(verified())

        assertEquals("- tea\n", text(memory))
        assertEquals(emptyList<DueFolder>(), operations.dueFolders())
    }

    private fun app(packageName: String, vararg routes: String) =
        "---\napplyTo: 'app:$packageName'\n---\nUse the search.\n${RouteLines.HEADING}\n${routes.joinToString("") { "$it\n" }}"

    private fun skill(name: String) = "---\nname: $name\ndescription: The $name skill.\n---\nSteps.\n"

    private fun routine(name: String) = RoutineFormat.write(Routine(name, listOf("do $name"), emptyList(), listOf(RoutineStep("back")), 1L)).decodeToString()

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
        const val MEMORY = "memory/owner.md"
        const val TRAVEL = "memory/travel.md"
        const val PHOTOS = "skills/photos/SKILL.md"
        const val PHOTOS_ROUTINE = "skills/photos/routine.json"
        const val MAPS = "skills/maps/SKILL.md"
        const val MAPS_ROUTINE = "skills/maps/routine.json"
        const val MAPS_NOTES = "skills/maps/notes.md"
        const val TELEGRAM_APP = "org.telegram.messenger"
        val TELEGRAM = RouteLines.path(TELEGRAM_APP)
        const val ROUTE_CHATS = "- open \"Chats\" → tap \"New chat\""
        const val ROUTE_SAVED = "- tap \"Saved\""
        const val ROUTE_SEARCH = "- tap \"Search\""
    }
}
