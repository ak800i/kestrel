package dev.kestrel.app.debug

import android.os.SystemClock
import dev.kestrel.app.AppGraph
import dev.kestrel.app.KestrelApplication
import kotlinx.coroutines.launch
import java.io.File

/**
 * Kestrel's application in debug builds (`app\src\debug\AndroidManifest.xml`): at every start of the process, before
 * any of the graph's work, it starts the rule of the hooks' marks ([HookConversations.watch]), so that the owner's
 * acts clear a mark that survived a restart also when no hook has been called in the process yet (review I2 of plan
 * 7F), and the hooks' claims of their presses of the goal notification's buttons ([ButtonClaims.start]), so that the
 * press of `goal-control send-later`, whose alarm may start a new process, is the hooks' there too (plan 7G), in this
 * boot of the phone only (`Settings.Global.BOOT_COUNT`, which Android counts up at every boot). A phone without a boot
 * count starts as usual: its claims then stay in one process, and send-later refuses ([ButtonClaims.bootCount]). It also
 * installs the evaluation's sessions ([EvaluationSessions]) and the owner's scan ([OwnerScan]), and removes the owner's
 * canaries that an earlier series left, and later those whose lease ran out (plan 8C). Release builds have neither this class nor the rule.
 */
class DebugKestrelApplication : KestrelApplication() {
    override fun graphBuilt(graph: AppGraph) {
        HookConversations.watch(noBackupFilesDir, VoiceHooks.tags) { steps -> graph.conversationSteps = steps }
        ButtonClaims.start(noBackupFilesDir, VoiceHooks.tags, SystemClock::elapsedRealtime, ButtonClaims.bootCount(contentResolver)) { acts ->
            graph.buttonActs = acts
        }
        // Plan 8C: the evaluation's sessions, before the restore resumes a held goal whose pin names one; a close that
        // stopped part-way is finished now (main spec 22.9.1).
        val sessions = EvaluationSessions(this)
        graph.roundCustomizations.evaluations = sessions
        graph.scope.launch { sessions.finishClosing() }
        // Plan 8C (spec 18.8): the owner's scan goes on across a restart of Kestrel during a series, and canaries that an
        // earlier series left in the owner's memory go now, all but those of the series whose scan is armed and whose lease
        // holds, which the removal reads inside its change of the memory, so that a set that runs at the same time is never
        // undone; while Kestrel runs, canaries whose series did not renew their lease go within a minute after it ran out.
        // Every model that a round gets goes past the request scan (review M4 of plan 8C's Task 12).
        val scan = OwnerScan(File(filesDir, OwnerScan.FILE)) { error -> graph.report("The owner's scan", error) }
        RequestScans.owner = scan
        graph.roundModels.requestWatch = RequestScans::watch
        graph.scope.launch { OwnerCanaries.keepLease(graph.memory, scan, System::currentTimeMillis) { error -> graph.report("The owner's canaries", error) } }

    }
}
