package dev.kestrel.customization.testing

import dev.kestrel.agent.memory.Routine
import dev.kestrel.customization.conversion.ConvertedDomain
import dev.kestrel.customization.conversion.LegacyFact
import dev.kestrel.customization.conversion.LegacyMemory
import dev.kestrel.customization.conversion.LegacyRead
import dev.kestrel.customization.conversion.LegacyRouteNote
import dev.kestrel.customization.store.CandidateRow
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationTables
import dev.kestrel.customization.store.ItemHead
import dev.kestrel.customization.store.ItemRow
import dev.kestrel.customization.store.RevisionHead
import dev.kestrel.customization.store.RevisionRow
import dev.kestrel.customization.store.UsageRow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The store's rows in memory, for the JVM tests (plan 8C): each write works on a copy and commits it only when its block
 * returns, as a transaction does; deleting an item deletes its revisions and candidates, as the foreign keys do.
 * [damage] makes a row fail its check, and [erased] says that "Delete all customizations" erased the key.
 * [candidateReads] counts the reads of the candidates' table, each of which decrypts every candidate in the app, and
 * [reads] counts every payload that the transactions read, each of which is one decryption in the app.
 * [legacyFacts], [legacyNotes], [legacyRoutines], [legacySignatures] and [converted] are the old memory's settings and the
 * conversion's markers (plans 8E and 8F), which a conversion ([converting]) commits with the rows or not at all, and
 * which "Delete all customizations" gives to its deletion of the old memory ([deleteAll]'s block) in the same transaction.
 */
class MemoryRows : CustomizationRows {
    private class State(
        val items: MutableMap<String, ItemRow> = linkedMapOf(),
        val revisions: MutableMap<String, RevisionRow> = linkedMapOf(),
        val candidates: MutableMap<String, CandidateRow> = linkedMapOf(),
        val usage: MutableMap<String, UsageRow> = linkedMapOf(),
    ) {
        // The old memory's settings and the conversion's markers (plan 8E), which a conversion commits with the rows.
        var facts: List<LegacyFact>? = null
        var notes: Map<String, List<LegacyRouteNote>>? = null
        var routines: List<Routine>? = null
        var signatures: Map<String, Int>? = null
        var converted: List<ConvertedDomain> = emptyList()
        var unreadable: Set<Key> = emptySet()

        fun copy() = State(LinkedHashMap(items), LinkedHashMap(revisions), LinkedHashMap(candidates), LinkedHashMap(usage)).also { it.keepSettingsOf(this) }

        // The settings stay as they are, also through "Delete all customizations", which changes them only by its block.
        fun keepSettingsOf(other: State) {
            facts = other.facts
            notes = other.notes
            routines = other.routines
            signatures = other.signatures
            converted = other.converted
            unreadable = other.unreadable
        }
    }

    private val lock = Mutex()
    private var state = State()

    var erased = false
        private set

    /** How many times a transaction read the candidates' table. */
    var candidateReads = 0
        private set

    /**
     * The payloads that the transactions read since [Reads.reset], by table, each one decryption in the app (plan cln-99),
     * and how many times they listed the usage rows and the revisions, each a read of the table.
     */
    val reads = Reads()

    class Reads {
        var itemPayloads = 0
        var revisionPayloads = 0
        var usagePayloads = 0
        var usageLists = 0
        var revisionLists = 0

        fun reset() {
            itemPayloads = 0
            revisionPayloads = 0
            usagePayloads = 0
            usageLists = 0
            revisionLists = 0
        }

        override fun toString(): String =
            "Reads(items=$itemPayloads, revisions=$revisionPayloads, usage=$usagePayloads, usageLists=$usageLists, revisionLists=$revisionLists)"
    }

    /** How many rows the four tables hold. */
    val size: Int get() = state.items.size + state.revisions.size + state.candidates.size + state.usage.size

    /** The ids of the usage rows, whose ids are plain columns in the database. */
    val usageIds: Set<String> get() = state.usage.keys.toSet()

    /** Makes item [id]'s row fail its check, as a moved or damaged row does. */
    fun damage(id: String) {
        state.items[id]?.let { state.items[id] = ItemRow(it.id, it.kind, it.state, it.changedMillis, null) }
    }

    override suspend fun <T> read(block: (CustomizationTables) -> T): T = lock.withLock { block(Tables(state, writable = false)) }

    override suspend fun <T> write(block: (CustomizationTables) -> T): T = lock.withLock {
        val copy = state.copy()
        val result = block(Tables(copy, writable = true))
        state = copy
        erased = false
        result
    }

    /** The old key memory-facts (null when it is absent), as the conversion finds it. */
    var legacyFacts: List<LegacyFact>?
        get() = state.facts
        set(value) {
            state.facts = value
        }

    /** The old key route-notes (null when it is absent). */
    var legacyNotes: Map<String, List<LegacyRouteNote>>?
        get() = state.notes
        set(value) {
            state.notes = value
        }

    /** The old key routines (null when it is absent). */
    var legacyRoutines: List<Routine>?
        get() = state.routines
        set(value) {
            state.routines = value
        }

    /** The old key routine-signatures (null when it is absent). */
    var legacySignatures: Map<String, Int>?
        get() = state.signatures
        set(value) {
            state.signatures = value
        }

    /** The settings that cannot be read, as a damaged settings row is: an old key, or the conversion's markers. */
    var legacyUnreadable: Set<Key>
        get() = state.unreadable
        set(value) {
            state.unreadable = value
        }

    /** The conversion's markers. */
    val converted: List<ConvertedDomain> get() = state.converted

    /** Called with the name of each step of the old memory in a conversion, which may throw as an ended process would. */
    var interrupt: ((String) -> Unit)? = null

    override suspend fun <T> converting(block: (CustomizationTables, LegacyMemory) -> T): T = lock.withLock {
        val copy = state.copy()
        val result = block(Tables(copy, writable = true), Legacy(copy))
        state = copy
        erased = false
        result
    }

    override suspend fun deleteAll(old: (LegacyMemory) -> Unit): Boolean = lock.withLock {
        val next = State().also { it.keepSettingsOf(state) }
        old(Legacy(next))
        state = next
        erased = true
        true
    }

    private inner class Tables(private val s: State, private val writable: Boolean) : CustomizationTables {
        private fun writing() = check(writable) { "A read transaction writes nothing" }

        override fun items(): List<ItemRow> = s.items.values.toList().onEach { reads.itemPayloads++ }

        override fun items(state: String): List<ItemRow> = s.items.values.filter { it.state == state }.onEach { reads.itemPayloads++ }

        override fun itemHeads(): List<ItemHead> = s.items.values.map { ItemHead(it.id, it.kind, it.state, it.changedMillis) }

        override fun item(id: String): ItemRow? = s.items[id]?.also { reads.itemPayloads++ }

        override fun putItem(row: ItemRow) {
            writing()
            s.items[row.id] = row
        }

        override fun deleteItem(id: String) {
            writing()
            s.items.remove(id)
            s.revisions.values.removeAll { it.item == id }
            s.candidates.values.removeAll { it.item == id }
        }

        override fun revisionHeads(): List<RevisionHead> {
            reads.revisionLists++
            return s.revisions.values.map { RevisionHead(it.id, it.item, it.createdMillis) }
        }

        override fun revision(id: String): RevisionRow? = s.revisions[id]?.also { reads.revisionPayloads++ }

        override fun putRevision(row: RevisionRow) {
            writing()
            check(row.id !in s.revisions && row.item in s.items) { "A revision is new and belongs to an item" }
            s.revisions[row.id] = row
        }

        override fun deleteRevision(id: String) {
            writing()
            s.revisions.remove(id)
        }

        override fun candidates(): List<CandidateRow> {
            candidateReads++
            return s.candidates.values.toList()
        }

        override fun candidate(id: String): CandidateRow? = s.candidates[id]

        override fun putCandidate(row: CandidateRow) {
            writing()
            check(row.id !in s.candidates && (row.item == null || row.item in s.items)) { "A candidate is new and its item exists" }
            s.candidates[row.id] = row
        }

        override fun deleteCandidate(id: String) {
            writing()
            s.candidates.remove(id)
        }

        override fun usage(id: String): UsageRow? = s.usage[id]?.also { reads.usagePayloads++ }

        override fun usages(): List<UsageRow> {
            reads.usageLists++
            return s.usage.values.toList().onEach { reads.usagePayloads++ }
        }

        override fun putUsage(row: UsageRow) {
            writing()
            s.usage[row.id] = row
        }

        override fun deleteUsage(id: String) {
            writing()
            s.usage.remove(id)
        }
    }

    // The old memory inside a conversion's copy of the state.
    private inner class Legacy(private val s: State) : LegacyMemory {
        private fun step(name: String) = interrupt?.invoke(name)

        private fun <T> read(key: Key, value: T?): LegacyRead<T> = when {
            key in s.unreadable -> LegacyRead.Unreadable
            value == null -> LegacyRead.Absent
            else -> LegacyRead.Value(value)
        }

        override fun converted(): LegacyRead<List<ConvertedDomain>> = if (Key.MARKERS in s.unreadable) LegacyRead.Unreadable else LegacyRead.Value(s.converted)

        override fun markConverted(domain: ConvertedDomain) {
            step("markConverted")
            s.converted = s.converted.filterNot { it.domain == domain.domain } + domain
        }

        override fun facts(): LegacyRead<List<LegacyFact>> = read(Key.FACTS, s.facts)

        override fun deleteFacts() {
            step("deleteFacts")
            s.facts = null
            s.unreadable -= Key.FACTS
        }

        override fun routeNotes(): LegacyRead<Map<String, List<LegacyRouteNote>>> = read(Key.ROUTE_NOTES, s.notes)

        override fun deleteRouteNotes() {
            step("deleteRouteNotes")
            s.notes = null
            s.unreadable -= Key.ROUTE_NOTES
        }

        override fun routines(): LegacyRead<List<Routine>> = read(Key.ROUTINES, s.routines)

        override fun signatures(): LegacyRead<Map<String, Int>> = read(Key.SIGNATURES, s.signatures)

        override fun deleteRoutines() {
            step("deleteRoutines")
            s.routines = null
            s.signatures = null
            s.unreadable -= setOf(Key.ROUTINES, Key.SIGNATURES)
        }
    }

    override fun toString(): String = "MemoryRows(size=$size, erased=$erased)"

    /** The old memory's settings, each of which [legacyUnreadable] may name. */
    enum class Key { FACTS, ROUTE_NOTES, ROUTINES, SIGNATURES, MARKERS }
}
