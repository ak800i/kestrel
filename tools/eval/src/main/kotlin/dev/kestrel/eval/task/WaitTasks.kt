package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.hook.HookAnswer
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/**
 * The tasks with a time that the owner names (main spec 11.4 and 11.7): a length and a time of day, each before a change that
 * a check can see. They run apart from the suite, because their runs last as long as their waits.
 */
object WaitTasks {
    private val WAITED = StepDone(setOf("wait_for_time"), "waited")

    private fun task(name: String, request: String, setup: List<Setup>, check: List<Check>) = Task(
        name = name,
        kind = TaskKind.CONVERSATION,
        turns = Turns.one(request),
        devices = setOf(DeviceKind.EMULATOR),
        answers = Answers.NONE,
        verdict = VerdictRule.Finished,
        setup = SettingsTasks.START + setup,
        check = check + WAITED,
        dryRun = DryRun("$name.json"),
        rehearsal = Rehearsal.SetupOnly("its check reads the wait that only a task makes"),
        ownerData = false,
    )

    val ALL = listOf(
        task("wait-seconds", "wait 20 seconds, then turn on dark mode", listOf(UiNightMode(on = false)), listOf(NightMode(on = true))),
        task("wait-until", "at {time} open the Wi-Fi settings", listOf(WifiPage, SoonTime), listOf(WifiPageShown, SoonTime)),
    )
}

/** A time of day that the device's clock shows in one to two minutes, as `{time}`; the check passes once the clock has shown it. */
data object SoonTime : Setup, Check {
    override val wire: String get() = "not-before-time"

    override fun apply(scope: RunScope): SetupResult {
        scope.values.time = now(scope).plusMinutes(2).truncatedTo(ChronoUnit.MINUTES).toString()
        return SetupResult.Ready
    }

    // Over midnight, the time after the shown one is less than half a day away.
    override fun passes(scope: RunScope, answer: HookAnswer): Boolean {
        val shown = LocalTime.parse(scope.values.time ?: return false)
        return Math.floorMod(ChronoUnit.SECONDS.between(shown, now(scope)), DAY_SECONDS) < DAY_SECONDS / 2
    }

    private fun now(scope: RunScope): LocalTime = LocalTime.parse(scope.device.read("date +%T").joinToString("").trim())

    private const val DAY_SECONDS = 86_400L
}
