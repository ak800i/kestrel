package dev.kestrel.customization.store

import dev.kestrel.customization.format.Layout
import java.util.Base64

/**
 * The lifetime of the learning loop's removals (spec 22.8.2 and 22.3.7; plan 8H, "Changes to the design" 18): each record
 * goes after [LIFETIME_MILLIS], when [MAX] newer ones exist, when it is put back, or when the owner deletes the item at its
 * path; "Delete all customizations" deletes them with every usage row.
 */
object Removals {
    const val LIFETIME_MILLIS = 30L * 24 * 60 * 60 * 1000
    const val MAX = 100
}

/** What a removal took away (spec 22.8.2), by a fixed word. */
enum class RemovalKind(val wire: String) {
    ENTRY("entry"),
    ROUTE_LINE("route-line"),
    SKILL("skill"),
    ;

    companion object {
        fun of(wire: String): RemovalKind? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * A removal as the Review tab lists it with "Put back" (spec 22.3.7): its [id], its [kind], its [path], its [text] (the
 * removed line, or the skill's name) and when it was [removed]. toString prints only its kind and length.
 */
class RemovalSummary(val id: String, val kind: RemovalKind, val path: String, val text: String, val removed: Long) {
    override fun toString(): String = "RemovalSummary(kind=$kind, text=${text.length} chars)"
}

/**
 * A skill folder that expiry found due (spec 22.8.2; plan 8H, decision 18): its [name], and its members with the approved
 * revisions that the mark saw ([shown]), which its removal after the command's end deletes only while they are unchanged.
 * toString prints only the count.
 */
data class DueFolder(val name: String, val shown: Map<String, String?>) {
    override fun toString(): String = "DueFolder(members=${shown.size})"
}

/** A removed skill folder's file: its [path], [bytes] and whether its revision was [private]. toString prints only its size. */
internal class RemovedFile(val path: String, val bytes: ByteArray, val private: Boolean) {
    override fun toString(): String = "RemovedFile(${bytes.size} bytes, private=$private)"
}

/**
 * One removal of the learning loop (plan 8H, decision 18): its [id], [kind], the [item] that it was removed from and its
 * [path]; a line's [line], or a skill folder's [files] with the documents that its deletion recorded as ignored, by path
 * ([ignored]); and when it was [removed]. toString prints only kinds and counts.
 */
internal class RemovalRecord(
    val id: String,
    val kind: RemovalKind,
    val item: String,
    val path: String,
    val line: String?,
    val files: List<RemovedFile>?,
    val ignored: Map<String, Set<String>>?,
    val removed: Long,
) {
    /** The skill folder's name of a skill's record; null for a line's. */
    val skill: String? get() = if (kind == RemovalKind.SKILL) Layout.skillOf(path) else null

    /** Whether the owner's deletion of the item at [deleted] takes this record with it: its path's, or a member's of its skill folder. */
    fun goesWith(deleted: String): Boolean = deleted == path || (skill != null && Layout.skillOf(deleted) == skill)

    fun summary(): RemovalSummary = RemovalSummary(id, kind, path, line ?: skill.orEmpty(), removed)

    override fun toString(): String = "RemovalRecord(kind=$kind, files=${files?.size}, ignored=${ignored?.size})"
}

/**
 * The learning loop's removals and its marks of due skill folders in one transaction's [tables] (plan 8H, decision 18),
 * all in their one usage row ([UsageIds.REMOVALS]), read once by [of]. Each change writes the row at once, pruned by
 * [Removals]' lifetime and count; a row with no record and no mark is deleted. Like the other usage rows, it is the
 * store's, so that the store's own deletion drops the records at its paths ([deleteItems]) without depending on the
 * learning loop, whose expiry and "Put back" use it (Task 5's review, M2).
 */
internal class RemovalLedger private constructor(
    private val tables: CustomizationTables,
    private var records: List<RemovalRecord>,
    private var marks: List<DueFolder>,
) {
    /** The records that are kept at [now], oldest first. */
    fun records(now: Long): List<RemovalRecord> = kept(records, now)

    fun record(id: String, now: Long): RemovalRecord? = records(now).firstOrNull { it.id == id }

    /** The due skill folders that expiry marked. */
    fun marks(): List<DueFolder> = marks

    /** Adds [added] as the newest, in their order, and prunes the records by [now]. */
    fun add(added: List<RemovalRecord>, now: Long) {
        if (added.isEmpty()) return
        records = kept(records + added, now)
        save()
    }

    fun drop(id: String) {
        records = records.filterNot { it.id == id }
        save()
    }

    /** The owner deleted the items at [paths]: the records that go with them go. */
    fun dropAt(paths: Collection<String>) {
        val left = records.filterNot { record -> paths.any(record::goesWith) }
        if (left.size == records.size) return
        records = left
        save()
    }

    /** The due skill folders are [folders] now. */
    fun mark(folders: List<DueFolder>) {
        if (folders == marks) return
        marks = folders
        save()
    }

    fun unmark(name: String) = mark(marks.filterNot { it.name == name })

    private fun save() {
        if (records.isEmpty() && marks.isEmpty()) {
            tables.deleteUsage(UsageIds.REMOVALS)
            return
        }
        val row = RowCodec.RemovalsRow(records.map(::stored), marks.map { RowCodec.DueMark(it.name, it.shown) })
        tables.putUsage(UsageRow(UsageIds.REMOVALS, RowCodec.removalsPayload(row)))
    }

    override fun toString(): String = "RemovalLedger(records=${records.size}, marks=${marks.size})"

    companion object {
        fun of(tables: CustomizationTables): RemovalLedger {
            val row = tables.usage(UsageIds.REMOVALS)?.payload?.let(RowCodec::removals)
            return RemovalLedger(tables, row?.removals.orEmpty().mapNotNull(::record), row?.dueFolders.orEmpty().map { DueFolder(it.name, it.shown) })
        }

        // The records that are kept at [now]: those younger than the lifetime, at most the newest [Removals.MAX]. A record
        // stamped after [now] (a wall clock set back) is kept.
        private fun kept(records: List<RemovalRecord>, now: Long): List<RemovalRecord> =
            records.filter { now - it.removed < Removals.LIFETIME_MILLIS }.takeLast(Removals.MAX)

        private val base64 = Base64.getEncoder()
        private val unbase64 = Base64.getDecoder()

        private fun stored(record: RemovalRecord) = RowCodec.StoredRemoval(
            record.id, record.kind.wire, record.item, record.path, record.line,
            record.files?.map { RowCodec.StoredFile(it.path, base64.encodeToString(it.bytes), it.private) },
            record.ignored?.mapValues { it.value.sorted() },
            record.removed,
        )

        // A stored record, or null for a kind that this version cannot read.
        private fun record(stored: RowCodec.StoredRemoval): RemovalRecord? {
            val kind = RemovalKind.of(stored.kind) ?: return null
            val files = stored.files?.map { file -> RemovedFile(file.path, runCatching { unbase64.decode(file.bytes) }.getOrNull() ?: return null, file.private) }
            return RemovalRecord(stored.id, kind, stored.item, stored.path, stored.line, files, stored.ignored?.mapValues { it.value.toSet() }, stored.removed)
        }
    }
}
