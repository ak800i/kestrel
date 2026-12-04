package dev.kestrel.customization.conversion

import dev.kestrel.agent.memory.Routine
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

/**
 * The domains that the conversion moves (spec 22.5.6), each by its fixed word, which its marker stores ([ConvertedDomain]):
 * facts and aliases, and route notes (plan 8E), and routines with their signature counts (plan 8F).
 */
enum class ConversionDomain(val wire: String) {
    FACTS("facts"),
    ROUTE_NOTES("route-notes"),
    ROUTINES("routines"),
    ;

    companion object {
        /** The domain of a marker's fixed word, or null for a word that this build does not know, which converts nothing. */
        fun of(wire: String): ConversionDomain? = entries.firstOrNull { it.wire == wire }
    }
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

    /** Every routine that the conversion read, each of which became a `routine.json` (plan 8F). */
    const val ROUTINES = "routines"

    /** The signatures whose counts the conversion read (plan 8F). */
    const val SIGNATURES = "signatures"
}

/**
 * A converted domain's marker (spec 22.3.2): its fixed word and what the conversion read of it, by counts. The word stays
 * a string as stored, so that a marker of a domain that this build does not know is kept ([ConversionDomain.of]).
 */
@Serializable
data class ConvertedDomain(val domain: String, val counts: Map<String, Int>)

/** What one run of the conversion did with one domain (plan 8E). toString prints only the domain and the kind of outcome. */
sealed interface DomainOutcome {
    val domain: ConversionDomain

    /** Converted now, with what it read, by [ConversionCounts]' words. */
    data class Converted(override val domain: ConversionDomain, val counts: Map<String, Int>) : DomainOutcome {
        /** Its marker. */
        val converted: ConvertedDomain get() = ConvertedDomain(domain.wire, counts)
    }

    /** Converted by an earlier run, or marked so in a context that this build made new: nothing to do. */
    data class Earlier(override val domain: ConversionDomain) : DomainOutcome

    /** One of its old keys, or the markers, cannot be read: left as it is, for a later start or version. */
    data class Unreadable(override val domain: ConversionDomain) : DomainOutcome

    /** Its transaction failed and changed nothing; the next start tries again. */
    class Failed(override val domain: ConversionDomain, val cause: Exception) : DomainOutcome {
        override fun toString(): String = "Failed(domain=$domain, cause=${cause::class.simpleName})"
    }
}

/**
 * What one run of the conversion did (plan 8E): each domain's outcome in the conversion's order, so that a domain that
 * moved keeps its counts when the next one fails (review M1 of Task 10).
 */
data class ConversionReport(val outcomes: List<DomainOutcome>) {
    /** The domains that this run converted, with what each read. */
    val converted: List<ConvertedDomain> get() = outcomes.filterIsInstance<DomainOutcome.Converted>().map { it.converted }

    /** The domains whose old state this run could not read. */
    val unreadable: List<ConversionDomain> get() = outcomes.filterIsInstance<DomainOutcome.Unreadable>().map { it.domain }

    /** The domains whose transaction failed. */
    val failed: List<DomainOutcome.Failed> get() = outcomes.filterIsInstance<DomainOutcome.Failed>()
}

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

    /** 1.1.0's routines (`routines`, plan 8F), in their stored order. */
    fun routines(): LegacyRead<List<Routine>>

    /** 1.1.0's counts of `finish` signatures (`routine-signatures`, plan 8F). */
    fun signatures(): LegacyRead<Map<String, Int>>

    /** Deletes both of the routines' keys, also one that cannot be read. */
    fun deleteRoutines()
}
