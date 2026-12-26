package dev.kestrel.agent.loop

import dev.kestrel.agent.loop.clock.ClockApps
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.CheckedLaunch
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.LaunchShown
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.safety.ActionKind
import dev.kestrel.safety.LinkCheck
import dev.kestrel.safety.SafetyRule

/**
 * The task's launch check (spec 12.1 and 12.5; plan 6B-basefix): every app, link, page or app screen that a tool opens
 * becomes a [CheckedLaunch] here, judged with the task's agent-free apps and LinkCheck's rules, or a refusal that the model
 * reads, and opens only through [open]. [CheckedLaunch.Judge] does the judging, and nothing else can make a [CheckedLaunch].
 */
internal class Launches(private val run: TaskRun) {
    private val judge = CheckedLaunch.Judge(run.ports.screen, run.settings::closed) { link, kind, target ->
        LinkCheck.check(link, kind, run.safety, target, run.settings::closed, run.settings.emergency, run.settings.phonePackages)
    }

    sealed interface Launch {
        class Go(val launch: CheckedLaunch) : Launch

        class Stop(val outcome: Outcome) : Launch
    }

    /** [packageName] as its launcher icon opens it. */
    suspend fun app(packageName: String): Launch = launch(judge.app(packageName))

    /** [spec] as it will be sent; a link in it is judged as a link of [linkKind]. */
    suspend fun intent(spec: IntentSpec, linkKind: ActionKind = ActionKind.OPEN_DEEP_LINK): Launch = launch(judge.intent(spec, linkKind))

    /**
     * Opens [launch], as every tool and the return to the task's app do. The app that opened is one that the run used,
     * which the command's record names, also when no later step acts in it (design 8.1 of sub-project 7).
     */
    suspend fun open(launch: CheckedLaunch, alarmOperation: String? = null): ActionOutcome {
        suspend fun send() = run.ports.screen.act(ScreenAction.Launch(launch))
        val activity = launch.opens as? CheckedLaunch.Opens.Activity
        val policy = run.ports.clockPolicy
        val outcome = if (policy != null && activity != null) {
            val denied = ActionOutcome(false, reason = "This evaluation cannot change the clock.")
            val target = launch.target
            val clock = run.ports.screen.resolve(IntentSpec("android.intent.action.SET_ALARM"))
            fun isClock(app: String?) = app != null && (app == clock || ClockApps.of(app) != null)
            when (activity.intent.action) {
                "android.intent.action.SET_ALARM", "android.intent.action.SET_TIMER" -> {
                    if (target != clock || target != ClockApps.ownerPhonePackage) return denied
                    policy.dispatch(run.clockRun ?: return denied, alarmOperation, activity.intent, ::send) ?: return denied
                }
                "android.intent.action.SHOW_ALARMS" -> send()
                // An intent without a target opens Android's chooser, from which any of its handlers may take it.
                else -> if (isClock(target) || (target == null && run.ports.screen.handlers(activity.intent).any(::isClock))) return denied else send()
            }
        } else {
            send()
        }
        if (outcome.done) launch.target?.let { run.trace.acted(it) }
        return outcome
    }

    /**
     * Back to the task's app [front] (D12, D15): when it is not in front within the wait, Kestrel opens it as its launcher
     * icon opens it, through the launch check. Whether [front] is in front afterwards.
     */
    suspend fun returnTo(front: String): Boolean {
        if (run.ports.screen.waitForFront(front, ScreenSteps.FRONT_WAIT_MILLIS)) return true
        val before = run.fresh()
        val opened = (app(front) as? Launch.Go)?.let { open(it.launch).done } == true
        return if (opened) {
            run.ports.screen.waitForOpened(front, ScreenSteps.FRONT_WAIT_MILLIS, before) != LaunchShown.NOT_SHOWN
        } else {
            run.ports.screen.waitForFront(front, ScreenSteps.FRONT_WAIT_MILLIS)
        }
    }

    private suspend fun launch(judgement: CheckedLaunch.Judgement): Launch = when (judgement) {
        is CheckedLaunch.Judgement.Cleared -> Launch.Go(judgement.launch)
        CheckedLaunch.Judgement.NotResolved -> Launch.Stop(Outcome.Failed(NOT_RESOLVED))
        is CheckedLaunch.Judgement.Closed -> Launch.Stop(
            Outcome.Refused(
                "${quoted(run.label(judgement.packageName) ?: judgement.packageName)} is agent-free",
                SafetyRule.closedApp(judgement.packageName),
                judgement.packageName,
            ),
        )
        is CheckedLaunch.Judgement.LinkRefused -> Launch.Stop(Outcome.Refused(judgement.reason, judgement.rule, judgement.app))
    }

    private fun quoted(text: String): String = run.quoted(text)

    override fun toString(): String = "Launches"

    companion object {
        const val NOT_RESOLVED = "Android does not open it in that app now, so Kestrel opened nothing"
    }
}
