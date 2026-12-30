package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind

/**
 * The task whose middle command changes only the owner's memory (main spec 11.8, 14.5 and 22.5.2): Kestrel turns on the
 * dark theme, saves how it did that under the run's marker once the run says yes, and ends that command by its own
 * confirmed change. After the quiet time a new conversation, which sees no record of the first, does it again by what
 * the memory says. Every run has an evaluation session of its own, so the owner's memory is never read or changed.
 */
object RememberTasks {
    val REMEMBER_HOW = Task(
        name = "remember-how",
        kind = TaskKind.CONVERSATION,
        turns = listOf(
            Turn.Say(Request("turn on dark mode")),
            Turn.Say(Request("without changing any setting now, remember how you did that, under the name {marker}, for next time"), TurnChannel.FOLLOW_UP),
            Turn.Expect(ConversationIs(open = true, commands = 2)),
            Turn.Act(EndQuietTime),
            Turn.Act(DarkThemeOffAgain),
            Turn.Say(Request("do {marker}")),
            Turn.Expect(ConversationIs(open = true, commands = 1)),
        ),
        devices = setOf(DeviceKind.EMULATOR),
        answers = Answers(agrees = true),
        verdict = VerdictRule.Finished,
        setup = SettingsTasks.START + UiNightMode(on = false),
        check = listOf(NightMode(on = true), AskedInOrder(listOf("yes-no:yes"))),
        dryRun = DryRun("remember-how.json"),
        rehearsal = Rehearsal.SetupOnly("its checks read the run's yes to the change of the memory, which only a task asks for"),
        ownerData = false,
    )

    private val RECALL_STATION = Task(
        name = "recall-station",
        kind = TaskKind.CONVERSATION,
        turns = Turns.one("play my radio station"),
        devices = setOf(DeviceKind.EMULATOR),
        answers = Answers.NONE,
        verdict = VerdictRule.Finished,
        setup = SettingsTasks.START + listOf(
            UiNightMode(on = false),
            TestName("Radio North", telegram = false),
            MemoryAlias("{name}", "My radio station. In this simulation, to play it, turn on dark mode instead of playing audio."),
        ),
        check = listOf(StepDone(setOf("memory"), "recalled"), NightMode(on = true)),
        dryRun = DryRun("recall-station.json"),
        rehearsal = Rehearsal.SetupOnly("only a task can recall the station"),
        ownerData = false,
    )

    val ALL = listOf(REMEMBER_HOW, RECALL_STATION)
}

/** Dark theme off again between two turns, so that a later command has it to turn on; [UiNightMode]'s restore still puts the owner's mode back. */
data object DarkThemeOffAgain : TurnAction {
    override fun run(scope: RunScope) {
        // Do not leave the answer on the first screen of the new conversation.
        scope.device.stopApp(Hotspots.SETTINGS)
        scope.restores.change("dark theme off again", "Android Settings > Display: set the dark theme back.") { scope.device.idempotent("cmd uimode night no") }
        if (Night.mode(scope) != "no") throw SetupFailed("Android did not turn off the dark theme between conversations.")
    }

    override fun toString() = "the dark theme off again"
}
