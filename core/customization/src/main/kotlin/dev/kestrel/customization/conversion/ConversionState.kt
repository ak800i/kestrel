package dev.kestrel.customization.conversion

import dev.kestrel.customization.memory.FactsFormat
import dev.kestrel.customization.memory.FactsRead
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.EntryUsage
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.RowCodec
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UseRows

/**
 * What a store holds of a conversion, by counts (plans 8E and 8F): the facts items' entries, the converted notes that the
 * lines' usage rows keep, the waiting routes, the active items whose approved revision is the conversion's, the active
 * routines, and the signatures that the store counts. After a conversion of a store that held none of them,
 * `factsEntries` is facts + aliases read, `convertedNotes` + `waiting` is every note read, `convertedItems` is the facts
 * item (when there were facts) + the apps that took a line + the routines read, `routines` is the routines read and
 * `signatures` the signatures read.
 */
data class StoreCounts(
    val factsEntries: Int,
    val convertedNotes: Int,
    val waiting: Int,
    val convertedItems: Int,
    val routines: Int,
    val signatures: Int,
)

/** The store's side of `customization-eval do=conversion-state` (plans 8E and 8F): counts only, never an entry. */
object ConversionState {
    suspend fun of(store: CustomizationStore): StoreCounts = store.reading { read ->
        val facts = read.active().filter { it.kind == ItemKind.FACTS }.sumOf { item ->
            (item.approved?.let(read::revision)?.content?.let(FactsFormat::read) as? FactsRead.Used)?.facts?.size ?: 0
        }
        val converted = UseRows.entries(read.tables).values.sumOf { it.converted.size }
        val waiting = read.tables.usage(UsageIds.ROUTE_PROPOSALS)?.payload?.let(RowCodec::proposals)?.proposals?.size ?: 0
        val items = read.active().count { item -> item.approved?.let(read::revision)?.origin is Origin.Conversion }
        val routines = read.active().count { it.kind == ItemKind.ROUTINE }
        val signatures = read.tables.usage(UsageIds.ROUTINE_SIGNATURES)?.payload?.let(RowCodec::signatures)?.counts?.size ?: 0
        StoreCounts(facts, converted, waiting, items, routines, signatures)
    }

    /** The lines' usage rows of [store] (plan 8E), for the conversion's device test, which reads no store's tables itself. */
    suspend fun usages(store: CustomizationStore): List<EntryUsage> = store.reading { read -> UseRows.entries(read.tables).values.toList() }
}
