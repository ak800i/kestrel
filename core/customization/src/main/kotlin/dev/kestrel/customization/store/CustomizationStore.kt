package dev.kestrel.customization.store

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.customization.format.InstructionsFormat
import dev.kestrel.customization.format.InstructionsRead
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.TextFile
import dev.kestrel.customization.format.TextRead
import dev.kestrel.customization.gate.WriteGate
import dev.kestrel.customization.review.LineDiff
import dev.kestrel.customization.review.Notices
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault

/**
 * The store of customizations of one [context] (main spec 22.3; D38 and D39; plan 8C). Prompts read only approved
 * revisions, through a command's pin ([pin], [pinned]); a candidate is pending until the owner approves it, and its
 * approval is one transaction that checks that the candidate, its fingerprint and the item's approved revision are still
 * what the screen showed ([approve]); "Approve all" is that check for each candidate of one import ([approveAll]); the
 * owner's own edits are approved at once, with the same check of their base ([save]). An always-on instructions file is
 * approved only when the always-on files still fit their budget ([GuidanceText.alwaysOnFits]). Revisions are deleted only
 * when a command ends ([commandEnded]), and never one that an open pin names: the store records each pin that it gives,
 * and each item keeps its approved and previous revisions. A row that fails its check is counted and left out.
 */
class CustomizationStore(
    val context: CustomizationContext,
    private val rows: CustomizationRows,
    private val clock: () -> Long,
    private val newId: () -> String = Ids::random,
    private val gate: WriteGate = WriteGate(),
) {
    suspend fun view(): StoreView = rows.read { tables ->
        val read = Decoded(tables)
        val items = read.active().map { item ->
            val approved = item.approved?.let(read::revision)
            ItemSummary(
                item.id, item.path, item.approved, approved?.private ?: false,
                approved?.let { InstructionsFormat.read(item.path, it.content) }, item.previous != null, item.changedMillis,
            )
        }.sortedWith(compareBy(ORDER) { it.path })
        val pending = read.candidates().map(::summary).sortedWith(compareBy({ it.createdMillis }, { it.path }))
        StoreView(items, pending, read.unreadable)
    }

    suspend fun itemDetail(id: String): ItemDetail? = rows.read { tables ->
        val read = Decoded(tables)
        val item = read.item(id)?.takeIf { it.state == ItemState.ACTIVE } ?: return@read null
        val approved = item.approved?.let(read::revision)
        ItemDetail(item, approved, item.previous?.let(read::revision), approved?.let { text(it.content) })
    }

    /** What the review shows of candidate [id], against its item's approved revision now; null once it is no longer pending. */
    suspend fun review(id: String): CandidateReview? = rows.read { tables ->
        val read = Decoded(tables)
        val candidate = read.candidate(id) ?: return@read null
        val item = itemOf(read, candidate)
        val base = item?.approved?.let(read::revision)
        val text = text(candidate.bytes)
        CandidateReview(
            candidate = summary(candidate),
            text = text,
            baseText = base?.let { text(it.content) },
            baseOutdated = base?.id != candidate.base,
            diff = text?.let { LineDiff.of(base?.let { b -> text(b.content) }, it) }.orEmpty(),
            notices = Notices.of(text.orEmpty(), candidate.gate),
            read = InstructionsFormat.read(candidate.path, candidate.bytes),
            fits = fits(read, candidate.path, candidate.bytes, item?.id),
            ref = CandidateRef(candidate.id, candidate.path, candidate.fingerprint, base?.id),
        )
    }

    /**
     * Stages [files] of one import named [name] as candidates (spec 22.3.8), each against its item's approved revision,
     * in one transaction; bytes equal to the approved revision, to a pending candidate of the same path, or to an ignored
     * version are skipped. Every file is an instructions file that the import's checks passed (`ZipImport`). Each import
     * gets the next number of the store's count of imports, also when an earlier import was dropped.
     */
    suspend fun stage(name: String, files: List<StagedFile>): StageResult = rows.write { tables ->
        val read = Decoded(tables)
        val number = read.importsSeen() + 1
        val importId = newId()
        val origin = Origin.Import(number, name)
        val staged = mutableListOf<String>()
        val skipped = mutableListOf<SkippedFile>()
        val pending = read.candidates().map { it.path to it.fingerprint }.toMutableSet()
        for (file in files) {
            require(Layout.check(file.path) is PathCheck.Instructions) { "Only an instructions file is staged" }
            val fingerprint = Fingerprint.of(file.bytes)
            val item = read.activeAt(file.path)
            val approved = item?.approved?.let(read::revision)
            val reason = when {
                approved?.fingerprint == fingerprint -> SkipReason.APPROVED
                (file.path to fingerprint) in pending -> SkipReason.PENDING
                fingerprint in read.ignored(item?.id ?: UsageIds.ofNewPath(file.path)) -> SkipReason.IGNORED
                else -> null
            }
            if (reason != null) {
                skipped += SkippedFile(file.path, reason)
                continue
            }
            tables.putCandidate(
                CandidateRow(
                    newId(), item?.id, importId, clock(),
                    RowCodec.candidatePayload(file.bytes, fingerprint, origin, item?.approved, file.path, gate.check(file.path, file.bytes)),
                ),
            )
            pending += file.path to fingerprint
            staged += file.path
        }
        read.countImport(number)
        StageResult(importId, number, staged, skipped)
    }

    /** "Approve" (spec 22.3.4): one compare and set on what the screen showed ([ref]). */
    suspend fun approve(ref: CandidateRef): ChangeResult = rows.write { tables -> approveIn(tables, ref) }

    /** "Approve all" of import [importId] (spec 22.3.4): each candidate of [refs] that is still pending, by its own compare and set. */
    suspend fun approveAll(importId: String, refs: List<CandidateRef>): List<ChangeResult> = refs.map { ref ->
        rows.write { tables ->
            val candidate = Decoded(tables).candidate(ref.id)
            if (candidate == null || candidate.importId != importId) ChangeResult.Changed else approveIn(tables, ref)
        }
    }

    /** "Ignore this version" (spec 22.3.4): its fingerprint is kept for its item or path, and the candidate goes. */
    suspend fun ignore(ref: CandidateRef): Boolean = rows.write { tables ->
        val read = Decoded(tables)
        val candidate = read.candidate(ref.id)?.takeIf { it.fingerprint == ref.fingerprint } ?: return@write false
        val usage = candidate.item ?: UsageIds.ofNewPath(candidate.path)
        tables.putUsage(UsageRow(usage, RowCodec.usagePayload(RowCodec.UsagePayload((read.ignored(usage) + candidate.fingerprint).sorted()))))
        tables.deleteCandidate(candidate.id)
        true
    }

    /** "Drop this import" (spec 22.3.4): the candidates of [importId] that are still pending; returns how many. */
    suspend fun dropImport(importId: String): Int = rows.write { tables ->
        val dropped = Decoded(tables).candidates().filter { it.importId == importId }
        dropped.forEach { tables.deleteCandidate(it.id) }
        dropped.size
    }

    /** The owner's edit in Kestrel's editor (spec 22.3.4): Kestrel's own revision, approved at once, if its base still holds. */
    suspend fun save(edit: OwnEdit): ChangeResult = rows.write { tables ->
        if (Layout.check(edit.path) !is PathCheck.Instructions) return@write ChangeResult.BadPath
        val read = Decoded(tables)
        val bytes = edit.text.encodeToByteArray()
        val item = when (edit.item) {
            null -> if (read.activeAt(edit.path) != null) return@write ChangeResult.PathTaken else null
            else -> read.item(edit.item)?.takeIf { it.state == ItemState.ACTIVE } ?: return@write ChangeResult.Changed
        }
        if (item?.approved != edit.base) return@write ChangeResult.Changed
        if (item != null && item.path != edit.path && read.activeAt(edit.path) != null) return@write ChangeResult.PathTaken
        if (!fits(read, edit.path, bytes, item?.id)) return@write ChangeResult.DoesNotFit
        commit(tables, item, edit.path, bytes, Fingerprint.of(bytes), Origin.OwnerEditor, !gate.check(edit.path, bytes).passes)
    }

    /** "Undo" (spec 22.3.4): the previous approved revision becomes the approved one again, once. */
    suspend fun undo(item: String, approved: String): ChangeResult = rows.write { tables ->
        val read = Decoded(tables)
        val found = read.item(item)?.takeIf { it.state == ItemState.ACTIVE && it.approved == approved } ?: return@write ChangeResult.Changed
        val previous = found.previous?.let(read::revision) ?: return@write ChangeResult.Changed
        if (!fits(read, found.path, previous.content, found.id)) return@write ChangeResult.DoesNotFit
        tables.putItem(read.itemRow(found, approved = previous.id, previous = null, changed = clock()))
        ChangeResult.Done(found.id, previous.id)
    }

    /**
     * Deletes item [item] (spec 22.3.8 and 22.4.5) when its approved revision is still [approved]: it leaves every list
     * at once, with its pending candidates; its revisions stay until the command that may have pinned them ends.
     */
    suspend fun delete(item: String, approved: String?): Boolean = rows.write { tables ->
        val read = Decoded(tables)
        val found = read.item(item)?.takeIf { it.state == ItemState.ACTIVE && it.approved == approved } ?: return@write false
        read.candidates().filter { it.item == found.id }.forEach { tables.deleteCandidate(it.id) }
        tables.putItem(read.itemRow(found, state = ItemState.DELETED, changed = clock()))
        true
    }

    /** "Delete all customizations" (spec 22.3.8): see [CustomizationRows.deleteAll]. */
    suspend fun deleteAll(): Boolean = rows.deleteAll()

    /**
     * A command's pin (spec 22.5.2): this context and the approved revision of every active item. The store records it
     * among the open pins (at most [MAX_OPEN_PINS], the oldest going first), whose revisions it keeps until [commandEnded].
     */
    suspend fun pin(): GuidancePin = rows.write { tables ->
        val read = Decoded(tables)
        val pin = GuidancePin(context, read.active().mapNotNull { it.approved }.sorted())
        read.keepPins((read.openPins() + listOf(pin.revisions)).takeLast(MAX_OPEN_PINS))
        pin
    }

    /**
     * [pin]'s revisions with the paths that they were made at (review minor 5: a rename during the command never changes
     * what a pinned file applies to), in the store's order; a revision that "Delete all customizations" took is left out.
     */
    suspend fun pinned(pin: GuidancePin): List<Pair<String, Revision>> = rows.read { tables ->
        require(pin.context == context) { "A pin is read in its own context" }
        val read = Decoded(tables)
        pin.revisions.mapNotNull { id -> read.revision(id)?.let { it.path to it } }.sortedWith(compareBy(ORDER) { it.first })
    }

    /**
     * The command of [pin] ended (spec 22.3.1 and 22.5.2): its pin leaves the open pins, and the store keeps each item's
     * approved and previous revisions and every revision that another open pin names; a deleted item goes with its
     * revisions once no open pin names one of them. The store keeps this rule itself, whatever runs at the same time
     * (review minor 6). Returns how many rows went (items and revisions).
     */
    suspend fun commandEnded(pin: GuidancePin): Int = rows.write { tables ->
        require(pin.context == context) { "A pin is released in its own context" }
        val read = Decoded(tables)
        val open = read.openPins().toMutableList().apply { remove(pin.revisions) }
        read.keepPins(open)
        val held = open.flatten().toSet()
        var gone = 0
        for (item in read.items()) {
            val revisions = tables.revisions(item.id)
            if (item.state == ItemState.DELETED && revisions.none { it.id in held }) {
                tables.deleteItem(item.id)
                gone += 1 + revisions.size
                continue
            }
            for (revision in revisions) {
                if (revision.id != item.approved && revision.id != item.previous && revision.id !in held) {
                    tables.deleteRevision(revision.id)
                    gone++
                }
            }
        }
        gone
    }

    /** Every active item's approved revision, for an export (spec 22.3.8), with the write gate's result. */
    suspend fun approvedFiles(): List<ApprovedFile> = rows.read { tables ->
        val read = Decoded(tables)
        read.active().mapNotNull { item -> item.approved?.let(read::revision)?.let { approvedFile(item, it) } }.sortedWith(compareBy(ORDER) { it.path })
    }

    /** Item [item]'s approved revision, for a share (spec 22.3.8); null when it has none. */
    suspend fun approvedFile(item: String): ApprovedFile? = rows.read { tables ->
        val read = Decoded(tables)
        val found = read.item(item)?.takeIf { it.state == ItemState.ACTIVE } ?: return@read null
        found.approved?.let(read::revision)?.let { approvedFile(found, it) }
    }

    // The gate decides from the revision's bytes, whatever their origin: a private revision never passes.
    private fun approvedFile(item: Item, revision: Revision): ApprovedFile {
        val result = gate.check(item.path, revision.content)
        return ApprovedFile(item.id, item.path, revision.content, result.passes && !revision.private, result)
    }

    private fun approveIn(tables: CustomizationTables, ref: CandidateRef): ChangeResult {
        val read = Decoded(tables)
        val candidate = read.candidate(ref.id)?.takeIf { it.fingerprint == ref.fingerprint } ?: return ChangeResult.Changed
        val item = itemOf(read, candidate)
        if (candidate.item != null && item == null) return ChangeResult.Changed
        if (item?.approved != ref.base) return ChangeResult.Changed
        if (!fits(read, candidate.path, candidate.bytes, item?.id)) return ChangeResult.DoesNotFit
        tables.deleteCandidate(candidate.id)
        return commit(tables, item, candidate.path, candidate.bytes, candidate.fingerprint, candidate.origin, !candidate.gate.passes)
    }

    // A new approved revision of [item], or of a new item at [path]; the item's approved revision becomes its previous.
    private fun commit(tables: CustomizationTables, item: Item?, path: String, bytes: ByteArray, fingerprint: String, origin: Origin, private: Boolean): ChangeResult {
        val read = Decoded(tables)
        val itemId = item?.id ?: newId()
        val revision = newId()
        val now = clock()
        if (item == null) {
            tables.putItem(ItemRow(itemId, ItemKind.INSTRUCTIONS.wire, ItemState.ACTIVE.wire, now, RowCodec.itemPayload(RowCodec.ItemPayload(path))))
        }
        tables.putRevision(RevisionRow(revision, itemId, now, RowCodec.revisionPayload(bytes, fingerprint, origin, private, item?.approved, path)))
        val current = item ?: Item(itemId, ItemKind.INSTRUCTIONS, ItemState.ACTIVE, now, path, null, null)
        tables.putItem(read.itemRow(current, path = path, approved = revision, previous = current.approved, changed = now))
        return ChangeResult.Done(itemId, revision)
    }

    // The item that a candidate belongs to now: its own, or for a new file the active item that took its path meanwhile.
    private fun itemOf(read: Decoded, candidate: Candidate): Item? =
        if (candidate.item != null) read.item(candidate.item)?.takeIf { it.state == ItemState.ACTIVE } else read.activeAt(candidate.path)

    // Whether the always-on files would fit with [bytes] at [path] in place of [replacing]'s approved revision.
    private fun fits(read: Decoded, path: String, bytes: ByteArray, replacing: String?): Boolean {
        val next = InstructionsFormat.read(path, bytes) as? InstructionsRead.Used ?: return true
        if (next.applies != Applies.Always) return true
        val others = read.active().filter { it.id != replacing && it.path != path }.mapNotNull { item ->
            val revision = item.approved?.let(read::revision) ?: return@mapNotNull null
            (InstructionsFormat.read(item.path, revision.content) as? InstructionsRead.Used)?.takeIf { it.applies == Applies.Always }?.let { item.path to it.body }
        }
        // The run's redactor with a vault of its own, as the write gate's check has: each check stands alone.
        return GuidanceText.alwaysOnFits(others + (path to next.body), Redactor(Vault()))
    }

    private fun summary(candidate: Candidate) =
        CandidateSummary(
            candidate.id, candidate.item, candidate.path, candidate.origin, candidate.importId, candidate.gate, candidate.createdMillis,
            candidate.fingerprint, candidate.base,
        )

    private fun text(bytes: ByteArray): String? = (TextFile.read(bytes) as? TextRead.Text)?.text

    override fun toString(): String = "CustomizationStore(context=${context::class.simpleName})"

    companion object {
        /** The store's order (spec 22.5.1): the always-on file first, then by path. */
        val ORDER: Comparator<String> = compareBy<String> { it != Layout.ALWAYS_ON }.thenBy { it }

        /** How many open pins the store keeps; the conversation holds one goal at a time, so older ones are a lost command's. */
        const val MAX_OPEN_PINS = 16
    }
}

/**
 * The rows of one transaction, decoded (plan 8C): each row whose payload, kind or state this version cannot read is
 * counted in [unreadable] and left out.
 */
internal class Decoded(private val tables: CustomizationTables) {
    var unreadable = 0
        private set

    fun items(): List<Item> = tables.items().mapNotNull(::item)

    fun active(): List<Item> = items().filter { it.state == ItemState.ACTIVE }

    fun activeAt(path: String): Item? = active().firstOrNull { it.path == path }

    fun item(id: String): Item? = tables.item(id)?.let(::item)

    fun revision(id: String): Revision? = tables.revision(id)?.let(::revision)

    fun candidates(): List<Candidate> = tables.candidates().mapNotNull(::candidate)

    fun candidate(id: String): Candidate? = tables.candidate(id)?.let(::candidate)

    fun ignored(usage: String): Set<String> = tables.usage(usage)?.payload?.let(RowCodec::usage)?.ignored.orEmpty().toSet()

    fun importsSeen(): Int = tables.usage(UsageIds.IMPORTS)?.payload?.let(RowCodec::usage)?.imports ?: 0

    fun countImport(number: Int) {
        tables.putUsage(UsageRow(UsageIds.IMPORTS, RowCodec.usagePayload(RowCodec.UsagePayload(imports = number))))
    }

    /** The open commands' pins, each as its revisions' ids, oldest first. */
    fun openPins(): List<List<String>> = tables.usage(UsageIds.PINS)?.payload?.let(RowCodec::usage)?.pins.orEmpty()

    fun keepPins(pins: List<List<String>>) {
        tables.putUsage(UsageRow(UsageIds.PINS, RowCodec.usagePayload(RowCodec.UsagePayload(pins = pins))))
    }

    /** [item]'s row with the changes given; its kind and its path's payload stay. */
    fun itemRow(
        item: Item,
        path: String = item.path,
        approved: String? = item.approved,
        previous: String? = item.previous,
        state: ItemState = item.state,
        changed: Long = item.changedMillis,
    ) = ItemRow(item.id, item.kind.wire, state.wire, changed, RowCodec.itemPayload(RowCodec.ItemPayload(path, approved, previous)))

    private fun item(row: ItemRow): Item? {
        val payload = row.payload?.let(RowCodec::item)
        val kind = ItemKind.of(row.kind)
        val state = ItemState.of(row.state)
        if (payload == null || kind == null || state == null) return null.also { unreadable++ }
        return Item(row.id, kind, state, row.changedMillis, payload.path, payload.approved, payload.previous)
    }

    private fun revision(row: RevisionRow): Revision? {
        val part = row.payload?.let(RowCodec::revision) ?: return null.also { unreadable++ }
        return Revision(row.id, row.item, row.createdMillis, part.content, part.fingerprint, part.origin, part.private, part.base, part.path)
    }

    private fun candidate(row: CandidateRow): Candidate? {
        val part = row.payload?.let(RowCodec::candidate) ?: return null.also { unreadable++ }
        return Candidate(row.id, row.item, row.importId, row.createdMillis, part.bytes, part.fingerprint, part.origin, part.base, part.path, part.gate)
    }
}
