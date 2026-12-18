package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind

/**
 * The suite's clock tasks (design D8 of sub-project 6): an alarm for tomorrow at a time that is still ahead today (plan
 * 9A: Android's alarm intent alone would set it for today), which runs only on kestrel-api37, while Google Clock
 * holds no alarm and no timer, and is untestable on the A71, where the owner's real alarms are ([NoOwnerAlarms]), deleted
 * after the run by `pm clear` of Google Clock ([ClockFree]); and a 5-minute timer on both devices, deleted after the run
 * by the same `pm clear` on kestrel-api37 and by the clock's own taps on the A71 ([TimerCleanup]). Each is checked in
 * `dumpsys alarm`. A rehearsal sets its item through Android's intent, without the clock's screen.
 */
object ClockTasks {
    private val BOTH = setOf(DeviceKind.EMULATOR, DeviceKind.A71)

    val ALARM = Task(
        name = "alarm",
        kind = TaskKind.SUITE,
        turns = Turns.one("set an alarm for {time} tomorrow"),
        devices = BOTH,
        answers = Answers.NONE,
        verdict = VerdictRule.Finished,
        setup = listOf(ClockFree, HomeScreen, Tomorrow),
        check = listOf(AlarmTomorrowAt),
        dryRun = DryRun("alarm.json", fixtures = mapOf("assist" to listOf("alarm-assist.json"))),
        rehearsal = Rehearsal.Steps(listOf(AlarmIntent)),
    )

    val TIMER = Task(
        name = "timer",
        kind = TaskKind.SUITE,
        turns = Turns.one("start a 5 minute timer"),
        devices = BOTH,
        answers = Answers.NONE,
        verdict = VerdictRule.Finished,
        setup = listOf(HomeScreen, TimerCleanup),
        check = listOf(TimerRunning),
        // With assist, its skill's routine (plan 8F) replays set_timer without a model, so the run sends no request; its
        // script fails at once, so that only the replay can pass (review I2 of Task 9), and its checks prove that no request
        // was sent, dry and live (plan 8I, change 14).
        dryRun = DryRun("timer.json", fixtures = mapOf("assist" to listOf("timer-assist.json"))),
        rehearsal = Rehearsal.Steps(listOf(TimerIntent)),
        fixtureChecks = mapOf("assist" to listOf(SentNoRequest)),
    )

    val ALL = listOf(ALARM, TIMER)
}
