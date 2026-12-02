package dev.kestrel.customization.folder

/** Which file holds an item's approved revision (spec 22.4.5), as the Customizations screen says it. toString prints no path. */
sealed interface Holding {
    /** The item's own file. */
    data object InFile : Holding

    /** Kestrel's copy [copy]: "A newer version of … is in …. Replace the old file with it in your file manager." */
    data class InCopy(val copy: String) : Holding {
        override fun toString(): String = "InCopy"
    }

    /** The outstanding copy [copy] holds an older version: "… holds an older version. Delete it, and Kestrel will put the newest one there." */
    data class OlderCopy(val copy: String) : Holding {
        override fun toString(): String = "OlderCopy"
    }

    /** Neither yet: the folder is not writable, or the next sync writes it. */
    data object NotYet : Holding

    /** The revision never leaves the encrypted store (spec 22.3.3): private, or the write gate keeps it back. */
    data object StoreOnly : Holding
}

/**
 * What the Customizations screen shows of the folder (spec 22.4.2, 22.4.4 and 22.4.5): its [state]; whether its queries
 * have failed for an hour ([unreachable]); which file holds each item's approved revision, by the item's id ([holdings]);
 * the files that Kestrel does not use; how many new files wait for the next scan ([left]); and whether Kestrel's README is
 * incomplete ([readmeIncomplete]: "README.md is incomplete. Delete it and Kestrel writes a new one."; Task 6's re-check).
 */
class FolderStatus(
    val state: FolderState,
    val unreachable: Boolean,
    val holdings: Map<String, Holding>,
    val notUsed: List<NotUsedFile>,
    val left: Int,
    val readmeIncomplete: Boolean,
) {
    override fun toString(): String =
        "FolderStatus($state, unreachable=$unreachable, holdings=${holdings.size}, notUsed=${notUsed.size}, left=$left, readmeIncomplete=$readmeIncomplete)"

    companion object {
        val NONE = FolderStatus(FolderState.NONE, unreachable = false, holdings = emptyMap(), notUsed = emptyList(), left = 0, readmeIncomplete = false)
    }
}
