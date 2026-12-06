package dev.kestrel.customization.learning

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.EntryUse
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.guidance.NoLearning
import dev.kestrel.agent.guidance.NoUses
import dev.kestrel.agent.guidance.ReplayOutcome
import dev.kestrel.agent.guidance.RoutineUse
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.guidance.RunUse
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.memory.Slot
import dev.kestrel.agent.memory.SlotType
import dev.kestrel.customization.guidance.StoreGuidance
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.routes.SuggestionDesk
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.CustomizationTables
import dev.kestrel.customization.store.EntryUsage
import dev.kestrel.customization.store.ItemUsage
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.LineSeed
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.RevisionRow
import dev.kestrel.customization.store.UsageRow
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.store.UseStamp
import dev.kestrel.customization.testing.MemoryRows
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A run's use in the store (spec 22.8.2 and 22.8.3; plan 8H, Task 3, "Changes to the design" 1, 6 to 11 and 24): [UseLedger]. */
class UseLedgerTest {
    private val rows = MemoryRows()
    private val counting = CountingRows(rows)
    private var now = 1_000L
    private var ids = 0
    private val store = CustomizationStore(CustomizationContext.Owner, counting, { now }, { "id${++ids}" })
    private val ledger = UseLedger(store, LearningScope.FULL)

    // Kestrel's revision of [text] at [path] whose [learned] lines are learned with [strikes]; a new item.
    private suspend fun learned(path: String, text: String, vararg learned: String, strikes: Int = 0) = store.commitKestrel(
        OwnEdit(null, path, text, null),
        Privacy.PRIVATE,
        LineOrigin.ByLine(Provenance.OWNER, learned.associateWith { LineSeed(Provenance.LEARNED, strikes = strikes) }),
    ) as ChangeResult.Done

    // The owner's own [text] at [path]: a new item, or [done]'s next revision.
    private suspend fun owner(path: String, text: String, done: ChangeResult.Done? = null) =
        store.save(OwnEdit(done?.item, path, text, done?.revision)) as ChangeResult.Done

    private fun ref(path: String, done: ChangeResult.Done) = GuidanceReference(path, done.revision)

    private fun use(
        course: RunCourse,
        files: List<GuidanceReference> = emptyList(),
        entries: List<EntryUse> = emptyList(),
        skills: List<GuidanceReference> = emptyList(),
        acted: Set<String> = emptySet(),
        routine: RoutineUse? = null,
    ) = RunUse(course, files, entries, skills, acted, routine)

    private suspend fun line(item: String, line: String): EntryUsage? =
        store.reading { UseRows.entries(it.tables) }.values.singleOrNull { it.item == item && it.line == UseRows.lineFingerprint(line) }

    private suspend fun whole(item: String): ItemUsage? = store.reading { UseRows.itemRow(it.tables, item) }?.second

    private suspend fun verified(): Long = store.reading { UseRows.verified(it.tables) }

    private suspend fun putItem(id: String, usage: ItemUsage) = store.writing { UseRows.putItem(it.tables, id, usage) }

    // A usage's counts as one value: its uses, its stamp's time and tasks, and its failed runs.
    private fun counts(usage: EntryUsage?) = usage?.let { listOf(it.uses.toLong(), it.since?.time, it.since?.tasks, it.failedRuns.toLong()) }

    private fun counts(usage: ItemUsage?) = usage?.let { listOf(it.uses.toLong(), it.since?.time, it.since?.tasks, it.failedRuns.toLong()) }

    private fun stamp(stamp: UseStamp?) = stamp?.let { listOf(it.time, it.tasks) }

    private suspend fun usagePayloads() = rows.read { tables -> tables.usages().associate { it.id to it.payload!!.toList() } }

    // Behaviour 1: a verified run counts one verified task, and each present unit has one use, stamped now with the new
    // count, and no failed runs, also one that had some.
    @Test
    fun aVerifiedRunGivesEachPresentUnitAUseAndClearsItsFailedRuns() = runTest {
        val memory = learned(MEMORY, "- tea\n", "- tea", strikes = 2)
        val app = learned(TELEGRAM, app(TELEGRAM_APP, "Use Saved Messages.\n", ROUTE_CHATS), ROUTE_CHATS, strikes = 1)
        val skill = owner(PHOTOS, skill("photos"))
        putItem("s", ItemUsage(skill.item, Provenance.OWNER, failedRuns = 2, since = UseStamp(500L, 0)))
        now = 7_000L

        ledger.record(use(RunCourse.VERIFIED, files = listOf(ref(TELEGRAM, app)), entries = listOf(EntryUse(MEMORY, memory.revision, 0)), skills = listOf(ref(PHOTOS, skill))))

        assertEquals(1L, verified())
        val used = listOf(1L, 7_000L, 1L, 0L)
        assertEquals(used, counts(line(memory.item, "- tea")))
        assertEquals(used, counts(line(app.item, ROUTE_CHATS)))
        assertEquals(used, counts(whole(app.item)))
        assertEquals(used, counts(whole(skill.item)))
        assertEquals(Provenance.OWNER, whole(app.item)!!.provenance)
    }

    // Behaviour 2: a run that failed by the agent's own course strikes each present entry, file unit and skill, and the
    // route lines of a present file only when a step acted in its app; the verified count stays.
    @Test
    fun anAgentFailedRunStrikesThePresentUnitsAndOnlyTheRouteLinesOfAnAppWhereItActed() = runTest {
        val memory = learned(MEMORY, "- tea\n", "- tea")
        val telegram = learned(TELEGRAM, app(TELEGRAM_APP, "Use Saved Messages.\n", ROUTE_CHATS), ROUTE_CHATS)
        val settings = learned(SETTINGS, app(SETTINGS_APP, "Wi-Fi is under Network.\n", ROUTE_WIFI), ROUTE_WIFI)
        val skill = owner(PHOTOS, skill("photos"))

        ledger.record(
            use(
                RunCourse.AGENT_FAILED,
                files = listOf(ref(TELEGRAM, telegram), ref(SETTINGS, settings)),
                entries = listOf(EntryUse(MEMORY, memory.revision, 0)),
                skills = listOf(ref(PHOTOS, skill)),
                acted = setOf(TELEGRAM_APP),
            ),
        )

        assertEquals(1, line(memory.item, "- tea")!!.failedRuns)
        assertEquals(1, line(telegram.item, ROUTE_CHATS)!!.failedRuns)
        assertEquals(0, line(settings.item, ROUTE_WIFI)!!.failedRuns)
        assertEquals(listOf(1, 1, 1), listOf(telegram, settings, skill).map { whole(it.item)!!.failedRuns })
        assertEquals(0, line(memory.item, "- tea")!!.uses)
        assertEquals(0L, verified())
    }

    // Behaviour 3: a run that ended outside the agent's course changes no unit and no count; a replay that finished the
    // task changes only its routine.
    @Test
    fun anOutsideRunChangesNothingAndAReplayedRunOnlyItsRoutine() = runTest {
        val memory = learned(MEMORY, "- tea\n", "- tea", strikes = 1)
        val app = learned(TELEGRAM, app(TELEGRAM_APP, "Use Saved Messages.\n", ROUTE_CHATS), ROUTE_CHATS)
        val skill = owner(PHOTOS, skill("photos"))
        putItem("s", ItemUsage(skill.item, Provenance.OWNER, failedRuns = 1, since = UseStamp(500L, 0)))
        val routine = routine(VIBER)
        val present = use(RunCourse.OUTSIDE, listOf(ref(TELEGRAM, app)), listOf(EntryUse(MEMORY, memory.revision, 0)), listOf(ref(PHOTOS, skill)), setOf(TELEGRAM_APP))
        val before = usagePayloads()

        ledger.record(present)
        assertEquals(before, usagePayloads())

        val replayed = RoutineUse(pathOf(routine), routine.revision, ReplayOutcome.Replayed)
        ledger.record(use(RunCourse.REPLAYED, present.files, present.entries, present.skills, present.actedApps, replayed))

        val (routineId, routineUsage) = store.reading { UseRows.itemRow(it.tables, routine.item) }!!
        assertEquals(before, usagePayloads() - routineId)
        assertEquals(1, routineUsage.uses)
        assertEquals(0L, verified())
    }

    // Behaviour 4: two failures of a routine's own replay in a row turn it off with the second's step; a successful
    // replay between them starts the count again, and a replay that was not counted changes nothing.
    @Test
    fun twoOwnFailuresInARowTurnARoutineOffAndOnlyASuccessfulReplayBreaksTheRow() = runTest {
        val broken = routine(VIBER)
        val healed = routine(VIBER.copy(name = "Telegram late"))
        val paused = routine(VIBER.copy(name = "Signal late"))

        replays(broken, ReplayOutcome.FailedAtOwnStep(2), ReplayOutcome.FailedAtOwnStep(4))
        replays(healed, ReplayOutcome.FailedAtOwnStep(2), ReplayOutcome.Replayed, ReplayOutcome.FailedAtOwnStep(4))
        replays(paused, ReplayOutcome.FailedAtOwnStep(2), ReplayOutcome.NotCounted, ReplayOutcome.FailedAtOwnStep(3))

        assertEquals(4, whole(broken.item)!!.replays!!.off!!.step)
        assertEquals(1, whole(healed.item)!!.replays!!.failedInRow)
        assertNull(whole(healed.item)!!.replays!!.off)
        assertEquals(3, whole(paused.item)!!.replays!!.off!!.step)
    }

    // Behaviour 5: the owner's entry without a row gets one, his, only when its counts change; an entry whose line left
    // the item's approved revision since the pin gets none.
    @Test
    fun anEntryGetsTheOwnersRowOnlyWhenItsCountsChangeAndNoneOnceItsLineLeft() = runTest {
        val memory = owner(MEMORY, "- tea\n- coffee\n")
        val travel = owner(TRAVEL, "- Rome\n- Paris\n")
        val tea = EntryUse(MEMORY, memory.revision, 0)

        ledger.record(use(RunCourse.OUTSIDE, entries = listOf(tea)))
        assertNull(line(memory.item, "- tea"))

        ledger.record(use(RunCourse.VERIFIED, entries = listOf(tea)))
        assertEquals(Provenance.OWNER to 1, line(memory.item, "- tea")!!.let { it.provenance to it.uses })
        assertNull(line(memory.item, "- coffee"))

        owner(TRAVEL, "- Paris\n", travel)
        ledger.record(use(RunCourse.VERIFIED, entries = listOf(EntryUse(TRAVEL, travel.revision, 0))))

        assertNull(line(travel.item, "- Rome"))
        assertEquals(2L, verified())
    }

    // Behaviour 6: a use of a revision that the store no longer has, or whose item was deleted, changes nothing of it,
    // and the rest of the run still counts.
    @Test
    fun aGoneRevisionOrADeletedItemIsLeftOutAndTheRestCounts() = runTest {
        val memory = learned(MEMORY, "- tea\n", "- tea")
        val travel = learned(TRAVEL, "- Rome\n", "- Rome")
        val skill = owner(PHOTOS, skill("photos"))
        assertTrue(store.delete(travel.item, travel.revision))
        assertTrue(store.delete(skill.item, skill.revision))

        ledger.record(
            use(
                RunCourse.VERIFIED,
                files = listOf(GuidanceReference(TELEGRAM, "no-such-revision")),
                entries = listOf(EntryUse(MEMORY, memory.revision, 0), EntryUse(TRAVEL, travel.revision, 0), EntryUse(MEMORY, "gone", 0)),
                skills = listOf(ref(PHOTOS, skill)),
            ),
        )

        assertEquals(1, line(memory.item, "- tea")!!.uses)
        assertNull(line(travel.item, "- Rome"))
        assertNull(whole(skill.item))
        assertEquals(1, store.reading { UseRows.entries(it.tables) }.size)
        assertEquals(1L, verified())
    }

    // Behaviour 7: the first record stamps every unstamped row of the store, 8E's included, with now and the count
    // before its own; a later record leaves the stamp of a unit that it does not use as it was.
    @Test
    fun theFirstRecordStampsEveryUnstampedRowAndALaterOneOnlyTheUnitsThatItUses() = runTest {
        val memory = owner(MEMORY, "- tea\n- coffee\n")
        val skill = owner(PHOTOS, skill("photos"))
        store.writing { write ->
            UseRows.putEntry(write.tables, "route", EntryUsage("app", UseRows.lineFingerprint(ROUTE_CHATS), Provenance.LEARNED, 1, 0))
            UseRows.putItem(write.tables, "s", ItemUsage(skill.item, Provenance.LEARNED))
            repeat(4) { UseRows.countVerified(write.tables) }
        }
        now = 9_000L

        ledger.record(use(RunCourse.VERIFIED, entries = listOf(EntryUse(MEMORY, memory.revision, 1))))

        val first = listOf(9_000L, 4L)
        assertEquals(listOf(first, first), store.reading { listOf(UseRows.entries(it.tables)["route"]!!.since, UseRows.items(it.tables)["s"]!!.since) }.map(::stamp))
        now = 12_000L

        ledger.record(use(RunCourse.VERIFIED, entries = listOf(EntryUse(MEMORY, memory.revision, 0))))

        assertEquals(first, stamp(whole(skill.item)!!.since))
        assertEquals(listOf(12_000L, 6L), stamp(line(memory.item, "- tea")!!.since))
        assertEquals(listOf(9_000L, 5L), stamp(line(memory.item, "- coffee")!!.since))
    }

    // Behaviour 11: the scope of a context decides its guidance's recorder and learning: OFF has neither, COUNTS only
    // the recorder, FULL both (plan 8H, "Changes to the design" 17).
    @Test
    fun aGuidancesRecorderAndLearningFollowItsScope() = runTest {
        val pin = store.pin()

        val (off, counts, full) = listOf(LearningScope.OFF, LearningScope.COUNTS, LearningScope.FULL).map { StoreGuidance(store, pin, it) }

        assertSame(NoUses, off.uses)
        assertSame(NoLearning, off.learning)
        assertTrue(counts.uses is UseLedger)
        assertSame(NoLearning, counts.learning)
        assertTrue(full.uses is UseLedger)
        assertTrue(full.learning is SuggestionDesk)
    }

    // Behaviour 12 (spec 22.8.2's test): a run that worked in the messenger and Settings and then failed by its own course,
    // with a third app's file present where it took no step, a skill and an always-on note: the two apps' route lines, the
    // skill and the note have one failed run, the third app's lines none, nothing is removed and no routine is off; a
    // verified run that used the messenger's file and the skill then clears theirs and leaves Settings' at one.
    @Test
    fun aMultiAppRunCountsOnlyWhatItUsedAndALaterVerifiedRunClearsOnlyWhatThatUsed() = runTest {
        val note = learned(MEMORY, "$NOTE\n", NOTE)
        val telegram = learned(TELEGRAM, app(TELEGRAM_APP, "", ROUTE_CHATS), ROUTE_CHATS)
        val settings = learned(SETTINGS, app(SETTINGS_APP, "", ROUTE_WIFI), ROUTE_WIFI)
        val maps = learned(MAPS, app(MAPS_APP, "", ROUTE_SAVED), ROUTE_SAVED)
        val skill = owner(PHOTOS, skill("photos"))
        val routine = routine(VIBER)
        val items = store.view().items.size
        val apps = listOf(ref(TELEGRAM, telegram), ref(SETTINGS, settings), ref(MAPS, maps))

        ledger.record(use(RunCourse.AGENT_FAILED, apps, listOf(EntryUse(MEMORY, note.revision, 0)), listOf(ref(PHOTOS, skill)), setOf(TELEGRAM_APP, SETTINGS_APP)))

        val routes = listOf(telegram to ROUTE_CHATS, settings to ROUTE_WIFI, maps to ROUTE_SAVED)
        assertEquals(listOf(1, 1, 0), routes.map { (done, route) -> line(done.item, route)!!.failedRuns })
        assertEquals(1, whole(skill.item)!!.failedRuns)
        assertEquals(1, line(note.item, NOTE)!!.failedRuns)
        assertEquals(items, store.view().items.size)
        assertNull(whole(routine.item))

        ledger.record(use(RunCourse.VERIFIED, files = listOf(ref(TELEGRAM, telegram)), skills = listOf(ref(PHOTOS, skill)), acted = setOf(TELEGRAM_APP)))

        assertEquals(listOf(0, 1), listOf(line(telegram.item, ROUTE_CHATS), line(settings.item, ROUTE_WIFI)).map { it!!.failedRuns })
        assertEquals(0, whole(skill.item)!!.failedRuns)
    }

    // Behaviour 13 (decision 24): a heading and a paragraph between a memory file's entries change no entry's position, so
    // an entry's use reaches its own row.
    @Test
    fun anEntrysUseReachesItsOwnRowPastAHeadingAndAParagraph() = runTest {
        val memory = learned(MEMORY, "- first\n\n## Work\nSome words of my own.\n- second\n- third\n", "- first", "- second", "- third")

        ledger.record(use(RunCourse.VERIFIED, entries = listOf(EntryUse(MEMORY, memory.revision, 1))))

        assertEquals(listOf(0, 1, 0), listOf("- first", "- second", "- third").map { line(memory.item, it)!!.uses })
    }

    // Review I1 (decision 23's bound): a record reads the usage rows once and each revision that the run names once,
    // however many units of it the run used, because each usage row's read decrypts it and each revision's read parses it.
    @Test
    fun aRecordReadsTheUsageRowsOnceAndEachRevisionOnce() = runTest {
        val entries = (1..30).map { "- fact $it" }
        val routes = (1..5).map { "- tap \"Item $it\"" }
        val memory = learned(MEMORY, entries.joinToString("") { "$it\n" }, *entries.toTypedArray())
        val app = learned(TELEGRAM, app(TELEGRAM_APP, "Use Saved Messages.\n", *routes.toTypedArray()), *routes.toTypedArray())
        val skill = owner(PHOTOS, skill("photos"))
        val routine = routine(VIBER)
        val replayed = RoutineUse(pathOf(routine), routine.revision, ReplayOutcome.Replayed)
        counting.reset()

        ledger.record(use(RunCourse.VERIFIED, listOf(ref(TELEGRAM, app)), entries.indices.map { EntryUse(MEMORY, memory.revision, it) }, listOf(ref(PHOTOS, skill)), setOf(TELEGRAM_APP), replayed))

        assertEquals(1, counting.usageReads)
        assertEquals(listOf(app.revision, memory.revision, routine.revision, skill.revision).sorted(), counting.revisionReads.sorted())
        assertEquals(30, store.reading { UseRows.entries(it.tables) }.values.count { it.item == memory.item && it.uses == 1 })
    }

    // Plan 8H, Task 6, behaviour 4 (spec 22.6.2; "Changes to the design" 11): the guidance gives a skill's and an on-demand
    // instructions file's last successful use from their usage, the time of the stamp of a use, and null for one never used,
    // also when its row was stamped without a use.
    @Test
    fun theGuidanceGivesTheLastSuccessfulUseOfASkillAndAnOnDemandFile() = runTest {
        val photos = owner(PHOTOS, skill("photos"))
        val maps = owner(MAPS_SKILL, skill("maps"))
        val trips = owner(TRIPS, onDemand("How the owner books trips."))
        owner(VISAS, onDemand("Visas."))
        putItem("m", ItemUsage(maps.item, Provenance.OWNER, since = UseStamp(500L, 0), failedRuns = 1))
        now = 7_000L
        ledger.record(use(RunCourse.VERIFIED, files = listOf(ref(TRIPS, trips)), skills = listOf(ref(PHOTOS, photos))))
        now = 9_000L

        val guidance = StoreGuidance(store, store.pin(), LearningScope.FULL)

        assertEquals(mapOf(MAPS_SKILL to null, PHOTOS to 7_000L), guidance.skills().associate { it.path to it.lastUse })
        assertEquals(mapOf(TRIPS to 7_000L, VISAS to null), guidance.instructions().associate { it.path to it.lastUse })
    }

    // [routine]'s routine.json, saved as "save that as" saves it.
    private suspend fun routine(routine: Routine): ChangeResult.Done {
        val path = store.skills.saveRoutine(routine)
        val item = store.view().items.single { it.path == path }
        return ChangeResult.Done(item.id, item.approved!!)
    }

    private suspend fun pathOf(done: ChangeResult.Done): String = store.view().items.single { it.id == done.item }.path

    // A run for each of [outcomes] that replayed [routine], each ending outside the agent's course.
    private suspend fun replays(routine: ChangeResult.Done, vararg outcomes: ReplayOutcome) {
        val path = pathOf(routine)
        for (outcome in outcomes) ledger.record(use(RunCourse.OUTSIDE, routine = RoutineUse(path, routine.revision, outcome)))
    }

    // The store's rows, counting a write's reads of every usage row and of each revision (review I1).
    private class CountingRows(private val rows: MemoryRows) : CustomizationRows by rows {
        var usageReads = 0
            private set
        val revisionReads = mutableListOf<String>()

        fun reset() {
            usageReads = 0
            revisionReads.clear()
        }

        override suspend fun <T> write(block: (CustomizationTables) -> T): T = rows.write { tables ->
            block(
                object : CustomizationTables by tables {
                    override fun usages(): List<UsageRow> = tables.usages().also { usageReads++ }

                    override fun revision(id: String): RevisionRow? = tables.revision(id).also { revisionReads += id }
                },
            )
        }
    }

    private fun app(packageName: String, own: String, vararg routes: String) =
        "---\napplyTo: 'app:$packageName'\n---\n$own${RouteLines.HEADING}\n${routes.joinToString("") { "$it\n" }}"

    private fun skill(name: String) = "---\nname: $name\ndescription: The $name skill.\n---\nSteps.\n"

    private fun onDemand(description: String) = "---\ndescription: $description\n---\nBook with Ana.\n"

    private companion object {
        const val MEMORY = "memory/owner.md"
        const val TRAVEL = "memory/travel.md"
        const val PHOTOS = "skills/photos/SKILL.md"
        const val MAPS_SKILL = "skills/maps/SKILL.md"
        const val TRIPS = "instructions/trips.instructions.md"
        const val VISAS = "instructions/visas.instructions.md"
        const val TELEGRAM_APP = "org.telegram.messenger"
        const val SETTINGS_APP = "com.android.settings"
        const val MAPS_APP = "com.google.android.apps.maps"
        val TELEGRAM = RouteLines.path(TELEGRAM_APP)
        val SETTINGS = RouteLines.path(SETTINGS_APP)
        val MAPS = RouteLines.path(MAPS_APP)
        const val NOTE = "- Ana → contact Ana Petrović"
        const val ROUTE_CHATS = "- open \"Chats\" → tap \"New chat\""
        const val ROUTE_WIFI = "- tap \"Network\" → tap \"Wi-Fi\""
        const val ROUTE_SAVED = "- tap \"Saved\""
        val VIBER = Routine("Viber late", listOf("tell {contact} late"), listOf(Slot("contact", SlotType.CONTACT)), listOf(RoutineStep("back")), 1L)
    }
}
