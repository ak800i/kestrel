package dev.kestrel.customization.store

import dev.kestrel.customization.learning.RemovalLedger

/**
 * The store's one deletion (spec 22.3.8 and 22.4.5; plan 8F, "Changes to the design" 18): one item's, the owner's or an
 * approved deletion in the folder, and a skill folder's items, all in this transaction. [shown] gives each item's id and
 * the approved revision that the screen showed; [members], when given, is the exact set of active items that the
 * deletion's scope must hold now (a skill folder's), so that a file approved into it or deleted from it since the screen
 * read it refuses the deletion; [fingerprints] gives, per item, the folder's bytes to keep as ignored versions of its
 * path. It deletes nothing unless every item is still active at its shown revision and the scope holds exactly them. Each
 * item then leaves its path by the store's one rule ([Decoded.leave]), its pending candidates go, its usage rows of both
 * kinds go ([UseRows.dropItem]; plan 8H), and it is marked deleted; its revisions stay until the command that may have
 * pinned them ends. The owner's deletion takes the learning loop's removals at the items' paths with it (spec 22.8.2;
 * plan 8H, decision 18). Returns whether it deleted them.
 */
internal fun StoreWrite.deleteItems(shown: Map<String, String?>, members: Set<String>?, fingerprints: Map<String, Set<String>>): Boolean {
    val left = removeItems(shown, members, fingerprints) ?: return false
    RemovalLedger.of(tables).dropAt(left.keys)
    return true
}

/**
 * [deleteItems]' deletion itself, which the learning loop's removal of a due skill folder runs too (plan 8H, decision
 * 18), with no change of the removals: null when it deleted nothing, else each deleted item's path with the versions that
 * its deletion keeps as ignored there.
 */
internal fun StoreWrite.removeItems(shown: Map<String, String?>, members: Set<String>?, fingerprints: Map<String, Set<String>>): Map<String, Set<String>>? {
    if (shown.isEmpty() || (members != null && members != shown.keys)) return null
    val items = shown.map { (id, approved) -> read.item(id)?.takeIf { it.state == ItemState.ACTIVE && it.approved == approved } ?: return null }
    val candidates = read.candidates()
    val left = mutableMapOf<String, Set<String>>()
    for (item in items) {
        left[item.path] = read.leave(item, candidates, fingerprints[item.id].orEmpty())
        candidates.filter { it.item == item.id }.forEach { tables.deleteCandidate(it.id) }
        UseRows.dropItem(tables, item.id)
        tables.putItem(read.itemRow(read.item(item.id) ?: item, state = ItemState.DELETED, changed = read.now))
    }
    return left
}
