package dev.kestrel.customization.learning

import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.TextFile
import dev.kestrel.customization.format.TextRead
import dev.kestrel.customization.memory.EntryText
import dev.kestrel.customization.memory.MemoryFiles
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.store.DueFolder
import dev.kestrel.customization.store.Item
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.ItemState
import dev.kestrel.customization.store.ItemUsage
import dev.kestrel.customization.store.LineOrigin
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

/**
 * When a learned unit expires (spec 22.8.2; plan 8H, decision 10): [AFTER_MILLIS] and [AFTER_TASKS] verified tasks after
 * its last successful use, or its creation or first stamp, both at once.
 */
object Expiry {
    const val AFTER_MILLIS = 60L * 24 * 60 * 60 * 1000
    const val AFTER_TASKS = 20L

    /**
     * Whether a unit stamped [since] is due at the wall time [now] with [verified] verified tasks counted: at least
     * [AFTER_MILLIS] and [AFTER_TASKS] since its stamp. A wall time before the stamp (a clock set back) is never due.
     */
    fun due(since: UseStamp, now: Long, verified: Long): Boolean =
        now >= since.time && now - since.time >= AFTER_MILLIS && verified - since.tasks >= AFTER_TASKS

    /**
     * Whether a skill folder of active [members] is due (plan 8H, decision 18): each member has a learned whole-item row
     * ([usage] by its item's id) that is [due]; a member without one (a file that the owner added, or a SKILL.md that he
     * edited, whose row became his) keeps the folder. The one rule that marks a folder and that its removal checks again.
     */
    internal fun dueFolder(members: List<Item>, usage: (String) -> ItemUsage?, now: Long, verified: Long): Boolean = members.isNotEmpty() &&
        members.all { member -> usage(member.id)?.let { it.provenance == Provenance.LEARNED && it.since?.let { since -> due(since, now, verified) } == true } == true }
}

/**
 * Expiry in a verified run's record (spec 22.8.2; plan 8H, "Changes to the design" 17 and 18), in its transaction ([write])
 * after the counts, with the usage rows that the record read ([rows]) and the verified tasks counted now ([verified]). It
 * first marks each skill folder whose active members all have learned rows that are all due, with the members' approved
 * revisions, for its removal after the command's end, which needs the folder's lock; a folder that the owner edited or
 * added to has a member without a learned row, so it is never marked. Then it removes each due learned memory entry and
 * route line by one Kestrel revision of its file without them, whose privacy stands, and records each removal. The
 * owner's units are never removed.
 */
internal class Expiring(private val write: StoreWrite, private val rows: UseRows.Snapshot, private val verified: Long) {
    private val read = write.read
    private val removals = RemovalLedger.of(write.tables)

    fun run() {
        // The folders first: the lines' commits change the usage rows past the snapshot that the marks read.
        removals.mark(dueFolders())
        val due = rows.entryRows().map { it.second }.filter { it.provenance == Provenance.LEARNED && due(it.since) }.groupBy({ it.item }, { it.line })
        for ((id, lines) in due) {
            val item = read.item(id)?.takeIf { it.state == ItemState.ACTIVE } ?: continue
            val approved = write.approvedOf(item) ?: continue
            expire(item, approved, lines.toSet())
        }
    }

    private fun due(since: UseStamp?): Boolean = since != null && Expiry.due(since, read.now, verified)

    private fun dueFolders(): List<DueFolder> = read.active().groupBy { Layout.skillOf(it.path) }.mapNotNull { (name, members) ->
        val due = name != null && Expiry.dueFolder(members, { rows.item(it)?.second }, read.now, verified)
        if (due) DueFolder(requireNotNull(name), members.associate { it.id to it.approved }) else null
    }.sortedBy { it.name }

    // [item]'s lines whose fingerprints are [due], removed by one Kestrel revision of its file, each recorded.
    private fun expire(item: Item, approved: Revision, due: Set<String>) {
        val removal = removal(item, approved) { UseRows.lineFingerprint(it) in due } ?: return
        write.commit(item, item.path, removal.bytes, Origin.Kestrel, Privacy.INHERIT, LineOrigin.All(Provenance.LEARNED))
        removals.add(removal.lines.map { RemovalRecord(write.newId(), removal.kind, item.id, item.path, it, null, null, read.now) }, read.now)
    }

    // A file's new content without its lines that [gone] names, and those lines, each as ItemLines reads it; null when the
    // approved revision holds none of them or is no memory or app file.
    private fun removal(item: Item, approved: Revision, gone: (String) -> Boolean): LineRemoval? = when (item.kind) {
        ItemKind.MEMORY, ItemKind.FACTS -> MemoryFiles.revision(item.path, approved)?.let { memory ->
            val entries = memory.entries.filter { gone(EntryText.line(it.entry)) }
            LineRemoval(RemovalKind.ENTRY, memory.without(entries.map { it.index }.toSet()), entries.map { EntryText.line(it.entry) })
        }
        ItemKind.INSTRUCTIONS -> (TextFile.read(approved.content) as? TextRead.Text)?.text?.takeIf { RouteLines.packageOf(item.path) != null }?.let { text ->
            LineRemoval(RemovalKind.ROUTE_LINE, RouteLines.without(text, gone).encodeToByteArray(), RouteLines.lines(text).filter(gone))
        }
        ItemKind.SKILL, ItemKind.ROUTINE, ItemKind.SKILL_FILE -> null
    }?.takeIf { it.lines.isNotEmpty() }

    private class LineRemoval(val kind: RemovalKind, val bytes: ByteArray, lines: List<String>) {
        val lines: List<String> = lines.distinct()
    }

    override fun toString(): String = "Expiring(verified=$verified)"
}
