package dev.kestrel.customization.learning

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.ReplayOutcome
import dev.kestrel.agent.guidance.RoutineUse
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.guidance.RunUse
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.customization.format.FrontMatter
import dev.kestrel.customization.format.FrontMatterRead
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.DueFolder
import dev.kestrel.customization.store.Fingerprint
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.ItemUsage
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.LineSeed
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.RemovalKind
import dev.kestrel.customization.store.RemovalLedger
import dev.kestrel.customization.store.RemovalRecord
import dev.kestrel.customization.store.RemovalSummary
import dev.kestrel.customization.store.Removals
import dev.kestrel.customization.store.SkipReason
import dev.kestrel.customization.store.StagedFile
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.store.UseStamp
import dev.kestrel.customization.store.with
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The learning loop's removals and "Put back" (spec 22.8.2 and 22.3.7; plan 8H, Task 5, "Changes to the design" 18). */
class RemovalsTest {
    private var now = 100 * DAY
    private var ids = 0
    private val rows = MemoryRows()
    private val store = testStore(CustomizationContext.Owner, rows, { now }, { "id${++ids}" })
    private val ledger = UseLedger(store, LearningScope.FULL)
    private val operations = LearningOperations(store)

    private suspend fun learned(path: String, text: String, vararg learned: String) = store.commitKestrel(
        OwnEdit(null, path, text, null),
        Privacy.PRIVATE,
        LineOrigin.ByLine(Provenance.OWNER, learned.associateWith { LineSeed(Provenance.LEARNED) }),
    ) as ChangeResult.Done

    private suspend fun owner(path: String, text: String, done: ChangeResult.Done? = null) =
        store.save(OwnEdit(done?.item, path, text, done?.revision)) as ChangeResult.Done

    private suspend fun detail(item: String) = store.itemDetail(item)

    // The verified count raised by [tasks] and every unit's row stamped [days] days ago at the count before, so that each
    // learned unit is due at the next verified record.
    private suspend fun ageAll(days: Long = 60, tasks: Long = 20) = store.writing { write ->
        val before = UseRows.verified(write.tables)
        repeat(tasks.toInt()) { UseRows.countVerified(write.tables) }
        val stamp = UseStamp(now - days * DAY, before)
        for ((id, usage) in UseRows.entries(write.tables)) UseRows.putEntry(write.tables, id, usage.with(since = stamp))
        for ((id, usage) in UseRows.items(write.tables)) UseRows.putItem(write.tables, id, usage.with(since = stamp))
    }

    private suspend fun expire() = ledger.record(RunUse(RunCourse.VERIFIED, emptyList(), emptyList(), emptyList(), emptySet(), null))

    private suspend fun learnedItem(done: ChangeResult.Done) =
        store.writing { UseRows.putItem(it.tables, "u-${done.item}", ItemUsage(done.item, Provenance.LEARNED, since = UseStamp(now, 0))) }

    // A skill folder [name] of a learned SKILL.md and routine, both due at the next verified record, then marked by it.
    private suspend fun dueFolder(name: String): List<ChangeResult.Done> {
        val files = listOf(owner("skills/$name/SKILL.md", skill(name)), owner("skills/$name/routine.json", routine(name)))
        files.forEach { learnedItem(it) }
        return files
    }

    private suspend fun removals() = operations.view().removals

    private suspend fun records() = store.reading { RemovalLedger.of(it.tables).records(now) }

    private suspend fun stamp(item: String, line: String) =
        store.reading { UseRows.entries(it.tables) }.values.single { it.item == item && it.line == UseRows.lineFingerprint(line) }.let { it.provenance to it.since?.let { s -> s.time to s.tasks } }

    // Behaviour 8: "Put back" of an entry writes it again as Kestrel's revision, learned and stamped now, and its record
    // goes; into a file that is gone, a new private file at its path; a line that the file holds already is not written
    // twice.
    @Test
    fun putBackOfAnEntryWritesItAgainLearnedAndStampedNow() = runTest {
        val memory = learned(MEMORY, "- tea\n- milk\n", "- milk")
        val travel = learned(TRAVEL, "- Rome\n", "- Rome")
        val notes = learned(NOTES, "- jazz\n", "- jazz")
        ageAll()
        expire()
        assertEquals(setOf("- milk", "- jazz", "- Rome"), removals().map { it.text }.toSet())
        val (milk, jazz, rome) = listOf("- milk", "- jazz", "- Rome").map { line -> removals().single { it.text == line } }
        owner(NOTES, "- jazz\n", ChangeResult.Done(notes.item, detail(notes.item)!!.approved!!.id))
        val renamed = owner("memory/trips.md", "", ChangeResult.Done(travel.item, detail(travel.item)!!.approved!!.id))
        assertTrue(store.delete(renamed.item, renamed.revision))
        now += DAY

        assertEquals(PutBack.Done, operations.putBack(milk.id))
        assertEquals(PutBack.Done, operations.putBack(rome.id))
        val notesBefore = detail(notes.item)!!.approved!!.id
        assertEquals(PutBack.Done, operations.putBack(jazz.id))

        val again = detail(memory.item)!!
        assertEquals("- tea\n- milk\n", again.text)
        assertEquals(Origin.Kestrel, again.approved!!.origin)
        val stamped = Provenance.LEARNED to (now to 21L)
        assertEquals(stamped, stamp(memory.item, "- milk"))
        val made = store.view().items.single { it.path == TRAVEL }
        assertEquals("- Rome\n", detail(made.id)!!.text)
        assertTrue(made.private)
        assertEquals(stamped, stamp(made.id, "- Rome"))
        assertEquals(notesBefore, detail(notes.item)!!.approved!!.id)
        assertEquals(emptyList<RemovalSummary>(), removals())
        assertEquals(PutBack.Gone, operations.putBack(milk.id))
    }

    // Task 5's review, M1: a line that its file cannot take as it is now (a memory file that Kestrel cannot use) is Refused,
    // never Gone, and its record stays, so that it can be put back later.
    @Test
    fun putBackOfALineThatItsFileCannotTakeIsRefusedAndItsRecordStays() = runTest {
        val memory = learned(MEMORY, "- tea\n- milk\n", "- milk")
        ageAll()
        expire()
        val milk = removals().single()
        owner(MEMORY, "---\napplyTo: 'planet:mars'\n---\n- tea\n", ChangeResult.Done(memory.item, detail(memory.item)!!.approved!!.id))
        val shown = detail(memory.item)!!.approved!!.id

        assertEquals(PutBack.Refused, operations.putBack(milk.id))

        assertEquals(listOf(milk.id), removals().map { it.id })
        assertEquals(shown, detail(memory.item)!!.approved!!.id)
    }

    // Plan 8H's whole-plan review: a YAML comment "## Routes" in the app file's front matter is no heading, so a route
    // line is put back under the body's "Routes", and the front matter stays byte for byte and is read as before.
    @Test
    fun putBackOfARouteLineWritesItUnderTheBodysRoutesWhenTheFrontMatterHoldsRoutes() = runTest {
        val text = "---\n${RouteLines.HEADING}\napplyTo: 'app:$TELEGRAM_APP'\n---\nUse the search.\n${RouteLines.HEADING}\n$ROUTE_CHATS\n$ROUTE_SAVED\n"
        val app = learned(TELEGRAM, text, ROUTE_SAVED)
        ageAll()
        expire()
        val saved = removals().single()
        assertEquals(text.replace("$ROUTE_SAVED\n", ""), detail(app.item)!!.text)

        assertEquals(PutBack.Done, operations.putBack(saved.id))

        val again = detail(app.item)!!.text!!
        assertEquals(text, again)
        assertTrue(FrontMatter.read(again) is FrontMatterRead.Fields)
    }

    // Behaviour 9: "Put back" of a skill makes its items again, private and learned, at their paths, and keeps the ignored
    // versions that its deletion recorded; with an active item under its folder it answers NameTaken and keeps the record.
    @Test
    fun putBackOfASkillMakesItsItemsAgainUnlessTheNameIsTaken() = runTest {
        val photos = dueFolder("photos")
        dueFolder("maps")
        ageAll()
        expire()
        val copy = "---\nname: photos\ndescription: My copy.\n---\nSteps.\n".encodeToByteArray()
        for (folder in operations.dueFolders()) {
            val fingerprints = if (folder.name == "photos") mapOf(photos[0].item to setOf(Fingerprint.of(copy))) else emptyMap()
            assertTrue(operations.removeDue(folder, fingerprints))
        }
        owner("skills/maps/SKILL.md", skill("maps"))
        val (photosRemoval, mapsRemoval) = listOf("photos", "maps").map { name -> removals().single { it.text == name } }
        now += DAY

        assertEquals(PutBack.Done, operations.putBack(photosRemoval.id))
        assertEquals(PutBack.NameTaken, operations.putBack(mapsRemoval.id))

        val back = store.view().items.filter { it.path.startsWith("skills/photos/") }
        assertEquals(listOf("skills/photos/SKILL.md", "skills/photos/routine.json"), back.map { it.path })
        assertTrue(back.all { it.private })
        assertEquals(listOf(skill("photos"), routine("photos")), back.map { detail(it.id)!!.text })
        val usages = store.reading { r -> back.map { UseRows.itemRow(r.tables, it.id)!!.second } }
        assertEquals(listOf(Provenance.LEARNED to now, Provenance.LEARNED to now), usages.map { it.provenance to it.since!!.time })
        assertEquals(listOf(SkipReason.IGNORED), store.stage("copy", listOf(StagedFile("skills/photos/SKILL.md", copy))).skipped.map { it.reason })
        assertEquals(listOf("maps"), removals().map { it.text })
    }

    // Behaviour 10: removal records go after 30 days, beyond 100 the oldest first, and when the owner deletes the item at a
    // record's path.
    @Test
    fun recordsGoAfterThirtyDaysBeyondAHundredAndWithTheOwnersDeletion() = runTest {
        learned(MEMORY, "- first\n", "- first")
        ageAll()
        expire()
        now += DAY
        val many = (1..99).map { "- fact $it" }
        learned(TRAVEL, many.joinToString("") { "$it\n" }, *many.toTypedArray())
        val last = learned(NOTES, "- last\n- kept\n", "- last")
        ageAll()
        expire()

        assertEquals(100, removals().size)
        assertFalse(removals().any { it.text == "- first" })

        assertTrue(store.delete(last.item, detail(last.item)!!.approved!!.id))
        assertEquals(99, removals().size)
        now += Removals.LIFETIME_MILLIS - 1
        assertEquals(99, removals().size)
        now += 1
        assertEquals(emptyList<RemovalSummary>(), removals())
    }

    // Behaviour 11: removeDue deletes a marked folder with the fingerprints given and records it, with its files and the
    // ignored documents, in one transaction; a folder that changed since its mark loses nothing, gets no record and is
    // unmarked.
    @Test
    fun removeDueDeletesOnlyAnUnchangedMarkedFolderAndRecordsIt() = runTest {
        val photos = dueFolder("photos")
        val maps = dueFolder("maps")
        ageAll()
        expire()
        val (marked, changed) = listOf("photos", "maps").map { name -> operations.dueFolders().single { it.name == name } }
        owner("skills/maps/SKILL.md", skill("maps") + "More.\n", maps[0])
        val copy = setOf(Fingerprint.of("copy".encodeToByteArray()))

        assertTrue(operations.removeDue(marked, mapOf(photos[0].item to copy)))
        assertFalse(operations.removeDue(changed, emptyMap()))

        assertEquals(listOf("skills/maps/SKILL.md", "skills/maps/routine.json"), store.view().items.map { it.path })
        val record = records().single()
        assertEquals(RemovalKind.SKILL, record.kind)
        assertEquals(listOf("skills/photos/SKILL.md", "skills/photos/routine.json"), record.files!!.map { it.path })
        assertArrayEquals(skill("photos").encodeToByteArray(), record.files!![0].bytes)
        assertEquals(listOf(false, false), record.files!!.map { it.private })
        assertTrue(copy.single() in record.ignored!!.getValue("skills/photos/SKILL.md"))
        assertEquals(emptyList<DueFolder>(), operations.dueFolders())
        assertNull(store.view().items.firstOrNull { it.kind == ItemKind.SKILL && it.path.startsWith("skills/photos/") })
    }

    // Review I1 of Task 5: a mark that a successful use made stale since removes nothing: the routine's replay restamped
    // it outside a verified run, so removeDue finds the folder no longer due, deletes nothing, records nothing and unmarks it.
    @Test
    fun removeDueLeavesAFolderThatAUseMadeNoLongerDue() = runTest {
        val photos = dueFolder("photos")
        ageAll()
        expire()
        val marked = operations.dueFolders().single()
        now += DAY
        val replayed = RoutineUse("skills/photos/routine.json", photos[1].revision, ReplayOutcome.Replayed)
        ledger.record(RunUse(RunCourse.REPLAYED, emptyList(), emptyList(), emptyList(), emptySet(), replayed))

        assertFalse(operations.removeDue(marked, emptyMap()))

        assertEquals(listOf("skills/photos/SKILL.md", "skills/photos/routine.json"), store.view().items.map { it.path })
        assertEquals(emptyList<RemovalRecord>(), records())
        assertEquals(emptyList<DueFolder>(), operations.dueFolders())
    }

    // Plan cln-99 (review of 8H's Task 12): the removal of a due folder reads the usage rows once in its transaction, for
    // the check of the mark's rule and for the members' rows that go with them, because each read decrypts every row.
    @Test
    fun removeDueReadsTheUsageRowsOnce() = runTest {
        dueFolder("photos")
        ageAll()
        expire()
        val marked = operations.dueFolders().single()
        rows.reads.reset()

        assertTrue(operations.removeDue(marked, emptyMap()))

        assertEquals(1, rows.reads.usageLists)
        assertEquals(emptyList<String>(), store.view().items.map { it.path })
    }

    private fun skill(name: String) = "---\nname: $name\ndescription: The $name skill.\n---\nSteps.\n"

    private fun routine(name: String) = RoutineFormat.write(Routine(name, listOf("do $name"), emptyList(), listOf(RoutineStep("back")), 1L)).decodeToString()

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
        const val MEMORY = "memory/owner.md"
        const val TRAVEL = "memory/travel.md"
        const val NOTES = "memory/notes.md"
        const val TELEGRAM_APP = "org.telegram.messenger"
        val TELEGRAM = RouteLines.path(TELEGRAM_APP)
        const val ROUTE_CHATS = "- open \"Chats\" → tap \"New chat\""
        const val ROUTE_SAVED = "- tap \"Saved\""
    }
}
