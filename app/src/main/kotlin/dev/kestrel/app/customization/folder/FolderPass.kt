package dev.kestrel.app.customization.folder

import dev.kestrel.customization.folder.SyncReport

/**
 * The one body of every sync of the owner's folder (plan 8D; review round 3, I2), which the scheduler runs: first
 * [recover], which finishes the grant changes that a process's end left ([dev.kestrel.customization.folder.FolderChoice.recover]),
 * then [sync], then [after]. A later change adds to [after] only, so the recovery always comes first.
 */
internal class FolderPass(
    private val recover: suspend () -> Unit,
    private val sync: suspend () -> SyncReport,
    private val after: suspend () -> Unit,
) {
    suspend fun run() {
        recover()
        sync()
        after()
    }

    override fun toString(): String = "FolderPass"
}
