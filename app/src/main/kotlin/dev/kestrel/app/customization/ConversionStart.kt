package dev.kestrel.app.customization

import dev.kestrel.customization.conversion.ConversionCounts
import dev.kestrel.customization.conversion.ConversionReport
import dev.kestrel.customization.conversion.ConvertedDomain
import dev.kestrel.customization.conversion.Domains
import dev.kestrel.customization.conversion.MemoryConversion
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.privacy.logs.ActivityEvent
import dev.kestrel.privacy.logs.ActivityKind
import kotlinx.coroutines.CancellationException

/**
 * The conversion of a context's old memory before its first use (spec 22.5.6; plan 8E): the owner's at Kestrel's start,
 * before the conversation's restore, which takes no input before it. A conversion that fails changes nothing (each domain
 * is one transaction), is reported by its class, and the activity log says that Kestrel tries again at its next start;
 * the start goes on. What a conversion moved is noted by counts only.
 */
internal class ConversionStart(
    private val rows: CustomizationRows,
    private val clock: () -> Long,
    private val note: (ActivityEvent) -> Unit,
    private val report: (String, Throwable) -> Unit,
) {
    suspend fun run(): ConversionReport = try {
        MemoryConversion(rows, clock).run().also { done ->
            sentence(done.converted)?.let { note(ActivityEvent(ActivityKind.NOTE, it)) }
            done.unreadable.forEach { note(ActivityEvent(ActivityKind.ERROR, unreadable(it))) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        report("Converting the memory", e)
        note(ActivityEvent(ActivityKind.ERROR, FAILED))
        ConversionReport(emptyList(), emptyList())
    }

    override fun toString(): String = "ConversionStart"

    companion object {
        const val FAILED = "Kestrel could not move its memory into its store of customizations; it tries again at its next start."

        /** A domain whose old key Kestrel cannot read (plan 8E): it stays as it is, for a later start or version. */
        fun unreadable(domain: String): String = when (domain) {
            Domains.FACTS -> "Kestrel could not read the facts and aliases saved before 1.2.0. It keeps them and tries again at its next start."
            else -> "Kestrel could not read the route notes saved before 1.2.0. It keeps them and tries again at its next start."
        }

        /** What [converted] moved, by counts; null when it moved nothing. */
        fun sentence(converted: List<ConvertedDomain>): String? {
            fun count(domain: String, key: String) = converted.firstOrNull { it.domain == domain }?.counts?.get(key) ?: 0
            fun of(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
            val facts = count(Domains.FACTS, ConversionCounts.FACTS)
            val aliases = count(Domains.FACTS, ConversionCounts.ALIASES)
            val routes = count(Domains.ROUTE_NOTES, ConversionCounts.LINES) + count(Domains.ROUTE_NOTES, ConversionCounts.MERGED)
            val waiting = count(Domains.ROUTE_NOTES, ConversionCounts.WAITING)
            val apps = count(Domains.ROUTE_NOTES, ConversionCounts.APPS)
            val parts = listOfNotNull(
                of(facts, "fact", "facts").takeIf { facts > 0 },
                of(aliases, "alias", "aliases").takeIf { aliases > 0 },
                "${of(routes, "route", "routes")} of ${of(apps, "app", "apps")}".takeIf { routes > 0 },
                of(waiting, "waiting route", "waiting routes").takeIf { waiting > 0 },
            )
            if (parts.isEmpty()) return null
            return "Kestrel moved its memory into its store of customizations: " + parts.joinToString(", ") + "."
        }
    }
}
