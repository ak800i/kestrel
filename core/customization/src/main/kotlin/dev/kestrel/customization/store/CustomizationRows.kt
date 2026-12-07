package dev.kestrel.customization.store

import dev.kestrel.customization.conversion.LegacyMemory

/**
 * A row of `customization_items` (main spec 22.3.2): its plain columns and its payload, decrypted, or null when the row
 * failed its check. toString prints only kinds and sizes.
 */
class ItemRow(val id: String, val kind: String, val state: String, val changedMillis: Long, val payload: ByteArray?) {
    override fun toString(): String = "ItemRow(kind=$kind, state=$state, payload=${payload?.size})"
}

/** A row of `customization_items` by its plain columns alone, read without its payload and so without a decryption. */
class ItemHead(val id: String, val kind: String, val state: String, val changedMillis: Long) {
    override fun toString(): String = "ItemHead(kind=$kind, state=$state)"
}

/** A row of `customization_revisions` by its plain columns alone, read without its payload and so without a decryption. */
class RevisionHead(val id: String, val item: String, val createdMillis: Long) {
    override fun toString(): String = "RevisionHead"
}

/** A row of `customization_revisions`. */
class RevisionRow(val id: String, val item: String, val createdMillis: Long, val payload: ByteArray?) {
    override fun toString(): String = "RevisionRow(payload=${payload?.size})"
}

/** A row of `customization_candidates`; [item] is null for a new file. */
class CandidateRow(val id: String, val item: String?, val importId: String?, val createdMillis: Long, val payload: ByteArray?) {
    override fun toString(): String = "CandidateRow(new=${item == null}, import=${importId != null}, payload=${payload?.size})"
}

/**
 * A row of `customization_usage` (main spec 22.3.2), by an item's stable id or one of the store's fixed words ([UsageIds]);
 * its plain id is never made from a path or a text.
 */
class UsageRow(val id: String, val payload: ByteArray?) {
    override fun toString(): String = "UsageRow(payload=${payload?.size})"
}

/**
 * The store's four tables inside one transaction (main spec 22.3.2). The puts of an item and of usage insert or replace;
 * a revision and a candidate are immutable, so their puts only insert. Deleting an item deletes its revisions and
 * candidates with it (the tables' foreign keys), but not its usage row, which the store deletes by [deleteUsage]. In
 * [CustomizationRows.read], only the reads may be called. Each payload that a read gives is a decryption, so a reader
 * that needs only the plain columns reads the heads ([itemHeads], [revisionHeads]), and one that needs only the items of
 * one state reads [items] of that state.
 */
interface CustomizationTables {
    fun items(): List<ItemRow>

    /** The items whose plain state is [state], each with its payload. */
    fun items(state: String): List<ItemRow>

    /** Every item's plain columns, without a payload. */
    fun itemHeads(): List<ItemHead>

    fun item(id: String): ItemRow?

    fun putItem(row: ItemRow)

    fun deleteItem(id: String)

    /** Every revision's plain columns, of every item, without a payload. */
    fun revisionHeads(): List<RevisionHead>

    fun revision(id: String): RevisionRow?

    fun putRevision(row: RevisionRow)

    fun deleteRevision(id: String)

    fun candidates(): List<CandidateRow>

    fun candidate(id: String): CandidateRow?

    fun putCandidate(row: CandidateRow)

    fun deleteCandidate(id: String)

    fun usage(id: String): UsageRow?

    /** Every usage row, each with its payload or null when it failed its check (plan 8E). */
    fun usages(): List<UsageRow>

    fun putUsage(row: UsageRow)

    fun deleteUsage(id: String)
}

/**
 * The store's rows, in and out (main spec 22.10): `:app` binds it to `:core:privacy`'s encrypted tables of a context's
 * database, the owner's or an evaluation session's, and the JVM tests to `MemoryRows`. Each call is one transaction:
 * [write] commits all that its block did or nothing, and erases a key that an earlier "Delete all customizations" left
 * before it stores anything (spec 22.3.8).
 */
interface CustomizationRows {
    suspend fun <T> read(block: (CustomizationTables) -> T): T

    suspend fun <T> write(block: (CustomizationTables) -> T): T

    /**
     * One transaction over the store's rows and the old memory's settings of the same database (spec 22.5.6; plan 8E):
     * the conversion of one domain, which commits all of it or nothing.
     */
    suspend fun <T> converting(block: (CustomizationTables, LegacyMemory) -> T): T

    /**
     * "Delete all customizations" (spec 22.3.8): every row of the four tables and, in the same transaction, [old] over the
     * same database's old memory (Task 13's review of plan 8E: `MemoryConversion.deleteOld`), then the key; true when the
     * key went, false when it is left for the next write to erase. It throws only when the transaction did not commit.
     */
    suspend fun deleteAll(old: (LegacyMemory) -> Unit): Boolean
}

/**
 * The store's own usage rows, by fixed words; every other usage row is an item's, by its id. An item's id is random
 * hexadecimal, so it never equals one of these words.
 */
object UsageIds {
    /**
     * The usage row that keeps the ignored versions of paths that no active item has, all in one encrypted payload, so
     * that no plain id names a path; an item that takes such a path takes its ignored versions with it.
     */
    const val NEW_PATHS = "new-paths"

    /** The usage row that keeps how many imports the store has seen, so that each import's number is new. */
    const val IMPORTS = "imports"

    /** The usage row that keeps the open commands' pins, so that the store itself keeps what they name (spec 22.3.1). */
    const val PINS = "open-pins"

    /** The usage row that keeps the routes' first proposals, which no prompt reads (spec 22.5.7; plan 8E). */
    const val ROUTE_PROPOSALS = "route-proposals"

    /** The usage row that keeps the suggestions that wait for the owner (spec 22.8.1; plan 8E). */
    const val SUGGESTIONS = "suggestions"

    /** The usage row that keeps the rejected suggestions' fingerprints (spec 22.8.1; plan 8E). */
    const val REJECTED = "rejected-suggestions"

    /** The usage row that keeps the counts of `FINISHED` runs by a task's signature, for the skill offer (spec 11.9; plans 8F and 8H). */
    const val ROUTINE_SIGNATURES = "routine-signatures"

    /** The usage row that keeps the count of verified tasks, from which expiry counts (spec 22.8.2; plan 8H). */
    const val VERIFIED_TASKS = "verified-tasks"

    /** The usage row that keeps the learning loop's removals, which "Put back" undoes (spec 22.8.2; plan 8H). */
    const val REMOVALS = "removals"

    /** The usage row that keeps the memory suggestions that wait for the owner (spec 22.8.1; plan 8H). */
    const val MEMORY_SUGGESTIONS = "memory-suggestions"

    /** The usage row that keeps the skill offers that wait for the owner (spec 22.8.1; plan 8H). */
    const val SKILL_OFFERS = "skill-offers"
}
