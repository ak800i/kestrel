package dev.kestrel.customization.conversion

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.gate.WriteGate
import dev.kestrel.customization.store.Decoded
import dev.kestrel.customization.store.ItemUsage
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.Replays
import dev.kestrel.customization.store.RoutineOff
import dev.kestrel.customization.store.StoreWrite
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import dev.kestrel.screen.model.Region
import dev.kestrel.screen.model.Signature
import dev.kestrel.screen.model.SignaturePart
import dev.kestrel.screen.model.WindowKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one-time repair of the routines that a build converted or saved before Kestrel's snapshots waited for a screen
 * (design spec 9.2 and 22.5.6; review of 8153c660, important 2): only what [Routine.withoutScreensBetween] drops changes,
 * in one transaction with its marker, once.
 */
class RoutineScreensRepairTest {
    private val rows = MemoryRows()
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, rows, { 1_000L }, { "s${++ids}" })
    private val repair = RoutineScreensRepair(rows, { 2_000L }, { "r${++ids}" })

    private fun screen(view: String) = Signature("dev.kestrel.testapp", 7, WindowKind.APPLICATION, listOf(SignaturePart("android.widget.Button", view, Region.TOP, 1)))

    private val noApp = Signature(null, null, null, emptyList())

    private fun routine(name: String, vararg steps: RoutineStep) = Routine(name, listOf("run the $name"), emptyList(), steps.toList(), created = 3)

    // What a build of plan 8F converted from 1.1.0: the tap's screen after it and the next step's screen before it are the
    // window list between two screens.
    private val raced = routine(
        "Upgrade views",
        RoutineStep("open_app", after = screen("views")),
        RoutineStep("tap", key = "views", before = screen("views"), after = noApp),
        RoutineStep("open_app", before = noApp, after = screen("send")),
    )

    // A routine with a real screen without an app, which no repair touches.
    private val shade = routine("Shade", RoutineStep("wait", before = screen("views"), after = noApp))

    // The routines as such a build stored them: private items of the conversion's origin, with the raced one's replays
    // counted (one failure in a row, and turned off at its step 2).
    private suspend fun converted(): Pair<String, String> {
        rows.converting { tables, _ ->
            val write = StoreWrite(Decoded(tables, 1_000L), { "c${++ids}" }, WriteGate())
            for ((path, routine) in listOf(RACED to raced, SHADE to shade)) {
                write.commit(null, path, RoutineFormat.write(routine), Origin.Conversion("routines"), Privacy.PRIVATE, LineOrigin.OWNER)
            }
        }
        val items = store.view().items.associate { it.path to it.id }
        rows.converting { tables, _ -> UseRows.putItem(tables, "u1", ItemUsage(items.getValue(RACED), Provenance.OWNER, replays = Replays(1, RoutineOff(2, 1_500L)))) }
        return items.getValue(RACED) to items.getValue(SHADE)
    }

    private suspend fun approved(path: String) = store.view().items.first { it.path == path }.let { store.itemDetail(it.id)!!.approved!! }

    @Test
    fun theRacedScreensGoOnceAndNothingElseOfAnyRoutineChanges() = runTest {
        val (racedItem, _) = converted()
        val shadeRevision = approved(SHADE).id
        val usage = store.reading { UseRows.itemRow(it.tables, racedItem) }!!.second

        assertEquals(RepairOutcome.Repaired(checked = 2, repaired = 1), repair.run())

        val repaired = approved(RACED)
        assertArrayEquals(RoutineFormat.write(raced.withoutScreensBetween()), repaired.content)
        assertTrue(repaired.private)
        assertEquals(Origin.Conversion(RoutineScreensRepair.WIRE), repaired.origin)
        assertEquals(shadeRevision, approved(SHADE).id)
        // The routine's own replays, its failure in a row and its off state, and its provenance stay as they were.
        val after = store.reading { UseRows.itemRow(it.tables, racedItem) }!!.second
        assertEquals(usage.provenance to usage.replays?.failedInRow, after.provenance to after.replays?.failedInRow)
        assertEquals(usage.replays?.off?.step, after.replays?.off?.step)
        assertEquals(ConvertedDomain(RoutineScreensRepair.WIRE, mapOf("checked" to 2, "repaired" to 1)), rows.converted.single())

        // Once: a second run is Earlier and changes nothing.
        val size = rows.size
        assertEquals(RepairOutcome.Earlier, repair.run())
        assertEquals(size, rows.size)
        assertEquals(repaired.id, approved(RACED).id)
    }

    @Test
    fun unreadableMarkersOrAFailureInsideTheTransactionChangeNothingAndTheNextRunRepairs() = runTest {
        converted()
        val before = approved(RACED).id
        val size = rows.size

        rows.legacyUnreadable = setOf(MemoryRows.Key.MARKERS)
        assertEquals(RepairOutcome.Unreadable, repair.run())
        rows.legacyUnreadable = emptySet()
        rows.interrupt = { step -> if (step == "markConverted") throw IllegalStateException("the process ended") }
        assertTrue(repair.run() is RepairOutcome.Failed)
        rows.interrupt = null

        assertEquals(size, rows.size)
        assertEquals(before, approved(RACED).id)
        assertTrue(rows.converted.isEmpty())
        assertEquals(RepairOutcome.Repaired(checked = 2, repaired = 1), repair.run())
    }

    private companion object {
        const val RACED = "skills/upgrade-views/routine.json"
        const val SHADE = "skills/shade/routine.json"
    }
}
