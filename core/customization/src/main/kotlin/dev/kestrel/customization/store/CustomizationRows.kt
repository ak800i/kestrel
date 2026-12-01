package dev.kestrel.customization.store

/**
 * A row of `customization_items` (main spec 22.3.2): its plain columns and its payload, decrypted, or null when the row
 * failed its check. toString prints only kinds and sizes.
 */
class ItemRow(val id: String, val kind: String, val state: String, val changedMillis: Long, val payload: ByteArray?) {
    override fun toString(): String = "ItemRow(kind=$kind, state=$state, payload=${payload?.size})"
}

/** A row of `customization_revisions`. */
class RevisionRow(val id: String, val item: String, val createdMillis: Long, val payload: ByteArray?) {
    override fun toString(): String = "RevisionRow(payload=${payload?.size})"
}

/** A row of `customization_candidates`; [item] is null for a new file. */
class CandidateRow(val id: String, val item: String?, val importId: String?, val createdMillis: Long, val payload: ByteArray?) {
    override fun toString(): String = "CandidateRow(new=${item == null}, import=${importId != null}, payload=${payload?.size})"
}

/** A row of `customization_usage`, by an item's or an entry's stable id, or a new path's ([UsageIds]). */
class UsageRow(val id: String, val payload: ByteArray?) {
    override fun toString(): String = "UsageRow(payload=${payload?.size})"
}

/**
 * The store's four tables inside one transaction (main spec 22.3.2). The puts of an item and of usage insert or replace;
 * a revision and a candidate are immutable, so their puts only insert. Deleting an item deletes its revisions and
 * candidates with it (the tables' foreign keys). In [CustomizationRows.read], only the reads may be called.
 */
interface CustomizationTables {
    fun items(): List<ItemRow>

    fun item(id: String): ItemRow?

    fun putItem(row: ItemRow)

    fun deleteItem(id: String)

    fun revisions(item: String): List<RevisionRow>

    fun revision(id: String): RevisionRow?

    fun putRevision(row: RevisionRow)

    fun deleteRevision(id: String)

    fun candidates(): List<CandidateRow>

    fun candidate(id: String): CandidateRow?

    fun putCandidate(row: CandidateRow)

    fun deleteCandidate(id: String)

    fun usage(id: String): UsageRow?

    fun putUsage(row: UsageRow)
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
     * "Delete all customizations" (spec 22.3.8): every row of the four tables in one transaction, then the key; true when
     * the key went, false when it is left for the next write to erase. It throws only when the transaction did not commit.
     */
    suspend fun deleteAll(): Boolean
}

/** The usage row of a new file at a path, which has no item yet, so that an ignored version of it is kept too. */
object UsageIds {
    fun ofNewPath(path: String): String = "path-" + Fingerprint.of(path.encodeToByteArray())

    /** The usage row that keeps how many imports the store has seen, so that each import's number is new. */
    const val IMPORTS = "imports"

    /** The usage row that keeps the open commands' pins, so that the store itself keeps what they name (spec 22.3.1). */
    const val PINS = "open-pins"
}
