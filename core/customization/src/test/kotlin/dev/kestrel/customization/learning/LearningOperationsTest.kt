package dev.kestrel.customization.learning

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.ReplayOutcome
import dev.kestrel.agent.guidance.RoutineUse
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.guidance.RunUse
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.memory.Slot
import dev.kestrel.agent.memory.SlotType
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.guidance.StoreGuidance
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemUsage
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.LineSeed
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Review tab reads of the learning loop, and its Keep and "Turn on again" (spec 22.3.7 and 22.8.2; plan 8H, Task 3). */
class LearningOperationsTest {
    private var now = 1_000L
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, MemoryRows(), { now }, { "id${++ids}" })
    private val ledger = UseLedger(store, LearningScope.FULL)
    private val operations = LearningOperations(store)

    // Kestrel's revision of [text] at [path] whose lines of [strikes] are learned with their failed runs; a new item.
    private suspend fun learned(path: String, text: String, strikes: Map<String, Int>) = store.commitKestrel(
        OwnEdit(null, path, text, null),
        Privacy.PRIVATE,
        LineOrigin.ByLine(Provenance.OWNER, strikes.mapValues { LineSeed(Provenance.LEARNED, strikes = it.value) }),
    ) as ChangeResult.Done

    private suspend fun owner(path: String, text: String) = store.save(OwnEdit(null, path, text, null)) as ChangeResult.Done

    private suspend fun putItem(id: String, usage: ItemUsage) = store.writing { UseRows.putItem(it.tables, id, usage) }

    private suspend fun routine(routine: Routine): ChangeResult.Done {
        val path = store.skills.saveRoutine(routine)
        val item = store.view().items.single { it.path == path }
        return ChangeResult.Done(item.id, item.approved!!)
    }

    // Two failures of [routine]'s own replay at [step], which turn it off.
    private suspend fun failTwice(routine: ChangeResult.Done, path: String, step: Int) = repeat(2) {
        ledger.record(RunUse(RunCourse.OUTSIDE, emptyList(), emptyList(), emptyList(), emptySet(), RoutineUse(path, routine.revision, ReplayOutcome.FailedAtOwnStep(step))))
    }

    // Behaviour 8: "May be out of date" lists each unit at three failed runs, with its kind, path and text, in the store's
    // order of the items and then their lines' order, never one at two and never a routine; Keep sets it to none, and
    // it leaves the list.
    @Test
    fun aUnitAtThreeFailedRunsIsOutOfDateUntilKeep() = runTest {
        val app = learned(TELEGRAM, "---\nname: Telegram\napplyTo: 'app:$TELEGRAM_APP'\n---\nUse Saved Messages.\n${RouteLines.HEADING}\n$ROUTE\n", mapOf(ROUTE to 3))
        val memory = learned(MEMORY, "- tea\n- coffee\n", mapOf("- tea" to 3, "- coffee" to 2))
        val skill = owner(PHOTOS, "---\nname: photos\ndescription: Photos.\n---\nSteps.\n")
        val viber = routine(VIBER)
        putItem("file", ItemUsage(app.item, Provenance.OWNER, failedRuns = 3))
        putItem("skill", ItemUsage(skill.item, Provenance.LEARNED, failedRuns = 4))
        putItem("routine", ItemUsage(viber.item, Provenance.OWNER, failedRuns = 3))

        val listed = operations.view().outOfDate

        assertEquals(
            listOf(
                listOf(UnitKind.FILE, app.item, TELEGRAM, "Telegram", 3),
                listOf(UnitKind.ROUTE_LINE, app.item, TELEGRAM, ROUTE, 3),
                listOf(UnitKind.ENTRY, memory.item, MEMORY, "- tea", 3),
                listOf(UnitKind.SKILL, skill.item, PHOTOS, "photos", 4),
            ),
            listed.map { listOf(it.kind, it.item, it.path, it.text, it.failedRuns) },
        )
        val tea = listed[2].unit

        assertTrue(operations.keep(tea))

        assertEquals(listOf(UnitKind.FILE, UnitKind.ROUTE_LINE, UnitKind.SKILL), operations.view().outOfDate.map { it.kind })
        assertEquals(0, store.reading { UseRows.entries(it.tables) }.getValue(tea).failedRuns)
        assertFalse(operations.keep("no-such-unit"))
    }

    // Behaviour 9: a routine that is off is listed as stopped with its name and the step that failed; "Turn on again" and
    // the owner's new revision of it each clear it.
    @Test
    fun aStoppedRoutineIsListedUntilTurnOnOrTheOwnersNewRevision() = runTest {
        val viber = routine(VIBER)
        val path = store.view().items.single { it.id == viber.item }.path
        failTwice(viber, path, 4)

        assertEquals(listOf(listOf(viber.item, path, "Viber late", 4)), operations.view().stopped.map { listOf(it.item, it.path, it.name, it.step) })

        assertTrue(operations.turnOn(viber.item))

        assertEquals(emptyList<Any>(), operations.view().stopped)
        assertNull(store.reading { UseRows.itemRow(it.tables, viber.item) }!!.second.replays)
        assertFalse(operations.turnOn(viber.item))
        failTwice(viber, path, 2)
        assertEquals(listOf(2), operations.view().stopped.map { it.step })

        store.save(OwnEdit(viber.item, path, RoutineFormat.write(VIBER.copy(steps = listOf(RoutineStep("back"), RoutineStep("back")))).decodeToString(), viber.revision))

        assertEquals(emptyList<Any>(), operations.view().stopped)

        // Task 3's choice 1 (review M2): failures of the revision that ran before the owner's new one count no more, so
        // they never turn his new steps off.
        failTwice(viber, path, 3)

        assertEquals(emptyList<Any>(), operations.view().stopped)
    }

    // Behaviour 10: a command's routines leave out one that went off after its pin, and give it again once it is on.
    @Test
    fun aCommandsRoutinesLeaveOutARoutineThatWentOffAfterThePin() = runTest {
        val viber = routine(VIBER)
        val path = store.view().items.single { it.id == viber.item }.path
        val guidance = StoreGuidance(store, store.pin(), LearningScope.FULL)
        assertEquals(listOf(path), guidance.routines().map { it.path })

        failTwice(viber, path, 1)

        assertEquals(emptyList<Any>(), guidance.routines())
        assertTrue(operations.turnOn(viber.item))
        assertEquals(listOf(path), guidance.routines().map { it.path })
    }

    private companion object {
        const val MEMORY = "memory/owner.md"
        const val PHOTOS = "skills/photos/SKILL.md"
        const val TELEGRAM_APP = "org.telegram.messenger"
        val TELEGRAM = RouteLines.path(TELEGRAM_APP)
        const val ROUTE = "- open \"Chats\" → tap \"New chat\""
        val VIBER = Routine("Viber late", listOf("tell {contact} late"), listOf(Slot("contact", SlotType.CONTACT)), listOf(RoutineStep("back")), 1L)
    }
}
