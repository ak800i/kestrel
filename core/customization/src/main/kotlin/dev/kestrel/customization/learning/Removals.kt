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
import dev.kestrel.customization.store.ItemLines
import dev.kestrel.customization.store.ItemState
import dev.kestrel.customization.store.ItemUsage
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.LineSeed
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.RemovalKind
import dev.kestrel.customization.store.RemovalLedger
import dev.kestrel.customization.store.RemovalRecord
import dev.kestrel.customization.store.Revision
import dev.kestrel.customization.store.StoreWrite
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.store.UseStamp

/** What "Put back" did (spec 22.8.2). */
sealed interface PutBack {
    /** Put back, or its line was in its file already; its record went. */
    data object Done : PutBack

    /** Refused: a skill of that name exists now; its record stays. */
    data object NameTaken : PutBack

    /** Refused: its line's file cannot take it as the file is now; its record stays. */
    data object Refused : PutBack

    /** No record has that id now: nothing to put back. */
    data object Gone : PutBack
}

/**
 * "Put back" in one transaction ([write]; spec 22.8.2; plan 8H, decision 18). A line is written again as Kestrel's
 * revision, learned with a new row stamped now (a learned seed): into its item while it is active, else into the active
 * item at its path, else into a new private file at its path; a line that the file holds already is not written twice.
 * Its record goes. A skill folder comes back as new private items at its paths, each learned and stamped now, while no
 * active item is under its folder, else [PutBack.NameTaken] and its record stays; the versions that its deletion kept as
 * ignored stay ignored for the items, so that the folder's old copies are not staged again. A line that its file cannot
 * take (a memory file that Kestrel cannot use, a note for a `facts` item) is [PutBack.Refused], and its record stays.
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
        val bytes = content(record, target?.path ?: record.path, approved, line) ?: return PutBack.Refused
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
