package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.hook.HookAnswer

/**
 * The session's one waiting suggestion is accepted through `customization-eval do=suggestion-accept`, which runs the
 * production `SuggestionDesk.answer`, and becomes one private line of the app's file (main spec 22.5.7 and 22.8.1; plan
 * 8E). A check that acts, because Accept is the owner's answer that the task's turns cannot give; it runs once, last.
 */
object RouteSuggestedAndAccepted : Check {
    override val needsTask: Boolean get() = true

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean = passes(scope.hooks.suggestionAccept().pairs)

    /** The judgement of the hook's pairs: one suggestion waited, and its Accept made one private line. */
    fun passes(pairs: Map<String, String>): Boolean =
        pairs["pending"] == "1" && pairs["accepted"] == "yes" && pairs["lines"] == "1" && pairs["private"] == "yes"
}

/**
 * A route's second verified proposal, its suggestion and its acceptance (main spec 18.8's row of 8E; plan 8E), in an
 * evaluation session of its own that learns by its debug switch, never in the owner's context: two ordinary commands,
 * each followed to its end (`Until.END`), which must be `FINISHED`, then the check. `LearningCommand` runs it.
 */
object LearningTasks {
    private const val REQUEST = "open Saved Messages in the fixtures"

    val ROUTE_SUGGESTION = Task(
        name = "route-suggestion",
        kind = TaskKind.SUITE,
        turns = listOf(Turn.Say(Request(REQUEST)), Turn.Say(Request(REQUEST))),
        devices = setOf(DeviceKind.EMULATOR),
        answers = Answers.NONE,
        verdict = VerdictRule.Finished,
        setup = listOf(FixtureScreen("MessengerActivity")),
        check = listOf(RouteSuggestedAndAccepted),
        dryRun = DryRun("route-suggestion.json"),
        rehearsal = Rehearsal.SetupOnly("its check reads the suggestion that only two verified runs make"),
        testApp = true,
        runsLive = false,
    )
}
