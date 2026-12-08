package dev.kestrel.customization.store

import dev.kestrel.customization.gate.WriteGate

/**
 * One write transaction of the store (main spec 22.3; plan 8E): its decoded rows ([read]) and the one commit of a new
 * approved revision ([commit]), which the store's own changes (a save, an approval of an import's or a folder's candidate),
 * the memory's writer, the suggestions and the conversion all use, so that every approved revision is made by one rule:
 * the item's kind follows its path ([ItemKinds.ofPath]), the path is taken by this item alone (its ignored versions move
 * with it, and an item that moves leaves its old path by [Decoded.leave]), the approved revision becomes the previous one,
 * plan 8D's record of the item's folder stays, its privacy is [Privacy]'s rule, and its units keep their identities by
 * their lines, with the provenance per line that the caller gives ([LineOrigin]; plan 8H). The callers check their own rules
 * first (the compare and set, the item's kind, the path, the always-on budget); [put]'s check of the kind is an invariant.
 */
internal class StoreWrite(
    /** This transaction's decoded rows, at its one time by the store's clock ([Decoded.now]), which every row that it writes takes. */
    val read: Decoded,
    private val newId: () -> String,
    private val gate: WriteGate,
) {
    /** This transaction's tables, [read]'s. */
    val tables: CustomizationTables = read.tables

    /** A new random id, by the store's rule. */
    fun newId(): String = newId.invoke()

    /** [item]'s approved revision, or null. */
    fun approvedOf(item: Item): Revision? = item.approved?.let(read::revision)

    /**
     * A pending candidate of [bytes] at [path] (spec 22.3.4): for [item], against its approved revision, or a new file when
     * [item] is null; the [index]th of group [group] from [origin], with the write gate's check of its bytes. The one rule
     * of a staged candidate, an import's file and a drafted skill's file alike.
     */
    fun stage(item: Item?, path: String, bytes: ByteArray, group: String, origin: Origin, index: Int, fingerprint: String = Fingerprint.of(bytes)) {
        val payload = RowCodec.candidatePayload(bytes, fingerprint, origin, item?.approved, path, gate.check(path, bytes), index)
        tables.putCandidate(CandidateRow(newId(), item?.id, group, read.now, payload))
    }

    /**
     * A new approved revision of [item] with [bytes] at [path], or of a new item at [path] when [item] is null, from
     * [origin]. It is private when [privacy] is [Privacy.PRIVATE], when [item]'s approved revision is private (an item keeps
     * the privacy that it inherited; review), or when the write gate refuses [bytes]. Its new and changed lines have the
     * provenance that [lines] gives them (plan 8H, "Changes to the design" 4), which every caller states.
     */
    fun commit(
        item: Item?,
        path: String,
        bytes: ByteArray,
        origin: Origin,
        privacy: Privacy,
        lines: LineOrigin,
        fingerprint: String = Fingerprint.of(bytes),
    ): ChangeResult.Done {
        val private = privacy == Privacy.PRIVATE || item?.let(::approvedOf)?.private == true || !gate.check(path, bytes).passes
        return put(item, path, bytes, fingerprint, origin, private, lines)
    }

    /**
     * The owner's explicit publication of [item]'s approved revision [approved] (plan 8E): the same bytes as a new approved
     * revision that is not private, the owner's. Only [CustomizationStore.publish] calls it, after its checks.
     */
    fun published(item: Item, approved: Revision): ChangeResult.Done =
        put(item, item.path, approved.content, approved.fingerprint, Origin.OwnerEditor, private = false, LineOrigin.OWNER)

    /**
     * Undo (spec 22.3.7; review round 2): [item]'s previous revision [previous] approved again, one level deep (the item
     * has no previous revision after it, as before), by [commit]'s rule of privacy: when the item's approved revision is
     * private, [previous] is private, or the gate refuses its bytes, the item stays private. When [previous] already has
     * that privacy, it is itself approved again; otherwise its bytes become a new private revision. An undo across a rename
     * leaves the path that it undoes ([Decoded.leave]). It is the owner's approval, so its lines pair as his (plan 8H).
     */
    fun undone(item: Item, previous: Revision): ChangeResult.Done {
        val private = previous.private || approvedOf(item)?.private == true || !gate.check(previous.path, previous.content).passes
        if (private != previous.private) {
            return put(item, previous.path, previous.content, previous.fingerprint, previous.origin, private, LineOrigin.OWNER, keepPrevious = false)
        }
        approve(item, previous.path, previous.id, null, previous.content, previous.fingerprint.takeIf { previous.origin.outside }, LineOrigin.OWNER)
        return ChangeResult.Done(item.id, previous.id)
    }

    private fun put(
        item: Item?,
        path: String,
        bytes: ByteArray,
        fingerprint: String,
        origin: Origin,
        private: Boolean,
        lines: LineOrigin,
        keepPrevious: Boolean = true,
    ): ChangeResult.Done {
        val kind = requireNotNull(ItemKinds.ofPath(path)) { "A revision is committed at an item's path" }
        require(item == null || item.kind == kind) { "An item keeps its kind" }
        val itemId = item?.id ?: newId()
        val revision = newId()
        val current = item ?: Item(itemId, kind, ItemState.ACTIVE, read.now, path, null, null).also { tables.putItem(read.itemRow(it)) }
        tables.putRevision(RevisionRow(revision, itemId, read.now, RowCodec.revisionPayload(bytes, fingerprint, origin, private, current.approved, path)))
        approve(current, path, revision, if (keepPrevious) current.approved else null, bytes, fingerprint.takeIf { origin.outside }, lines)
        return ChangeResult.Done(itemId, revision)
    }

    // The one step of a revision that becomes approved, a new one ([put]) or an undone one ([undone]): [item] takes [path]
    // ([move]), its row names [approved] and [previous], [outside], the fingerprint of bytes from a folder or an import,
    // joins its evidence of bytes outside the store ([Item.outside]), and the units' rows follow their lines from the
    // revision that was approved until now to [bytes] by [lines] ([UseRows.follow]; plan 8H), so that no usage row outlives
    // its line and each unit keeps its identity.
    private fun approve(item: Item, path: String, approved: String, previous: String?, bytes: ByteArray, outside: String?, lines: LineOrigin) {
        val before = approvedOf(item)?.let { ItemLines.of(it.path, it.content) }
        move(item, path)
        val current = read.item(item.id) ?: item
        val evidence = outside?.let { read.outsideWith(current, it, approved, previous) } ?: current.outside
        tables.putItem(read.itemRow(current, path = path, approved = approved, previous = previous, changed = read.now, outside = evidence))
        UseRows.follow(tables, item.id, before, ItemLines.of(path, bytes), lines, UseStamp(read.now, UseRows.verified(tables))) { newId() }
    }

    // [item] has [path] now: an item that moves leaves its old path by the store's one rule (plan 8D), and takes the new one.
    private fun move(item: Item, path: String) {
        if (item.path != path) read.leave(item, read.candidates(), emptySet())
        read.takePath(item.id, path)
    }

    override fun toString(): String = "StoreWrite"
}
