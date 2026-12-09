package dev.kestrel.app.customization

import dev.kestrel.customization.conversion.ConversionCounts
import dev.kestrel.customization.conversion.ConversionDomain
import dev.kestrel.customization.conversion.ConversionReport
import dev.kestrel.customization.conversion.ConvertedDomain
import dev.kestrel.customization.conversion.MemoryConversion
import dev.kestrel.customization.conversion.RepairOutcome
import dev.kestrel.customization.conversion.RoutineScreensRepair
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.privacy.logs.ActivityEvent
import dev.kestrel.privacy.logs.ActivityKind

/**
 * The conversion of a context's old memory before its first use (spec 22.5.6; plans 8E and 8F): the owner's at Kestrel's
 * start, before the conversation's restore, which takes no input before it. Each domain is one transaction: what moved is
 * noted by counts only, also when another domain failed (review M1 of Task 10); a domain that failed changed nothing, is
 * reported by its class, and the activity log says that Kestrel tries again at its next start; the start goes on. Then the
 * one-time repair of the routines' screens runs (RoutineScreensRepair), in its own transaction, noted the same way.
 */
internal class ConversionStart(
    private val rows: CustomizationRows,
    private val clock: () -> Long,
    private val note: (ActivityEvent) -> Unit,
    private val report: (String, Throwable) -> Unit,
) {
    suspend fun run(): ConversionReport = MemoryConversion(rows, clock).run().also { done ->
        sentence(done.converted)?.let { note(ActivityEvent(ActivityKind.NOTE, it)) }
        done.unreadable.forEach { note(ActivityEvent(ActivityKind.ERROR, unreadable(it))) }
        done.failed.forEach { failure ->
            report("Converting the memory", failure.cause)
            note(ActivityEvent(ActivityKind.ERROR, failed(failure.domain)))
        }
        repair()
    }

    // The one-time repair of the routines that an earlier build converted or saved (RoutineScreensRepair), after the
    // routines' own conversion, noted by its counts once when it read a routine; markers that cannot be read are noted by
    // the conversion already.
    private suspend fun repair() {
        when (val outcome = RoutineScreensRepair(rows, clock).run()) {
            is RepairOutcome.Repaired -> if (outcome.checked > 0) note(ActivityEvent(ActivityKind.NOTE, repaired(outcome.checked, outcome.repaired)))
            is RepairOutcome.Failed -> {
                report("Repairing the routines", outcome.cause)
                note(ActivityEvent(ActivityKind.ERROR, REPAIR_FAILED))
            }
            RepairOutcome.Earlier, RepairOutcome.Unreadable -> Unit
        }
    }

    override fun toString(): String = "ConversionStart"

    companion object {
        /** The repair's transaction failed: it changed nothing, and Kestrel tries again at its next start. */
        const val REPAIR_FAILED = "Kestrel could not check its routines for screens that it read while the screen was changing. It tries again at its next start."

        /** What the repair did, by counts: [checked] routines, of which [repaired] lost a screen read while the screen was changing. */
        fun repaired(checked: Int, repaired: Int): String {
            val routines = if (checked == 1) "1 routine" else "$checked routines"
            return "Kestrel checked $routines for screens that it read while the screen was changing, and repaired $repaired."
        }

        /** A domain whose transaction failed (plan 8E): it changed nothing, and Kestrel tries again at its next start. */
        fun failed(domain: ConversionDomain): String =
            "Kestrel could not move ${saved(domain)} into its store of customizations. It keeps them and tries again at its next start."

        /** A domain whose old key Kestrel cannot read (plan 8E): it stays as it is, for a later start or version. */
        fun unreadable(domain: ConversionDomain): String = "Kestrel could not read ${saved(domain)}. It keeps them and tries again at its next start."

        // What the owner knows of a domain, by its words.
        private fun saved(domain: ConversionDomain): String = when (domain) {
            ConversionDomain.FACTS -> "the facts and aliases saved before 1.2.0"
            ConversionDomain.ROUTE_NOTES -> "the route notes saved before 1.2.0"
            ConversionDomain.ROUTINES -> "the routines saved before 1.2.0"
        }

        /** What [converted] moved, by counts; null when it moved nothing. The counts of finished tasks are no owner's words. */
        fun sentence(converted: List<ConvertedDomain>): String? {
            fun count(domain: ConversionDomain, key: String) = converted.firstOrNull { it.domain == domain.wire }?.counts?.get(key) ?: 0
            fun of(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
            val facts = count(ConversionDomain.FACTS, ConversionCounts.FACTS)
            val aliases = count(ConversionDomain.FACTS, ConversionCounts.ALIASES)
            val routes = count(ConversionDomain.ROUTE_NOTES, ConversionCounts.LINES) + count(ConversionDomain.ROUTE_NOTES, ConversionCounts.MERGED)
            val waiting = count(ConversionDomain.ROUTE_NOTES, ConversionCounts.WAITING)
            val apps = count(ConversionDomain.ROUTE_NOTES, ConversionCounts.APPS)
            val routines = count(ConversionDomain.ROUTINES, ConversionCounts.ROUTINES)
            val parts = listOfNotNull(
                of(facts, "fact", "facts").takeIf { facts > 0 },
                of(aliases, "alias", "aliases").takeIf { aliases > 0 },
                "${of(routes, "route", "routes")} of ${of(apps, "app", "apps")}".takeIf { routes > 0 },
                of(waiting, "waiting route", "waiting routes").takeIf { waiting > 0 },
                of(routines, "routine", "routines").takeIf { routines > 0 },
            )
            if (parts.isEmpty()) return null
            return "Kestrel moved its memory into its store of customizations: " + parts.joinToString(", ") + "."
        }
    }
}
