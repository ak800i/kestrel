package dev.kestrel.customization.conversion

import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.format.RoutineRead
import dev.kestrel.customization.gate.WriteGate
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.Decoded
import dev.kestrel.customization.store.Ids
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.StoreWrite
import dev.kestrel.customization.store.UsageReadOnce
import kotlin.coroutines.cancellation.CancellationException

/** How the repair of the routines' screens ended ([RoutineScreensRepair]). */
sealed interface RepairOutcome {
    /** It ran: [checked] routines that Kestrel reads, of which [repaired] lost what they recorded between two screens. */
    data class Repaired(val checked: Int, val repaired: Int) : RepairOutcome

    /** An earlier run made it, as its marker says: nothing to do. */
    data object Earlier : RepairOutcome

    /** The markers cannot be read: nothing changed, for a later start. */
    data object Unreadable : RepairOutcome

    /** Its transaction failed and changed nothing; the next start tries again. */
    class Failed(val cause: Exception) : RepairOutcome {
        override fun toString(): String = "Failed(cause=${cause::class.simpleName})"
    }
}

/**
 * The one-time repair of the routines that a build converted from 1.1.0, or saved, before Kestrel's snapshots waited for a
 * screen (design spec 9.2 and 22.5.6; the owner's decision on the review of 8153c660): each approved `routine.json` that
 * Kestrel reads loses what [dev.kestrel.agent.memory.Routine.withoutScreensBetween] drops, the one pattern of a screen read
 * between two screens, and nothing else, so that the store holds what the fixed conversion would have made. It runs in one
 * transaction with its marker, as a conversion's domain does ([MemoryConversion]), so that a crash leaves the old state or
 * the new one and a later run does nothing. A repaired routine's new revision is Kestrel's, of the origin `conversion`
 * with [WIRE]: the item keeps its privacy, and its usage row, its provenance, its failures in a row and its off state stay,
 * because the owner changed nothing. A routine that Kestrel does not read stays as it is.
 */
class RoutineScreensRepair(
    rows: CustomizationRows,
    private val clock: () -> Long,
    private val newId: () -> String = Ids::random,
    private val gate: WriteGate = WriteGate(),
) {
    private val rows: CustomizationRows = UsageReadOnce.of(rows)

    suspend fun run(): RepairOutcome = try {
        rows.converting { tables, legacy ->
            val markers = when (val read = legacy.converted()) {
                LegacyRead.Unreadable -> return@converting RepairOutcome.Unreadable
                LegacyRead.Absent -> emptyList()
                is LegacyRead.Value -> read.value
            }
            if (markers.any { it.domain == WIRE }) return@converting RepairOutcome.Earlier
            val write = StoreWrite(Decoded(tables, clock()), newId, gate)
            var checked = 0
            var repaired = 0
            for (item in write.read.active().filter { it.kind == ItemKind.ROUTINE }) {
                val revision = write.approvedOf(item) ?: continue
                val routine = (RoutineFormat.read(revision.content) as? RoutineRead.Used)?.routine ?: continue
                checked++
                val without = routine.withoutScreensBetween()
                if (without == routine) continue
                // A routine.json has no lines, and this is no revision of the owner's (LineOrigin.OWNER would make its row his
                // and turn it on again): its row stays as it is.
                write.commit(item, item.path, RoutineFormat.write(without), Origin.Conversion(WIRE), Privacy.INHERIT, LineOrigin.All(Provenance.LEARNED))
                repaired++
            }
            legacy.markConverted(ConvertedDomain(WIRE, mapOf(CHECKED to checked, REPAIRED to repaired)))
            RepairOutcome.Repaired(checked, repaired)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        RepairOutcome.Failed(e)
    }

    override fun toString(): String = "RoutineScreensRepair"

    companion object {
        /** The repair's marker among the conversion's, and its revisions' origin. */
        const val WIRE = "routine-screens"
        private const val CHECKED = "checked"
        private const val REPAIRED = "repaired"
    }
}
