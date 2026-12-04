package dev.kestrel.app.customization.folder

import dev.kestrel.customization.folder.Choice
import dev.kestrel.customization.folder.FolderChoice
import dev.kestrel.customization.folder.FolderStatus
import dev.kestrel.customization.folder.FolderSync
import dev.kestrel.customization.folder.GrantCheck
import dev.kestrel.customization.folder.PickResult

/**
 * What the Customizations screen does with a context's folder (spec 22.3.7, 22.3.8, 22.4.2 and 22.4.5; plan 8D): its
 * status; a deletion and "Delete all customizations", each run through the folder so that it holds the sync's lock
 * across the capture of the folder's fingerprints, the store's change and the ignored versions (review I3); a picked
 * folder's checks; and the request of a sync after an approved change. The owner's and an evaluation context's are
 * [ContextFolder]; [NONE] is a context without a folder, which the tests of the screen use where the folder plays no part.
 */
internal interface CustomizationsFolder {
    suspend fun status(): FolderStatus

    /**
     * Runs the store's deletion [delete] of items [items] (a skill folder's members; plan 8F) with the fingerprints of each
     * item's documents to keep as ignored, by its id.
     */
    suspend fun deletingItems(items: Set<String>, delete: suspend (Map<String, Set<String>>) -> Boolean): Boolean

    /** Runs the store's deletion [delete] of item [item] with the fingerprints of its documents to keep as ignored: [deletingItems] of one. */
    suspend fun deleting(item: String, delete: suspend (Set<String>) -> Boolean): Boolean =
        deletingItems(setOf(item)) { fingerprints -> delete(fingerprints[item].orEmpty()) }

    /** Runs the store's erasure [erase] for "Delete all customizations", with the folder's files kept as ignored. */
    suspend fun deletingAll(erase: suspend () -> Boolean): Boolean

    suspend fun choose(pick: PickResult): Choice

    fun changed()

    object NONE : CustomizationsFolder {
        override suspend fun status(): FolderStatus = FolderStatus.NONE

        override suspend fun deletingItems(items: Set<String>, delete: suspend (Map<String, Set<String>>) -> Boolean): Boolean = delete(emptyMap())

        override suspend fun deletingAll(erase: suspend () -> Boolean): Boolean = erase()

        override suspend fun choose(pick: PickResult): Choice = Choice.Refused(GrantCheck.TREE)

        override fun changed() = Unit
    }
}

/**
 * A context's folder for the Customizations screen (plan 8D): its sync, its choice, and [request], which asks for a sync
 * after a change: the owner's [FolderScheduler] for the owner's folder (`AppGraph.ownerFolder`), and a sync in a scope of
 * the test's for an evaluation context's folder in the device tests, which so run the same class as the owner's screen
 * (review round 3: no test changes the owner's folder).
 */
internal class ContextFolder(val sync: FolderSync, private val choice: FolderChoice, private val request: () -> Unit) : CustomizationsFolder {
    override suspend fun status(): FolderStatus = sync.status()

    override suspend fun deletingItems(items: Set<String>, delete: suspend (Map<String, Set<String>>) -> Boolean): Boolean = sync.deletingItems(items, delete)

    override suspend fun deletingAll(erase: suspend () -> Boolean): Boolean = sync.deletingAll(erase)

    override suspend fun choose(pick: PickResult): Choice = choice.chosen(pick).also { if (it is Choice.Chosen) request() }

    override fun changed() = request()

    override fun toString(): String = "ContextFolder"
}
