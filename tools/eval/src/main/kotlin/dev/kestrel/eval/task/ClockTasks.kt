package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind

/**
 * The ordinary suite keeps alarm and timer. The dated move and list reply run in the multi-turn suite.
 * [AlarmSetup] uses [ClockFree] only on an emulator. On the A71 it reserves and reconciles marked cards.
 */
object ClockTasks {
    private val BOTH = setOf(DeviceKind.EMULATOR, DeviceKind.A71)

    val ALARM = Task(
        name = "alarm",
        kind = TaskKind.SUITE,
        turns = Turns.one("set an alarm for {time} tomorrow"),
        phoneTurns = Turns.one("Set an alarm for {time} tomorrow, labelled {marker}."),
        devices = BOTH,
        answers = Answers.NONE,
        verdict = VerdictRule.Finished,
        setup = listOf(AlarmSetup(1), HomeScreen),
        check = listOf(AlarmOnDate),
        dryRun = DryRun("alarm.json", fixtures = mapOf("assist" to listOf("alarm-assist.json")), phoneScript = "alarm-a71.json"),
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
        ownerData = false,
    )

    val ALL = listOf(ALARM, TIMER)
    val ALARM_DATE = Task(
        name = "alarm-date",
        kind = TaskKind.CONVERSATION,
        turns = Turns.one("Set an alarm for {time} on {date}, labelled {marker}."),
        devices = BOTH,
        answers = Answers.NONE,
        verdict = VerdictRule.Finished,
        setup = listOf(AlarmSetup(3), HomeScreen),
        check = listOf(AlarmOnDate),
        dryRun = DryRun("alarm-date.json", phoneScript = "alarm-date-a71.json"),
        rehearsal = Rehearsal.SetupOnly("the dated move requires Kestrel's verified editor"),
        ownerData = false,
    )
    val LIST_ALARMS = Task(
        name = "list-alarms",
        kind = TaskKind.CONVERSATION,
        turns = Turns.one("Which of my alarms are labelled {marker}, and when do they ring?"),
        devices = BOTH,
        answers = Answers.NONE,
        verdict = VerdictRule.Finished,
        setup = listOf(AlarmSetup(0), HomeScreen),
        check = listOf(AlarmReply),
        dryRun = DryRun("list-alarms.json", phoneScript = "list-alarms-a71.json"),
        rehearsal = Rehearsal.SetupOnly("the reply requires a completed task"),
        ownerData = false,
    )
    val CONVERSATIONS = listOf(ALARM_DATE, LIST_ALARMS)
}
