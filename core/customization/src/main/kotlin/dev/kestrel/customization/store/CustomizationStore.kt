package dev.kestrel.customization.store

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineMatcher
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.customization.conversion.MemoryConversion
import dev.kestrel.customization.format.InstructionsFormat
import dev.kestrel.customization.format.InstructionsRead
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.format.RoutineRead
import dev.kestrel.customization.format.SkillRead
import dev.kestrel.customization.format.TextFile
import dev.kestrel.customization.format.TextRead
import dev.kestrel.customization.gate.WriteGate
import dev.kestrel.customization.memory.MemoryFiles
import dev.kestrel.customization.memory.OwnChanges
import dev.kestrel.customization.review.LineDiff
import dev.kestrel.customization.review.Notice
import dev.kestrel.customization.review.Notices
import dev.kestrel.customization.skills.SkillOperations
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault

/**
 * The store of customizations of one [context] (main spec 22.3; D38 and D39; plans 8C, 8D, 8E and 8F): instructions and
 * memory files, the structured `facts` items, and skill folders with their routines ([skills]); every approved revision
 * is committed by [StoreWrite]'s one rule, which keeps a private item private. Prompts read only approved revisions,
 * through a command's pin ([pin], [pinned]); a candidate is pending until the owner approves it, and its approval is
 * one transaction that checks that the candidate, its path, its fingerprint and the item's approved revision are still
 * what the screen showed ([approve]); "Approve all" is that check for each candidate of one import ([approveAll]); the
 * owner's own edits are approved at once, with the same check of their base ([save]). Every change of what is approved
 * gives an item only a path that no other active item has, and approves an always-on instructions file only when the
 * always-on files still fit their budget ([GuidanceText.alwaysOnFits]). Revisions are deleted only when a command ends
 * ([commandEnded]), and never one that an open pin names: the store records each pin that it gives, and each item keeps
 * its approved and previous revisions. A row that fails its check is counted and left out.
 */
class CustomizationStore(
    val context: CustomizationContext,
    rows: CustomizationRows,
    private val clock: () -> Long,
    /**
     * The steps of every group that someone outside the store stages (plan 8H's whole-plan review), which its approvals
     * and drops run: the learning loop's for every store that Kestrel makes. Required, so that no store is made without
     * deciding them; a group whose origin needs steps that none of them owns is refused loudly ([stepsOf]).
     */
    private val groupSteps: List<CandidateGroupSteps>,
    private val newId: () -> String = Ids::random,
    /** The store's write gate, which its module's readers of what may leave it share (plan 8F: "Write to the folder…"). */
    internal val gate: WriteGate = WriteGate(),
) {
    // Each transaction reads the usage rows at most once (plan cln-99).
    private val rows: CustomizationRows = UsageReadOnce.of(rows)

    /** The folder's transactions (plan 8D), over the same rows. */
    val folder: FolderOperations = FolderOperations(this.rows, clock, newId, gate)

    /** The skills' and routines' operations (spec 22.6; plan 8F), in this store's transactions. */
    val skills: SkillOperations = SkillOperations(this)

    suspend fun view(): StoreView = rows.read { tables ->
        val read = Decoded(tables, clock())
        val items = read.active().map { item ->
            val approved = item.approved?.let(read::revision)
            ItemSummary(
                item.id, item.kind, item.path, item.approved, approved?.private ?: false,
                approved?.let { ItemRead.of(item.path, it.content) }, item.previous != null, item.changedMillis,
            )
        }.sortedWith(compareBy(ORDER) { it.path })
        val pending = read.candidates().sortedWith(PENDING_ORDER).map(::summary)
        StoreView(items, pending, read.unreadable)
    }

    /** The item that revision [revision] belongs to, also after a rename (plan 8C); null once the store let the revision go. */
    suspend fun itemOfRevision(revision: String): String? = rows.read { tables -> tables.revision(revision)?.item }

    suspend fun itemDetail(id: String): ItemDetail? = rows.read { tables ->
        val read = Decoded(tables, clock())
        val item = read.item(id)?.takeIf { it.state == ItemState.ACTIVE } ?: return@read null
        val approved = item.approved?.let(read::revision)
        ItemDetail(item, approved, item.previous?.let(read::revision), approved?.let { text(it.content) })
    }

    /** What the review shows of candidate [id], against its item's approved revision now; null once it is no longer pending. */
    suspend fun review(id: String): CandidateReview? = rows.read { tables ->
        val read = Decoded(tables, clock())
        val candidate = read.candidate(id) ?: return@read null
        val item = itemOf(read, candidate)
        val path = item?.path ?: candidate.path
        val base = item?.approved?.let(read::revision)
        val text = text(candidate.bytes)
        val itemRead = ItemRead.of(path, candidate.bytes)
        CandidateReview(
            candidate = summary(candidate),
            path = path,
            text = text,
            baseText = base?.let { text(it.content) },
            baseOutdated = base?.id != candidate.base,
            diff = text?.let { LineDiff.of(base?.let { b -> text(b.content) }, it) }.orEmpty(),
            notices = Notices.of(text.orEmpty(), candidate.gate) + kindNotices(read, candidate, path, itemRead, base),
            read = itemRead,
            fits = candidate.kind == CandidateKind.DELETION || fits(read, path, candidate.bytes, item?.id),
            ref = CandidateRef(candidate.id, candidate.path, candidate.fingerprint, base?.id),
        )
    }

    /**
     * Stages [files] of one import named [name] as candidates (spec 22.3.8), each against its item's approved revision,
     * in one transaction; bytes equal to the approved revision, to a pending candidate of the same path, or to an ignored
     * version are skipped. Every file is at an item path that the import's checks passed (`ZipImport`). Each import
     * gets the next number of the store's count of imports, also when an earlier import was dropped. Its candidates have
     * the transaction's one time and keep the order of [files] by their index (plan 8E).
     */
    suspend fun stage(name: String, files: List<StagedFile>): StageResult = rows.write { tables ->
        val write = transaction(tables)
        val read = write.read
        val number = read.importsSeen() + 1
        val importId = write.newId()
        val origin = Origin.Import(number, name)
        val staged = mutableListOf<String>()
        val skipped = mutableListOf<SkippedFile>()
        val pending = read.candidates().map { it.path to it.fingerprint }.toMutableSet()
        for (file in files) {
            require(Layout.check(file.path) is PathCheck.Item) { "Only an item's path is staged" }
            val fingerprint = Fingerprint.of(file.bytes)
            val item = read.activeAt(file.path)
            val approved = item?.approved?.let(read::revision)
            val reason = when {
                approved?.fingerprint == fingerprint -> SkipReason.APPROVED
                (file.path to fingerprint) in pending -> SkipReason.PENDING
                fingerprint in read.ignored(item, file.path) -> SkipReason.IGNORED
                else -> null
            }
            if (reason != null) {
                skipped += SkippedFile(file.path, reason)
                continue
            }
            write.stage(item, file.path, file.bytes, importId, origin, staged.size, fingerprint)
            pending += file.path to fingerprint
            staged += file.path
        }
        read.countImport(number)
        StageResult(importId, number, staged, skipped)
    }

    /** "Approve" (spec 22.3.4): one compare and set on what the screen showed ([ref]). */
    suspend fun approve(ref: CandidateRef): ChangeResult = rows.write { tables -> approveIn(transaction(tables), ref) }

    /** "Approve all" of import [importId] (spec 22.3.4): each candidate of [refs] that is still pending, by its own compare and set. */
    suspend fun approveAll(importId: String, refs: List<CandidateRef>): List<ChangeResult> = refs.map { ref ->
        rows.write { tables ->
            val write = transaction(tables)
            val candidate = write.read.candidate(ref.id)
            if (candidate == null || candidate.importId != importId) ChangeResult.Changed else approveIn(write, ref)
        }
    }

    /**
     * "Ignore this version" (spec 22.3.4), when the candidate is still what the screen showed: its fingerprint is kept for
     * its item, or for its path while no item has that path, and the candidate goes.
     */
    suspend fun ignore(ref: CandidateRef): Boolean = rows.write { tables ->
        val read = Decoded(tables, clock())
        val candidate = shown(read, ref) ?: return@write false
        // A deletion's "Ignore this version" keeps the item and records no version (plan 8D).
        if (candidate.kind != CandidateKind.DELETION) read.ignore(itemOf(read, candidate), candidate.path, candidate.fingerprint)
        tables.deleteCandidate(candidate.id)
        true
    }

    /**
     * "Drop this import" (spec 22.3.4), or "Drop this draft" (plan 8H): the candidates of [importId] that are still pending;
     * returns how many. Whoever staged the group takes its steps in the same transaction ([CandidateGroupSteps.dropped]).
     */
    suspend fun dropImport(importId: String): Int = rows.write { tables ->
        val write = transaction(tables)
        val dropped = write.read.candidates().filter { it.importId == importId }
        val steps = dropped.map { it.origin }.distinct().flatMap(::stepsOf).distinct()
        dropped.forEach { tables.deleteCandidate(it.id) }
        steps.forEach { it.dropped(write, importId, dropped) }
        dropped.size
    }

    /**
     * The owner's edit in Kestrel's editor (spec 22.3.4): Kestrel's own revision, approved at once, if its base still holds.
     * A new path is a rename, and the item leaves its old path by the rule of every item that leaves one ([Decoded.leave]).
     * Its [privacy] is the draft's: [Privacy.PRIVATE] for a draft that a suggestion made from the owner's route notes, as
     * its Accept would make it (Task 12's review I2 of plan 8E), else [Privacy.INHERIT]. Every line of it is the owner's (plan 8H).
     */
    suspend fun save(edit: OwnEdit, privacy: Privacy = Privacy.INHERIT): ChangeResult =
        rows.write { tables -> edit(transaction(tables), edit, Origin.OwnerEditor, privacy, LineOrigin.OWNER) }

    /**
     * Kestrel's own revision of [edit] (spec 22.3.4), approved at once if its base still holds, by [privacy]: every
     * revision of the owner's memory that Kestrel makes (plan 8E), with the provenance per line of [lines] (plan 8H). One
     * [kestrelWrites] transaction.
     */
    suspend fun commitKestrel(edit: OwnEdit, privacy: Privacy, lines: LineOrigin): ChangeResult = kestrelWrites { it.commit(edit, privacy, lines) }

    /**
     * One write transaction of Kestrel's own revisions (plan 8E): [block] reads the memory and the active items' paths as
     * they are in this transaction and commits Kestrel's revisions, so that no other change of the store comes between
     * what it read and what it wrote (the debug canaries' check of the owner's memory and their writes, review C2 of
     * Task 11). When [block] throws, nothing of it is written. The [KestrelWrites] serves only inside [block].
     */
    suspend fun <T> kestrelWrites(block: (KestrelWrites) -> T): T = rows.write { tables -> block(KestrelWrites(transaction(tables))) }

    /** What one [kestrelWrites] transaction reads and writes. */
    inner class KestrelWrites internal constructor(private val write: StoreWrite) {
        /** The memory as approved in this transaction, in the store's order, as [memory] gives it. */
        fun memory(): List<MemoryFile> = memoryOf(write.read)

        /** The paths of the active items in this transaction. */
        fun paths(): Set<String> = write.read.active().map { it.path }.toSet()

        /** The approved routines that Kestrel can use in this transaction, in the store's order (plan 8F). */
        fun routines(): List<Routine> = routineItems().map { it.second }

        /** [routines] with their items, which a routine's save gives a new revision (plan 8F, fix 93). */
        internal fun routineItems(): List<Pair<Item, Routine>> = SkillOperations.routines(write.read)

        /** Kestrel's own revision of [edit], approved at once if its base still holds, by [privacy], with [lines]' provenance. */
        fun commit(edit: OwnEdit, privacy: Privacy, lines: LineOrigin): ChangeResult = edit(write, edit, Origin.Kestrel, privacy, lines)

        override fun toString(): String = "KestrelWrites"
    }

    /**
     * The owner's explicit publication of item [item] (plan 8E), while its approved revision is still [approved]: the one
     * operation that makes a private item's approved content public, as a new revision of the same bytes, and only when the
     * write gate passes them and they fit their path's limit ([fitsTheFolder]; plan 8F, "Changes to the design" 14). A
     * `facts` item stays in the store: its entries leave as Markdown files by `FactsPublisher`. Plan 8F's "Write to the
     * folder…" calls it, and then plan 8D's `FolderSync.changed()`, which publishes the revision.
     */
    suspend fun publish(item: String, approved: String): PublishResult = rows.write { tables ->
        val write = transaction(tables)
        val found = write.read.item(item)?.takeIf { it.state == ItemState.ACTIVE && it.approved == approved } ?: return@write PublishResult.Changed
        if (found.kind == ItemKind.FACTS) return@write PublishResult.StoreOnly
        val revision = write.approvedOf(found) ?: return@write PublishResult.Changed
        if (!revision.private) return@write PublishResult.Changed
        if (!fitsTheFolder(found.path, revision.content.size)) return@write PublishResult.TooLarge
        val result = gate.check(found.path, revision.content)
        if (!result.passes) return@write PublishResult.Gate(result)
        PublishResult.Done(write.published(found, revision).revision)
    }

    /** The owner's memory as approved now (spec 22.5.5), in the store's order, for the Memory tab, the boost words and Kestrel's own requests. */
    suspend fun memory(): List<MemoryFile> = rows.read { tables -> memoryOf(Decoded(tables, clock())) }

    // The memory as approved in one transaction's rows, in the store's order.
    private fun memoryOf(read: Decoded): List<MemoryFile> = MemoryFiles.active(read).map { it.memory.file() }

    /**
     * The memory that the command of [pin] reads (spec 22.5.2), in the store's order ([pinned]'s), each revision at the path
     * that it was made at: what it pinned, with its own changes on top ([OwnChanges]).
     */
    suspend fun pinnedMemory(pin: GuidancePin): List<MemoryFile> = rows.read { tables ->
        val read = Decoded(tables, clock())
        val own = read.openPins().getOrNull(read.openPin(pin))?.own.orEmpty()
        OwnChanges.on(pinnedIn(read, pin), own.mapNotNull { write -> read.revision(write.revision)?.let { OwnChanges.Made(write.base?.let(read::revision), it) } })
    }

    /** One write transaction of this store for its own module's writers (plan 8E): the memory's writer, the suggestions, the conversion. */
    internal suspend fun <T> writing(block: (StoreWrite) -> T): T = rows.write { tables -> block(transaction(tables)) }

    /** One read transaction of this store's decoded rows for its own module's readers (plan 8E). */
    internal suspend fun <T> reading(block: (Decoded) -> T): T = rows.read { tables -> block(Decoded(tables, clock())) }

    /**
     * "Undo" (spec 22.3.4): the previous approved revision becomes the approved one again, once, at the path that it was
     * made at, so that the screen, the budget's check and a pin read it at one path; by the rules of every change of what
     * is approved ([admits]). An undo across a rename leaves the path that it undoes ([Decoded.leave]). A private item stays
     * private: [StoreWrite.undone] applies the commit's rule (plan 8E).
     */
    suspend fun undo(item: String, approved: String): ChangeResult = rows.write { tables ->
        val write = transaction(tables)
        val found = write.read.item(item)?.takeIf { it.state == ItemState.ACTIVE && it.approved == approved } ?: return@write ChangeResult.Changed
        val previous = found.previous?.let(write.read::revision) ?: return@write ChangeResult.Changed
        admits(write.read, found, previous.path, previous.content)?.let { return@write it }
        // Undo is a change of what is approved like any other: the store's one rule keeps a private item private (review round 2).
        write.undone(found, previous)
    }

    /**
     * Deletes item [item] (spec 22.3.8 and 22.4.5) when its approved revision is still [approved]: it leaves every list
     * at once, with its pending candidates; its revisions stay until the command that may have pinned them ends. Every
     * version that the store holds for it (its ignored versions, its approved revision's, the bytes of the folder's
     * candidates that go with it and every version that Kestrel wrote for it) and [folderFingerprints] that the last scan
     * read at its path are kept as ignored versions of its path, so that the next scan does not offer them back (spec
     * 22.4.3). The store's one deletion ([deleteItems]) with this one item.
     */
    suspend fun delete(item: String, approved: String?, folderFingerprints: Set<String> = emptySet()): Boolean =
        rows.write { tables -> transaction(tables).deleteItems(mapOf(item to approved), members = null, mapOf(item to folderFingerprints)) }

    /**
     * "Delete all customizations" (spec 22.3.8): see [CustomizationRows.deleteAll]. The memory is customizations, so its
     * old keys and their markers go in the same transaction ([MemoryConversion.deleteOld], Task 13's review of plan 8E).
     */
    suspend fun deleteAll(): Boolean = rows.deleteAll(MemoryConversion::deleteOld)

    /**
     * A command's pin (spec 22.5.2): this context and the approved revision of every active item. The store records it
     * among the open pins (at most [MAX_OPEN_PINS], the oldest going first), whose revisions it keeps until [commandEnded].
     */
    suspend fun pin(): GuidancePin = rows.write { tables ->
        val read = Decoded(tables, clock())
        val pin = GuidancePin(context, read.active().mapNotNull { it.approved }.sorted())
        read.keepPins(read.openPins() + OpenPin(pin.revisions))
        pin
    }

    /**
     * [pin]'s revisions with the paths that they were made at (review minor 5: a rename during the command never changes
     * what a pinned file applies to), in the store's order; a revision that "Delete all customizations" took is left out.
     */
    suspend fun pinned(pin: GuidancePin): List<Pair<String, Revision>> = rows.read { tables -> pinnedIn(Decoded(tables, clock()), pin) }

    // [pin]'s revisions in [read]'s transaction, as [pinned] gives them.
    internal fun pinnedIn(read: Decoded, pin: GuidancePin): List<Pair<String, Revision>> {
        require(pin.context == context) { "A pin is read in its own context" }
        return pin.revisions.mapNotNull { id -> read.revision(id)?.let { it.path to it } }.sortedWith(compareBy(ORDER) { it.first })
    }

    /** Revision [id] when [pin] holds it (plan 8F: a skill's file that the model loads), at the path that it was made at; else null. */
    suspend fun pinnedRevision(pin: GuidancePin, id: String): Revision? = rows.read { tables ->
        require(pin.context == context) { "A pin is read in its own context" }
        if (id in pin.revisions) Decoded(tables, clock()).revision(id) else null
    }

    /**
     * The command of [pin] ended (spec 22.3.1 and 22.5.2): its pin leaves the open pins, and the store keeps each item's
     * approved and previous revisions and every revision that another open pin names; a deleted item goes with its
     * revisions once no open pin names one of them. The store keeps this rule itself, whatever runs at the same time
     * (review minor 6). A deleted item's usage rows go with it: its deletion dropped them, and a use that a command
     * recorded after it by a pinned revision goes now, for every item that goes by one read of the usage rows (plan 8H).
     * It decides from the plain columns, the items' states and the revisions' items, read once each, and decrypts only the
     * active items, whose approved and previous revisions stay (plan cln-99): a deleted item's payload and a revision's
     * content are never needed for it. Returns how many items and revisions went.
     */
    suspend fun commandEnded(pin: GuidancePin): Int = rows.write { tables ->
        require(pin.context == context) { "A pin is released in its own context" }
        val read = Decoded(tables, clock())
        val ended = read.openPin(pin)
        val open = read.openPins().filterIndexed { index, _ -> index != ended }
        read.keepPins(open)
        val held = open.flatMap { it.held }.toSet()
        val revisions = tables.revisionHeads().groupBy({ it.item }, { it.id })
        val deleted = tables.itemHeads()
            .filter { it.state == ItemState.DELETED.wire && revisions[it.id].orEmpty().none(held::contains) }
            .map { it.id }
            .toSet()
        for (item in deleted) {
            tables.deleteItem(item)
            tables.deleteUsage(item)
        }
        UseRows.dropItems(tables, deleted)
        var gone = deleted.sumOf { 1 + revisions[it].orEmpty().size }
        for (item in read.active()) {
            for (revision in revisions[item.id].orEmpty()) {
                if (revision != item.approved && revision != item.previous && revision !in held) {
                    tables.deleteRevision(revision)
                    gone++
                }
            }
        }
        gone
    }

    /** Every active item's approved revision, for an export (spec 22.3.8), with the write gate's result. */
    suspend fun approvedFiles(): List<ApprovedFile> = rows.read { tables ->
        val read = Decoded(tables, clock())
        read.active().mapNotNull { item -> item.approved?.let(read::revision)?.let { approvedFile(item, it) } }.sortedWith(compareBy(ORDER) { it.path })
    }

    /** Item [item]'s approved revision, for a share (spec 22.3.8); null when it has none. */
    suspend fun approvedFile(item: String): ApprovedFile? = rows.read { tables ->
        val read = Decoded(tables, clock())
        val found = read.item(item)?.takeIf { it.state == ItemState.ACTIVE } ?: return@read null
        found.approved?.let(read::revision)?.let { approvedFile(found, it) }
    }

    // The gate decides from the revision's bytes, whatever their origin: a private revision never passes.
    private fun approvedFile(item: Item, revision: Revision): ApprovedFile =
        ApprovedFile.checked(gate, item.id, item.path, revision.content, revision.private)

    // A candidate applies at its item's path now, which the review showed: a rename of the item meanwhile stays. Whoever
    // staged its group takes its steps after the commit, in the same transaction ([CandidateGroupSteps.approved]).
    private fun approveIn(write: StoreWrite, ref: CandidateRef): ChangeResult {
        val read = write.read
        val candidate = shown(read, ref) ?: return ChangeResult.Changed
        val item = itemOf(read, candidate)
        if (candidate.item != null && item == null) return ChangeResult.Changed
        if (item?.approved != ref.base) return ChangeResult.Changed
        if (candidate.kind == CandidateKind.DELETION) {
            if (item == null || !write.deleteItems(mapOf(item.id to item.approved), members = null, fingerprints = emptyMap())) return ChangeResult.Changed
            return ChangeResult.Deleted(item.id)
        }
        val path = item?.path ?: candidate.path
        admits(read, item, path, candidate.bytes)?.let { return it }
        val drafted = candidate.origin as? Origin.Drafted
        if (drafted != null && overlaps(read, path, candidate.bytes)) return ChangeResult.Overlaps
        val steps = stepsOf(candidate.origin)
        write.tables.deleteCandidate(candidate.id)
        val done = if (drafted == null) {
            // The owner's approval makes the candidate's lines his (plan 8H, "Changes to the design" 4).
            write.commit(item, path, candidate.bytes, candidate.origin, Privacy.INHERIT, LineOrigin.OWNER, candidate.fingerprint)
        } else {
            // Plan 8H, decision 15: a drafted file is the learning loop's idea, so its approval commits Kestrel's own
            // private revision, learned, stamped now.
            write.commit(item, path, candidate.bytes, Origin.Kestrel, Privacy.PRIVATE, LineOrigin.All(Provenance.LEARNED), candidate.fingerprint).also { learned ->
                UseRows.putItem(write.tables, write.newId(), ItemUsage(learned.item, Provenance.LEARNED, since = UseStamp(read.now, UseRows.verified(write.tables))))
            }
        }
        steps.forEach { it.approved(write, candidate) }
        return done
    }

    // The steps that own the groups of [origin]; it fails before anything is written when the origin needs steps that none
    // of [groupSteps] owns, so that no drafted group is approved or dropped without its owner's policy.
    private fun stepsOf(origin: Origin): List<CandidateGroupSteps> = groupSteps.filter { it.owns(origin) }.also { owners ->
        check(!origin.needsGroupSteps || owners.isNotEmpty()) { "No group steps own the origin of this group" }
    }

    // Whether an approved routine overlaps the drafted routine of [bytes] at [path] by now, by its name or a phrasing (plan
    // 8H, decision 15): a drafted routine replaces none.
    private fun overlaps(read: Decoded, path: String, bytes: ByteArray): Boolean {
        if (ItemKinds.ofPath(path) != ItemKind.ROUTINE) return false
        val drafted = (RoutineFormat.read(bytes) as? RoutineRead.Used)?.routine ?: return false
        return SkillOperations.routines(read).any { (_, routine) ->
            Normalizer.normalize(routine.name) == Normalizer.normalize(drafted.name) ||
                routine.phrasings.any { approved -> drafted.phrasings.any { RoutineMatcher.phrasingsOverlap(approved, it) } }
        }
    }

    // The candidate of [ref] while it is still what the screen showed: its id, the path that it was staged at, and its
    // fingerprint; [approveIn] compares its base too.
    private fun shown(read: Decoded, ref: CandidateRef): Candidate? =
        read.candidate(ref.id)?.takeIf { it.path == ref.path && it.fingerprint == ref.fingerprint }

    // The one rule of every change of what is approved, a save, an approval and an undo: [item] (null for a new one) may
    // have [bytes] at [path] only when the path makes an item of its kind, no other active item has that path, and the
    // always-on files still fit.
    private fun admits(read: Decoded, item: Item?, path: String, bytes: ByteArray): ChangeResult? = when {
        item != null && ItemKinds.ofPath(path) != item.kind -> ChangeResult.KindChanged
        read.activeAt(path).let { it != null && it.id != item?.id } -> ChangeResult.PathTaken
        !fits(read, path, bytes, item?.id) -> ChangeResult.DoesNotFit
        else -> null
    }

    // An edit approved at once (spec 22.3.4), the owner's in Kestrel's editor or Kestrel's own, from [origin] by [privacy]
    // with [lines]' provenance: at an item's path, while its base still holds, by the rules of every change of what is
    // approved ([admits]).
    private fun edit(write: StoreWrite, edit: OwnEdit, origin: Origin, privacy: Privacy, lines: LineOrigin): ChangeResult {
        if (Layout.check(edit.path) !is PathCheck.Item) return ChangeResult.BadPath
        val read = write.read
        val item = when (edit.item) {
            null -> null
            else -> read.item(edit.item)?.takeIf { it.state == ItemState.ACTIVE } ?: return ChangeResult.Changed
        }
        if (item?.approved != edit.base) return ChangeResult.Changed
        val bytes = edit.text.encodeToByteArray()
        admits(read, item, edit.path, bytes)?.let { return it }
        return write.commit(item, edit.path, bytes, origin, privacy, lines)
    }

    // One write transaction over [tables]: its one [Decoded], at the one time that the store's clock gives it (plan 8E),
    // which every row that the transaction writes takes.
    private fun transaction(tables: CustomizationTables): StoreWrite = StoreWrite(Decoded(tables, clock()), newId, gate)

    // The item that a candidate belongs to now: its own, or for a new file the active item that took its path meanwhile.
    private fun itemOf(read: Decoded, candidate: Candidate): Item? =
        if (candidate.item != null) read.item(candidate.item)?.takeIf { it.state == ItemState.ACTIVE } else read.activeAt(candidate.path)

    // What the review notices of a skill's or a routine's candidate at [path] besides its text's (spec 22.3.4 and 22.6.4;
    // plan 8F): a used SKILL.md's files, allowed-tools, version against the approved [base] and scripts; a used routine's steps.
    private fun kindNotices(read: Decoded, candidate: Candidate, path: String, itemRead: ItemRead?, base: Revision?): List<Notice> = when (itemRead) {
        is ItemRead.Skill -> (itemRead.read as? SkillRead.Used)?.let { used ->
            val approved = base?.let { (ItemRead.of(it.path, it.content) as? ItemRead.Skill)?.read as? SkillRead.Used }?.head
            Notices.skill(used.head, approved, skillFiles(read, candidate, path))
        }.orEmpty()
        is ItemRead.Routine -> (itemRead.read as? RoutineRead.Used)?.let { Notices.routine(it.routine) }.orEmpty()
        else -> emptyList()
    }

    // The other files of the skill folder of a SKILL.md candidate at [path], by their paths in the folder, as its approval
    // would leave it: the folder's active items and the files that the candidate's own import or scan staged with it.
    private fun skillFiles(read: Decoded, candidate: Candidate, path: String): List<String> {
        val folder = path.substringBeforeLast('/') + "/"
        val staged = read.candidates().filter { it.origin == candidate.origin && it.importId == candidate.importId && it.kind != CandidateKind.DELETION }
        return (read.active().map { it.path } + staged.map { it.path })
            .filter { it.startsWith(folder) && it != path }
            .map { it.removePrefix(folder) }
            .distinct()
            .sorted()
    }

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
            candidate.fingerprint, candidate.base, candidate.kind, candidate.source,
        )

    private fun text(bytes: ByteArray): String? = (TextFile.read(bytes) as? TextRead.Text)?.text

    override fun toString(): String = "CustomizationStore(context=${context::class.simpleName})"

    companion object {
        /**
         * The store's order (spec 22.5.1 and 22.3.5): the always-on file first, then the structured `facts` items, then by
         * path, so that the memory's order puts the `facts` items before the files.
         */
        val ORDER: Comparator<String> = compareBy<String> { it != Layout.ALWAYS_ON }.thenBy { Layout.factsName(it) == null }.thenBy { it }

        /** How many open pins the store keeps; the conversation holds one goal at a time, so older ones are a lost command's. */
        const val MAX_OPEN_PINS = 16

        // The review's order of the pending candidates (spec 22.3.4; plan 8E): by their staging, its time and then its
        // import's number (a scan's have none), so that one import's candidates stay together in the order of the imports,
        // and within it by the order in which it staged them; a row of plans 8C and 8D, whose index is 0, by its path.
        private val PENDING_ORDER: Comparator<Candidate> = compareBy<Candidate>(
            { it.createdMillis },
            { (it.origin as? Origin.Import)?.number ?: 0 },
            { it.index },
            { it.path },
        )
    }
}

/**
 * The rows of one transaction, decoded (plan 8C): each row whose payload, kind or state this version cannot read is
 * counted in [unreadable] and left out.
 */
internal class Decoded(val tables: CustomizationTables, val now: Long) {
    var unreadable = 0
        private set

    fun items(): List<Item> = tables.items().mapNotNull(::item)

    /** The active items, decrypted by the plain state alone, so that no deleted item's payload is read (plan cln-99). */
    fun active(): List<Item> = tables.items(ItemState.ACTIVE.wire).mapNotNull(::item)

    fun activeAt(path: String): Item? = active().firstOrNull { it.path == path }

    fun item(id: String): Item? = tables.item(id)?.let(::item)

    fun revision(id: String): Revision? = tables.revision(id)?.let(::revision)

    fun candidates(): List<Candidate> = tables.candidates().mapNotNull(::candidate)

    fun candidate(id: String): Candidate? = tables.candidate(id)?.let(::candidate)

    /** The ignored versions of a file at [path]: [item]'s, or while no item has the path, the path's. */
    fun ignored(item: Item?, path: String): Set<String> = if (item != null) ignoredOf(item.id) else newPaths()[path].orEmpty().toSet()

    /**
     * The one rule of every version that the store holds for [item] (spec 22.4.3), which a deletion and "Delete all
     * customizations" keep as ignored versions of its path: the versions ignored for it, the bytes of the folder's
     * candidates that go with it, and every version that Kestrel wrote for it into a folder. A deletion's empty bytes are
     * no version of the file, as its "Ignore this version" records none. [candidates] are the transaction's, which the
     * caller reads once for every item that it asks about.
     */
    fun held(item: Item, candidates: List<Candidate>): Set<String> {
        val folderVersions = candidates.filter { it.item == item.id && it.origin == Origin.Folder && it.kind != CandidateKind.DELETION }.map { it.fingerprint }
        return ignored(item, item.path) + folderVersions + item.folder?.kestrels().orEmpty()
    }

    /**
     * The one rule of an item that leaves its path: a deletion, a rename ([StoreWrite]'s commit) and an undo across a
     * rename (spec 22.4.3 and 22.4.5). Kestrel never deletes or renames a file in the folder, so a file at the path stays
     * there with no item, and the bytes that can be outside the store become ignored versions of the path, so that the next
     * scan does not offer that file back as a new file: every version that the store holds for the item ([held]: versions
     * ignored from a folder or an import, the folder's candidates and what Kestrel published), the evidence of bytes outside
     * the store ([Item.outside]), [folderFingerprints], the bytes that the caller read at the path, and the approved
     * revision's bytes when they can be outside: a revision that is not private (an export or a share, which the store does
     * not see, may hold it), one from a folder or an import, or one whose bytes are in the evidence. A private revision with
     * no evidence was never published, exported or shared and came from no folder or import, so its bytes cannot be in a
     * folder, and it adds nothing (plan 8E, the second round of Task 11's review, M2). [candidates] are the transaction's.
     * Returns the versions that it keeps as ignored at the path, which the learning loop's removal of a skill folder
     * records (plan 8H).
     */
    fun leave(item: Item, candidates: List<Candidate>, folderFingerprints: Set<String>): Set<String> {
        val approved = item.approved?.let(::revision)?.takeIf { !it.private || it.origin.outside || it.fingerprint in item.outside }
        val held = held(item, candidates) + item.outside + setOfNotNull(approved?.fingerprint) + folderFingerprints
        held.forEach { ignore(null, item.path, it) }
        return held
    }

    /**
     * [item]'s evidence of bytes outside the store ([Item.outside]) with [fingerprint], newest last: at most
     * [Item.OUTSIDE_KEPT] fingerprints besides those of the [approved] and [previous] revisions, which it always keeps. A scan
     * cannot tell that bytes are gone from everywhere outside the store (an import's file, another folder, a copy that the
     * owner made), so the evidence is bounded by its count, never dropped by a scan.
     */
    fun outsideWith(item: Item, fingerprint: String, approved: String? = item.approved, previous: String? = item.previous): List<String> {
        val held = listOfNotNull(approved, previous).mapNotNull { revision(it)?.fingerprint }.toSet()
        val all = item.outside - fingerprint + fingerprint
        val kept = all.filterNot { it in held }.takeLast(Item.OUTSIDE_KEPT).toSet()
        return all.filter { it in held || it in kept }
    }

    /** A scan read [fingerprint] in the folder for [item] (plan 8E): it joins the item's evidence, once. */
    fun seenOutside(item: Item, fingerprint: String) {
        if (fingerprint in item.outside) return
        tables.putItem(itemRow(item, outside = outsideWith(item, fingerprint)))
    }

    /** Keeps [fingerprint] among the ignored versions of [item], or of [path] while no item has it. */
    fun ignore(item: Item?, path: String, fingerprint: String) {
        if (item != null) {
            keepIgnored(item.id, ignoredOf(item.id) + fingerprint)
        } else {
            val paths = newPaths()
            keepNewPaths(paths + (path to (paths[path].orEmpty() + fingerprint).distinct().sorted()))
        }
    }

    /** Item [item] has [path] now: the path's ignored versions become the item's, so that none comes back. */
    fun takePath(item: String, path: String) {
        val paths = newPaths()
        val moving = paths[path] ?: return
        keepIgnored(item, ignoredOf(item) + moving)
        keepNewPaths(paths - path)
    }

    fun importsSeen(): Int = tables.usage(UsageIds.IMPORTS)?.payload?.let(RowCodec::imports)?.count ?: 0

    /**
     * The skill folders' names under which the store holds something (plan 8H, review 2, m7): an active item, a pending
     * candidate, a document that an item's folder record names, or an ignored version of a path that no item has; a drafted
     * skill takes none of them, so that it never meets a folder's file that was staged or ignored meanwhile.
     */
    fun skillNamesInUse(): Set<String> {
        val paths = active().map { it.path } + candidates().map { it.path } + items().mapNotNull { it.folder?.document?.name } + newPaths().keys
        return paths.mapNotNull { path -> path.takeIf { it.startsWith(Layout.SKILLS) }?.removePrefix(Layout.SKILLS)?.takeIf { '/' in it }?.substringBefore('/') }.toSet()
    }

    fun countImport(number: Int) {
        tables.putUsage(UsageRow(UsageIds.IMPORTS, RowCodec.importsPayload(RowCodec.ImportCount(number))))
    }

    /** The open commands' pins, oldest first. */
    fun openPins(): List<OpenPin> = tables.usage(UsageIds.PINS)?.payload?.let(RowCodec::pins)
        ?.let { row -> row.pins.mapIndexed { index, revisions -> OpenPin(revisions, row.own.getOrNull(index).orEmpty()) } }.orEmpty()

    /** Where [pin] is among [openPins], or -1: the newest of its revisions, because an equal older one is a lost command's. */
    fun openPin(pin: GuidancePin): Int = openPins().indexOfLast { it.revisions == pin.revisions }

    /** Keeps [pins], at most [CustomizationStore.MAX_OPEN_PINS], the oldest going first. */
    fun keepPins(pins: List<OpenPin>) {
        val kept = pins.takeLast(CustomizationStore.MAX_OPEN_PINS)
        tables.putUsage(UsageRow(UsageIds.PINS, RowCodec.pinsPayload(RowCodec.OpenPins(kept.map { it.revisions }, kept.map { it.own }))))
    }

    /** The command of [pin] made [write], which it reads from now on and the store keeps until it ends (spec 22.5.2). */
    fun wrote(pin: GuidancePin, write: OwnWrite) {
        val pins = openPins()
        val at = openPin(pin)
        val open = pins.getOrNull(at) ?: OpenPin(pin.revisions)
        keepPins(pins.filterIndexed { index, _ -> index != at } + OpenPin(open.revisions, open.own + write))
    }

    private fun ignoredOf(item: String): Set<String> = tables.usage(item)?.payload?.let(RowCodec::ignored)?.fingerprints.orEmpty().toSet()

    private fun keepIgnored(item: String, fingerprints: Set<String>) {
        tables.putUsage(UsageRow(item, RowCodec.ignoredPayload(RowCodec.IgnoredVersions(fingerprints.sorted()))))
    }

    private fun newPaths(): Map<String, List<String>> = tables.usage(UsageIds.NEW_PATHS)?.payload?.let(RowCodec::newPaths)?.byPath.orEmpty()

    private fun keepNewPaths(paths: Map<String, List<String>>) {
        if (paths.isEmpty()) {
            tables.deleteUsage(UsageIds.NEW_PATHS)
        } else {
            tables.putUsage(UsageRow(UsageIds.NEW_PATHS, RowCodec.newPathsPayload(RowCodec.NewPathsIgnored(paths.toSortedMap()))))
        }
    }

    /** [item]'s row with the changes given; its kind, and its folder's record unless [folder] replaces it, stay. */
    fun itemRow(
        item: Item,
        path: String = item.path,
        approved: String? = item.approved,
        previous: String? = item.previous,
        state: ItemState = item.state,
        changed: Long = item.changedMillis,
        folder: ItemFolder? = item.folder,
        outside: List<String> = item.outside,
    ) = ItemRow(item.id, item.kind.wire, state.wire, changed, RowCodec.itemPayload(RowCodec.ItemPayload(path, approved, previous, folder, outside)))

    private fun item(row: ItemRow): Item? {
        val payload = row.payload?.let(RowCodec::item)
        val kind = ItemKind.of(row.kind)
        val state = ItemState.of(row.state)
        if (payload == null || kind == null || state == null) return null.also { unreadable++ }
        return Item(row.id, kind, state, row.changedMillis, payload.path, payload.approved, payload.previous, payload.folder, payload.outside)
    }

    private fun revision(row: RevisionRow): Revision? {
        val part = row.payload?.let(RowCodec::revision) ?: return null.also { unreadable++ }
        return Revision(row.id, row.item, row.createdMillis, part.content, part.fingerprint, part.origin, part.private, part.base, part.path)
    }

    private fun candidate(row: CandidateRow): Candidate? {
        val part = row.payload?.let(RowCodec::candidate) ?: return null.also { unreadable++ }
        return Candidate(row.id, row.item, row.importId, row.createdMillis, part.index, part.bytes, part.fingerprint, part.origin, part.base, part.path, part.gate, part.kind, part.source)
    }
}
