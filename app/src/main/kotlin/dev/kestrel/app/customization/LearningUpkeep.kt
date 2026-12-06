package dev.kestrel.app.customization

import dev.kestrel.customization.learning.LearningOperations
import dev.kestrel.customization.learning.LearningScope

/**
 * The learning loop's work after a command's end in one context's [space] (spec 22.8.2 and 22.3.8; plan 8H, "Changes to
 * the design" 18 and 23): each skill folder that expiry marked as due is removed by the store's one deletion inside the
 * deletion of the space's folder, the owner's or a session's own, which holds the folder's sync lock across the capture of
 * its documents and the store's change, as the Skills tab's "Delete" does. It runs outside the run, because folder I/O never
 * runs inside the run's end, and only in the full scope of the learning loop, which alone removes what the owner did not
 * write. A folder that changed since its mark is left as it is, and unmarked.
 */
internal class LearningUpkeep(private val space: CustomizationSpace) {
    private val operations = LearningOperations(space.store)

    suspend fun run() {
        if (space.scope != LearningScope.FULL) return
        for (folder in operations.dueFolders()) {
            space.folder.deletingItems(folder.shown.keys) { fingerprints -> operations.removeDue(folder, fingerprints) }
        }
    }

    override fun toString(): String = "LearningUpkeep(${space.scope})"
}
