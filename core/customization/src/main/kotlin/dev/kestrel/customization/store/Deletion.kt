package dev.kestrel.customization.store

/**
 * The store's one deletion (spec 22.3.8 and 22.4.5; plan 8F, "Changes to the design" 18): one item's, the owner's or an
 * approved deletion in the folder, and a skill folder's items, all in this transaction. [shown] gives each item's id and
 * the approved revision that the screen showed; [members], when given, is the exact set of active items that the
 * deletion's scope must hold now (a skill folder's), so that a file approved into it or deleted from it since the screen
 * read it refuses the deletion; [fingerprints] gives, per item, the folder's bytes to keep as ignored versions of its
 * path. It deletes nothing unless every item is still active at its shown revision and the scope holds exactly them. Each
 * item then leaves its path by the store's one rule ([Decoded.leave]), its pending candidates go, its usage rows of both
 * kinds go ([UseRows.dropItem]; plan 8H), and it is marked deleted; its revisions stay until the command that may have
 * pinned them ends.
 */
internal fun StoreWrite.deleteItems(shown: Map<String, String?>, members: Set<String>?, fingerprints: Map<String, Set<String>>): Boolean {
    if (shown.isEmpty() || (members != null && members != shown.keys)) return false
    val items = shown.map { (id, approved) -> read.item(id)?.takeIf { it.state == ItemState.ACTIVE && it.approved == approved } ?: return false }
    val candidates = read.candidates()
    for (item in items) {
        read.leave(item, candidates, fingerprints[item.id].orEmpty())
        candidates.filter { it.item == item.id }.forEach { tables.deleteCandidate(it.id) }
        UseRows.dropItem(tables, item.id)
        tables.putItem(read.itemRow(read.item(item.id) ?: item, state = ItemState.DELETED, changed = read.now))
    }
    return true
}
