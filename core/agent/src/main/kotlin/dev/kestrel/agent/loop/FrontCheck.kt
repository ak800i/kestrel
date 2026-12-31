package dev.kestrel.agent.loop

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Interruption
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.port.Capture
import dev.kestrel.agent.port.CaptureTarget
import dev.kestrel.agent.port.GlobalKind
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.HandOver
import dev.kestrel.safety.HandOverKind
import dev.kestrel.safety.PlayServices
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What may be in front when the run looks at the screen (design D16, D20 and D24; design 10.2 of sub-project 7): Kestrel's
 * own screen, which the run waits for; another agent-free app, which ends the task; a Play services screen, which is
 * handed over; and an app that stopped, which is closed with back and named in the next result. It also tells whether a
 * screen may be captured.
 */
internal class FrontCheck(private val run: TaskRun) {
    // An app stopped and Kestrel went back; the next result says so.
    private var appStopped = false
    private var waits = 0

    /** Whether an app stopped since the last call, which the next result names; the note is taken once. */
    fun takeAppStopped(): Boolean = appStopped.also { appStopped = false }

    /**
     * Whether Kestrel may capture [snapshot] (D16, D20): never while a Play services window is on screen or an agent-free
     * app is in front. The eyes refuse the recent-apps and home screens themselves.
     */
    fun capturable(snapshot: ScreenSnapshot): Boolean {
        if (snapshot.windows.any { it.packageName == AgentFreeApps.PLAY_SERVICES }) return false
        val front = ScreenTree.frontWindow(snapshot)?.packageName ?: return false
        return !run.settings.agentFree.isAgentFree(front)
    }

    /**
     * The window that Kestrel may capture in [snapshot] without asking the owner (spec 11.6): the app's window in front of a
     * screen that may be captured ([capturable]), when the owner has already approved that app's screenshots for the
     * profile's provider; null otherwise. Only `look_closer` asks for an approval.
     */
    suspend fun approvedTarget(snapshot: ScreenSnapshot): CaptureTarget? {
        if (!capturable(snapshot)) return null
        val target = CaptureTarget.of(snapshot) ?: return null
        val approved = run.recalled(false) { run.ports.screenshots.approved(target.packageName, run.ports.model.model.providerId) }
        return target.takeIf { approved }
    }

    /**
     * A capture of [target], the one way the run captures (spec 11.6): the eyes check right before every attempt that
     * [target]'s window is still the app's window in front and that the screen is still [capturable], so that nothing that
     * came to the front while the capture waited for its turn is captured.
     */
    suspend fun capture(target: CaptureTarget): Capture = run.ports.eyes.capture(target, ::capturable)

    /**
     * The tree after a capture that ended at [capturedAt] (the run's clock), for the one check after every capture whose
     * pixels Kestrel reads or sends (spec 11.6): read past every cache ([dev.kestrel.agent.port.ScreenPort.reread]), no
     * sooner than [MOVE_SEEN_MILLIS] after the capture, because the tree shows a move only some time after it (review 5C
     * M1). Null when it cannot be read; the caller then uses nothing of the capture, as when this tree differs from the one
     * that it captured for in what the caller depends on.
     */
    suspend fun afterCapture(capturedAt: Long): ScreenSnapshot? {
        val left = MOVE_SEEN_MILLIS - (run.ports.clock.elapsedMillis() - capturedAt)
        if (left > 0) delay(left)
        return run.ports.screen.reread()
    }

    /**
     * Checks the app in front of [snapshot] before it is observed (D16, D24): Kestrel's own screen is waited for through
     * [pastKestrel]; another agent-free app ends the task; a Play services screen is handed over; a crashed app is closed
     * with back once the pause gate lets the run act, as every action does (plan 7E). Returns the snapshot to observe.
     */
    suspend fun checked(snapshot: ScreenSnapshot): ScreenSnapshot {
        var current = snapshot
        var checks = 0
        while (true) {
            current = pastKestrel(current) { run.fresh() }
            val front = ScreenTree.frontWindow(current)?.packageName
            val dialog = AppErrorDialog.read(current)
            when {
                run.settings.agentFree.isAgentFree(front) -> throw Ended(EndReason.AGENT_FREE, RunCourse.OUTSIDE, detail = run.label(front) ?: front)
                dialog is AppErrorDialog.Unresponsive -> {
                    current = if (run.gate()) run.fresh() else waitForApp(dialog)
                    continue
                }
                checks == CHECKS -> {
                    if (PlayServices.handsOver(current) || dialog != null) throw Ended(EndReason.STUCK, RunCourse.OUTSIDE)
                    return current
                }
                PlayServices.handsOver(current) -> run.handOverOnly(HandOver.of(HandOverKind.PLAY_SERVICES))
                dialog == AppErrorDialog.Crash -> {
                    // Back acts on the screen, so it passes the pause gate first (D2; plan 7E). A gate that held the run
                    // is no check: the screen, which may have changed meanwhile, is read again, and every check is kept.
                    if (run.gate()) {
                        current = run.fresh()
                        continue
                    }
                    run.ports.screen.act(ScreenAction.Global(GlobalKind.BACK))
                    appStopped = true
                }
                else -> return current
            }
            checks++
            current = run.fresh()
        }
    }

    private suspend fun waitForApp(dialog: AppErrorDialog.Unresponsive): ScreenSnapshot {
        val stopped = Ended(EndReason.NOT_RESPONDING, RunCourse.OUTSIDE)
        if (waits >= MAX_WAITS) throw stopped
        val action = dialog.waitAction() ?: throw stopped
        waits++
        run.ports.screen.act(action)
        // A stale snapshot of the same dialog is not a second request to wait.
        return withTimeoutOrNull(DISMISS_MILLIS) {
            var next = run.fresh()
            while ((AppErrorDialog.read(next) as? AppErrorDialog.Unresponsive)?.window == dialog.window) {
                delay(100)
                next = run.fresh()
            }
            next
        } ?: throw stopped
    }

    /**
     * The screen behind Kestrel's own (design 10.2 of sub-project 7), the one rule for every look at the screen: [snapshot]
     * when Kestrel's own screen is not in front of it; otherwise the owner port waits until that screen has left, a wait
     * that does not count as work, and [read] reads the screen again, at most [CHECKS] times, since the screen may come
     * back. The task ends as interrupted when Kestrel's own screen stays through a wait or is still in front after the last
     * one. A null screen, which [read] may give, is returned as it is.
     */
    suspend fun <S : ScreenSnapshot?> pastKestrel(snapshot: S, read: suspend () -> S): S {
        var current = snapshot
        repeat(CHECKS) {
            if (current?.let(AgentFreeApps::kestrelInFront) != true) return current
            if (!run.limits.waiting { run.ports.owner.leaveKestrel() }) throw kestrelStayed()
            current = read()
        }
        if (current?.let(AgentFreeApps::kestrelInFront) == true) throw kestrelStayed()
        return current
    }

    private fun kestrelStayed(): Ended = Ended(EndReason.INTERRUPTED, RunCourse.OUTSIDE, interruption = Interruption.KESTREL_SCREEN)

    override fun toString(): String = "FrontCheck(appStopped=$appStopped)"

    private companion object {
        const val CHECKS = 3
        const val MOVE_SEEN_MILLIS = 250L
        const val MAX_WAITS = 2
        const val DISMISS_MILLIS = 2_000L
    }
}
