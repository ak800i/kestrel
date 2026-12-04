package dev.kestrel.customization.store

import dev.kestrel.customization.format.Limits
import dev.kestrel.customization.gate.GateResult
import dev.kestrel.customization.memory.FactsPlan
import dev.kestrel.customization.memory.FactsRule

/**
 * Why a private item, or a part of it, stays in Kestrel's encrypted store when "Write to the folder…" offers it (spec
 * 22.5.6 and 22.6.4; plan 8F, "Changes to the design" 13 to 15). toString prints only kinds and counts.
 */
sealed interface Stays {
    /** The write gate refuses its bytes ([result]), so they never leave the store as plain text (spec 22.3.3). */
    data class Gate(val result: GateResult) : Stays

    /** Its bytes are larger than its path's limit, which the folder could never read back (spec 22.3.6). */
    data object TooLarge : Stays

    /** A `facts` item, which never leaves the store itself: [plan] says which Markdown files its entries would go into, and which stay. */
    data class Facts(val plan: FactsPlan) : Stays
}

/**
 * A private item that "Write to the folder…" lists with a switch (spec 22.5.6; plan 8F, "Changes to the design" 13): its
 * [item] id, [path], the [approved] revision that the list showed, which the write compares, its [kind], and what keeps it,
 * or a part of it, in the store ([stays]; null when all of it may go). toString prints only kinds.
 */
data class Publishable(val item: String, val path: String, val approved: String, val kind: ItemKind, val stays: Stays?) {
    override fun toString(): String = "Publishable(kind=$kind, stays=$stays)"
}

/**
 * Every active private item with an approved revision (spec 22.5.6 and 22.6.4; plan 8F, "Changes to the design" 13), in
 * the store's order, in one read: the converted items, the routines that Kestrel saved, and every other item that Kestrel
 * made private, such as a memory file that the `memory` tool created; only the owner's publication makes one public. Each
 * carries what keeps it in the store, by the rules that the write itself applies: a `facts` item its plan
 * ([FactsRule]), any other item its path's limit ([fitsTheFolder]) and then the write gate.
 */
suspend fun CustomizationStore.publishable(): List<Publishable> = reading { read ->
    read.active().sortedWith(compareBy(CustomizationStore.ORDER) { it.path }).mapNotNull { item ->
        val revision = item.approved?.let(read::revision)?.takeIf { it.private } ?: return@mapNotNull null
        Publishable(item.id, item.path, revision.id, item.kind, stays(read, item, revision))
    }
}

/**
 * Whether bytes of [size] fit [path]'s limit (spec 22.3.6; plan 8F, "Changes to the design" 14): the folder's reads stop
 * at that limit, so a larger revision could never be read back or recognised as in sync, and none leaves for the folder.
 * The store keeps it whole.
 */
internal fun fitsTheFolder(path: String, size: Int): Boolean = size <= Limits.forPath(path)

// What keeps [item]'s approved [revision], or a part of it, in the store.
private fun CustomizationStore.stays(read: Decoded, item: Item, revision: Revision): Stays? {
    if (item.kind == ItemKind.FACTS) {
        return FactsRule.of(read, item.id, revision.id, gate)?.let { Stays.Facts(it.plan) } ?: Stays.Gate(gate.check(item.path, revision.content))
    }
    if (!fitsTheFolder(item.path, revision.content.size)) return Stays.TooLarge
    return gate.check(item.path, revision.content).takeUnless { it.passes }?.let(Stays::Gate)
}
