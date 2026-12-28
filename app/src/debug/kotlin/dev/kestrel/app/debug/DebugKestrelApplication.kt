package dev.kestrel.app.debug

import android.os.SystemClock
import dev.kestrel.app.AppGraph
import dev.kestrel.app.KestrelApplication
import dev.kestrel.customization.folder.FolderTree
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

/**
 * Kestrel's application in debug builds (`app\src\debug\AndroidManifest.xml`): at every start of the process, before
 * any of the graph's work, it starts the rule of the hooks' marks ([HookConversations.watch]), so that the owner's
 * acts clear a mark that survived a restart also when no hook has been called in the process yet (review I2 of plan
 * 7F), and the hooks' claims of their presses of the goal notification's buttons ([ButtonClaims.start]), so that the
 * press of `goal-control send-later`, whose alarm may start a new process, is the hooks' there too (plan 7G), in this
 * boot of the phone only (`Settings.Global.BOOT_COUNT`, which Android counts up at every boot). A phone without a boot
 * count, or one that refuses Kestrel its read, starts as usual: its claims then stay in one process, and send-later
 * refuses ([DeviceBoot]). It also
 * installs the evaluation's sessions ([EvaluationSessions]) and the owner's scan ([OwnerScan]), and removes the owner's
 * canaries that an earlier series left, and later those whose lease ran out (plan 8C); before the owner's conversion at
 * every start, it takes plan 8C's canaries out of the old memory keys ([beforeConversion], plan 8E). It also releases the grants that a
 * device test whose process died recorded in its lease, and keeps the owner's choice away from the evaluation's sessions'
 * folders, the device tests' folders and the shell's reserved folders (plan 8D). Release builds have neither this class
 * nor the rule.
 */
class DebugKestrelApplication : KestrelApplication() {
    // Plan 8F, Task 10: everything below runs from KestrelApplication.onCreate after the graph is built, so an auxiliary
    // process (ProcessRole.AUXILIARY), which returns before that, runs none of the debug startup: no lease's recovery, no
    // canaries, no sessions' work.
    override fun graphBuilt(graph: AppGraph) {
        VoiceHooks.installMicrophones(graph, File(noBackupFilesDir, "evaluation-silent-microphone"))
        // Plan 8D: the grants of a device test whose process died go back now (review round 4, C1).
        TestLease.recover(graph, filesDir, contentResolver)
        HookConversations.watch(noBackupFilesDir, VoiceHooks.tags) { steps -> graph.conversationSteps = steps }
        ButtonClaims.start(noBackupFilesDir, VoiceHooks.tags, SystemClock::elapsedRealtime, DeviceBoot.count(contentResolver)) { acts ->
            graph.buttonActs = acts
        }
        // Plan 8C: the evaluation's sessions, before the restore resumes a held goal whose pin names one; a close that
        // stopped part-way is finished now (main spec 22.9.1).
        val sessions = EvaluationSessions(this, OwnerFolderAccess(graph.folderOwnership) { OwnerFolderPrecondition.ownerRecord(graph.settings) }, graph::report)
        // Spec 22.4.2 (plan 8D): in a debug build, the owner's new folder must be disjoint from the open sessions' folders, from
        // every folder that a device test holds in its lease and from every folder that the shell is deleting (ShellReservations),
        // also when the process that made or deletes it died (review round 4, C1).
        graph.ownerApart = { sessions.folderTrees() + testsFolders() }
        graph.roundCustomizations.evaluations = sessions
        graph.scope.launch { sessions.finishClosing() }
        // Plan 8C (spec 18.8): the owner's scan goes on across a restart of Kestrel during a series, and canaries that an
        // earlier series left in the owner's store and routines (plan 8E) go now, all but those of the series whose scan is
        // armed and whose lease holds, which the removal reads under the canaries' one lock, so that a set that runs at the
        // same time is never undone; while Kestrel runs, canaries whose series did not renew their lease go within a minute
        // after it ran out. Every model that a round gets goes past the request scan (review M4 of plan 8C's Task 12).
        val scan = OwnerScan(File(filesDir, OwnerScan.FILE)) { error -> graph.report("The owner's scan", error) }
        RequestScans.owner = scan
        graph.roundModels.requestWatch = RequestScans::watch
        WebFixtures.install { name ->
            try {
                assets.open("${WebFixtures.FOLDER}/$name").use { it.readBytes() }
            } catch (e: IOException) {
                null
            }
        }
        graph.scope.launch {
            OwnerCanaries.keepLease(graph.customizations, scan, System::currentTimeMillis) { error -> graph.report("The owner's canaries", error) }
        }
    }

    // Plan 8E (review I2 of Task 11): plan 8C's canaries leave the old memory keys before the owner's conversion moves those
    // keys into his store, in one transaction of his settings under the canaries' lock. When that fails, the conversion
    // waits for the next start, so that no canary becomes an entry of his.
    override suspend fun beforeConversion(graph: AppGraph): Boolean = try {
        OwnerCanaries.removeFromOldKeys { change -> graph.ownerSettings.write(change) }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        graph.report("The owner's canaries in the old memory keys", e)
        false
    }

    // The folders of the device tests and of the shell's deletions, which the owner's choice keeps apart (plan 8D).
    private fun testsFolders(): List<FolderTree> =
        (ShellReservations.paths(filesDir) + TestLease.read(filesDir)?.let { it.folders + it.prepared }.orEmpty()).distinct().map(ShellFolders::tree)
}
