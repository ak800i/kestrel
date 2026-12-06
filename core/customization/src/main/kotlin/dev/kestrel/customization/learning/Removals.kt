package dev.kestrel.customization.learning

import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.TextFile
import dev.kestrel.customization.format.TextRead
import dev.kestrel.customization.memory.EntryParse
import dev.kestrel.customization.memory.EntryText
import dev.kestrel.customization.memory.FactsFormat
import dev.kestrel.customization.memory.MemoryFiles
import dev.kestrel.customization.memory.MemoryFormat
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.store.CustomizationTables
import dev.kestrel.customization.store.ItemLines
import dev.kestrel.customization.store.ItemState
import dev.kestrel.customization.store.ItemUsage
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.LineSeed
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.Revision
import dev.kestrel.customization.store.RowCodec
import dev.kestrel.customization.store.StoreWrite
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UsageRow
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.store.UseStamp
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

/** What "Put back" did (spec 22.8.2): put back, refused because a skill of that name exists now, or nothing to put back. */
sealed interface PutBack {
    data object Done : PutBack

    data object NameTaken : PutBack

    data object Gone : PutBack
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
 * "Put back" in one transaction ([write]; spec 22.8.2; plan 8H, decision 18). A line is written again as Kestrel's
 * revision, learned with a new row stamped now (a learned seed): into its item while it is active, else into the active
 * item at its path, else into a new private file at its path; a line that the file holds already is not written twice.
 * Its record goes. A skill folder comes back as new private items at its paths, each learned and stamped now, while no
 * active item is under its folder, else [PutBack.NameTaken] and its record stays; the versions that its deletion kept as
 * ignored stay ignored for the items, so that the folder's old copies are not staged again. A line that its file cannot
 * take (a memory file that Kestrel cannot use, a note for a `facts` item) is [PutBack.Gone], and its record stays.
 */
internal class PuttingBack(private val write: StoreWrite) {
    private val read = write.read
    private val ledger = RemovalLedger.of(write.tables)

    fun putBack(id: String): PutBack {
        val record = ledger.record(id, read.now) ?: return PutBack.Gone
        val result = when (record.kind) {
            RemovalKind.ENTRY, RemovalKind.ROUTE_LINE -> line(record, requireNotNull(record.line))
            RemovalKind.SKILL -> skill(record, requireNotNull(record.skill))
        }
        if (result == PutBack.Done) ledger.drop(id)
        return result
    }

    private fun line(record: RemovalRecord, line: String): PutBack {
        val target = read.item(record.item)?.takeIf { it.state == ItemState.ACTIVE } ?: read.activeAt(record.path)
        val approved = target?.let(write::approvedOf)
        if (approved != null) {
            val held = ItemLines.of(target.path, approved.content).let { it.entries + it.routes }.map(UseRows::lineFingerprint)
            if (UseRows.lineFingerprint(line) in held) return PutBack.Done
        }
        val bytes = content(record, target?.path ?: record.path, approved, line) ?: return PutBack.Gone
        val seed = LineOrigin.ByLine(Provenance.OWNER, mapOf(line to LineSeed(Provenance.LEARNED)))
        write.commit(target, target?.path ?: record.path, bytes, Origin.Kestrel, if (target == null) Privacy.PRIVATE else Privacy.INHERIT, seed)
        return PutBack.Done
    }

    // The content at [path] with [line] added: [approved]'s, or a new file's when it is null; null when it cannot take it.
    private fun content(record: RemovalRecord, path: String, approved: Revision?, line: String): ByteArray? = when (record.kind) {
        RemovalKind.ENTRY -> (EntryText.parse(line.removePrefix(ITEM)) as? EntryParse.Entry)?.entry?.let { entry ->
            when {
                approved != null -> MemoryFiles.revision(path, approved)?.with(entry, read.now)
                Layout.factsName(path) != null -> FactsFormat.fact(entry, read.now)?.let { FactsFormat.write(listOf(it)) }
                else -> MemoryFormat.added(null, line).encodeToByteArray()
            }
        }
        RemovalKind.ROUTE_LINE -> RouteLines.packageOf(record.path)?.let { app ->
            val text = approved?.let { (TextFile.read(it.content) as? TextRead.Text)?.text ?: return null }
            RouteLines.withRoute(text, app, line).encodeToByteArray()
        }
        RemovalKind.SKILL -> null
    }

    private fun skill(record: RemovalRecord, name: String): PutBack {
        if (read.active().any { Layout.skillOf(it.path) == name }) return PutBack.NameTaken
        val stamp = UseStamp(read.now, UseRows.verified(write.tables))
        for (file in record.files.orEmpty()) {
            val done = write.commit(null, file.path, file.bytes, Origin.Kestrel, Privacy.PRIVATE, LineOrigin.All(Provenance.LEARNED))
            UseRows.putItem(write.tables, write.newId(), ItemUsage(done.item, Provenance.LEARNED, since = stamp))
            val item = read.item(done.item)
            record.ignored?.get(file.path)?.forEach { read.ignore(item, file.path, it) }
        }
        return PutBack.Done
    }

    override fun toString(): String = "PuttingBack"

    private companion object {
        const val ITEM = "- "
    }
}

/**
 * The learning loop's removals and its marks of due skill folders in one transaction's [tables] (plan 8H, decision 18),
 * all in their one usage row ([UsageIds.REMOVALS]), read once by [of]. Each change writes the row at once, pruned by
 * [Removals]' lifetime and count; a row with no record and no mark is deleted.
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
