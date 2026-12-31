package dev.kestrel.agent.loop

import dev.kestrel.agent.loop.clock.ClockApps
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.CheckedLaunch
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.LaunchShown
import dev.kestrel.agent.port.LauncherApp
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

    /** The app that a tool's `app` names to open something. */
    sealed interface Opener {
        data class Found(val packageName: String) : Opener

        data class Missing(val reason: String) : Opener
    }

    /**
     * The app that [name] names among those that open [spec], which [thing] calls in a refusal (spec 11.4): the one rule that
     * names an installed app ([AppNames]), among the apps that one query finds; an installed package that opens it names that
     * app also when the launcher does not show it. It then opens only in that app (the intent names its package); when two of
     * the app's activities take it, Android asks which one, among them only. The launch check judges the app as the target.
     */
    suspend fun opener(name: String, spec: IntentSpec, thing: String): Opener {
        val wanted = name.trim()
        val handlers = run.ports.screen.handlers(spec)
        if (wanted in handlers) return Opener.Found(wanted)
        val apps = run.ports.apps.launcherApps()
        return when (val pick = AppNames.resolve(wanted, apps, among = handlers)) {
            is AppPick.One -> Opener.Found(pick.app.packageName)
            is AppPick.Several -> Opener.Missing(AppNames.several(pick.candidates, ::quoted))
            AppPick.None -> Opener.Missing(notOpening(wanted, apps, thing))
        }
    }

    // Why [wanted] names no app that opens [thing], by the same rule over all the launcher's [apps]: the app or the apps
    // that it names don't open it, also when a near name that opens it exists, or it names no installed app.
    private fun notOpening(wanted: String, apps: List<LauncherApp>, thing: String): String = when (val pick = AppNames.resolve(wanted, apps)) {
        is AppPick.One -> "${quoted(pick.app.label)} doesn't open $thing"
        is AppPick.Several -> "none of the apps named ${quoted(wanted)} opens $thing"
        AppPick.None -> if (AppNames.isPackageName(wanted)) "no installed app ${quoted(wanted)} opens $thing" else AppNames.none(wanted, ::quoted)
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
        val activity = launch.opens as? CheckedLaunch.Opens.Activity
        suspend fun send(): ActionOutcome {
            val action = ScreenAction.Launch(launch)
            // Merely restoring the app or reading Clock's list can also happen outside a proposed change.
            if (activity == null || activity.intent.action == "android.intent.action.SHOW_ALARMS") return run.ports.screen.act(action)
            return run.steering.dispatch(run.ports.screen, action)
        }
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
    suspend fun returnTo(front: String): Boolean = run.ports.screen.waitForFront(front, ScreenSteps.FRONT_WAIT_MILLIS) || reopen(front)

    /** Opens the task's app [front] again, as [returnTo] does when it did not come by itself. */
    suspend fun reopen(front: String): Boolean {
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
