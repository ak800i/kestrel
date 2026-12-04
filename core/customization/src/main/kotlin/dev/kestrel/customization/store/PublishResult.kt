package dev.kestrel.customization.store

import dev.kestrel.customization.gate.GateResult

/** What the owner's explicit publication of an item did (plan 8E). toString prints only the kind. */
sealed interface PublishResult {
    /** The item's approved revision is now [revision], the same bytes, not private. */
    data class Done(val revision: String) : PublishResult

    /** The item or its approved revision changed since the screen showed it. */
    data object Changed : PublishResult

    /** A `facts` item never leaves the store; plan 8F's "Write to the folder…" writes Markdown files of its entries instead. */
    data object StoreOnly : PublishResult

    /** The write gate refused the bytes, so they stay private. */
    data class Gate(val result: GateResult) : PublishResult

    /** The bytes are larger than the path's limit, which the folder could never read back (plan 8F, "Changes to the design" 14), so they stay private. */
    data object TooLarge : PublishResult
}
