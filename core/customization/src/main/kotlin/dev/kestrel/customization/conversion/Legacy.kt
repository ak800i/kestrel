package dev.kestrel.customization.conversion

import kotlinx.serialization.Serializable

/** 1.1.0's `FactKind`, by the names that 1.1.0 stored (spec 22.5.6): read by the conversion only. */
@Serializable
enum class LegacyFactKind { ALIAS, FACT }

/** 1.1.0's stored `Fact` (`memory-facts`), field for field: read by the conversion only. toString prints only lengths. */
@Serializable
data class LegacyFact(val key: String, val value: String, val kind: LegacyFactKind = LegacyFactKind.FACT, val created: Long = 0) {
    override fun toString(): String = "LegacyFact(key=${key.length}, value=${value.length}, kind=$kind)"
}

/** 1.1.0's stored `RouteNote` (`route-notes`), field for field: read by the conversion only. toString prints only counts. */
@Serializable
data class LegacyRouteNote(
    val packageName: String,
    val path: String,
    val version: String? = null,
    val language: String? = null,
    val proposals: Int = 1,
    val strikes: Int = 0,
    val created: Long = 0,
) {
    override fun toString(): String = "LegacyRouteNote(path=${path.length}, proposals=$proposals, strikes=$strikes)"
}

/** An old key as the conversion reads it, strictly (plan 8E): absent, its value, or unreadable, which stays. */
sealed interface LegacyRead<out T> {
    data object Absent : LegacyRead<Nothing>

    data class Value<T>(val value: T) : LegacyRead<T> {
        override fun toString(): String = "Value"
    }

    data object Unreadable : LegacyRead<Nothing>
}

/** The fixed words of the converted domains (spec 22.5.6); plan 8F adds `routines`. */
object Domains {
    const val FACTS = "facts"
    const val ROUTE_NOTES = "route-notes"
}

/** The fixed words of a domain's counts in its marker. */
object ConversionCounts {
    const val FACTS = "facts"
    const val ALIASES = "aliases"

    /** Every route note that the conversion read. */
    const val NOTES = "notes"

    /** The routes that became new lines. */
    const val LINES = "lines"

    /** The routes that joined a line that the owner's app file held. */
    const val MERGED = "merged"

    /** The notes that wait as first proposals: inactive, no path, or of an app whose file Kestrel cannot use. */
    const val WAITING = "waiting"

    /** The apps whose file got the conversion's revision. */
    const val APPS = "apps"

    /** The apps whose file Kestrel cannot use, whose routes wait. */
    const val UNUSABLE = "unusable"
}

/** A converted domain (spec 22.3.2): its fixed word and what the conversion read of it, by counts. */
@Serializable
data class ConvertedDomain(val domain: String, val counts: Map<String, Int>)

/** What one run of the conversion did (plan 8E): the domains that it converted now, and those whose old state it could not read. */
data class ConversionReport(val converted: List<ConvertedDomain>, val unreadable: List<String>)

/**
 * The old memory's settings and the conversion's markers inside the conversion's transaction (spec 22.5.6; plan 8E):
 * `:app`'s `SettingsLegacyMemory` over the settings of the context's database, which alone names the old keys. Every read
 * is strict: a key that fails its check or does not decode is [LegacyRead.Unreadable], and stays.
 */
interface LegacyMemory {
    fun converted(): LegacyRead<List<ConvertedDomain>>

    fun markConverted(domain: ConvertedDomain)

    fun facts(): LegacyRead<List<LegacyFact>>

    fun deleteFacts()

    fun routeNotes(): LegacyRead<Map<String, List<LegacyRouteNote>>>

    fun deleteRouteNotes()
}
