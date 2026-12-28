package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.ScriptInstaller

/**
 * The session's one waiting suggestion is accepted through `customization-eval do=suggestion-accept`, which runs the
 * production `SuggestionDesk.answer`, and becomes one private line of the app's file (main spec 22.5.7 and 22.8.1; plan
 * 8E). A check that acts, because Accept is the owner's answer that the task's turns cannot give; it runs once, last.
 */
object RouteSuggestedAndAccepted : Check {
    override val wire: String get() = "route-suggested-and-accepted"

    override val needsTask: Boolean get() = true

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean = passes(scope.hooks.suggestionAccept().pairs)

    /** The judgement of the hook's pairs: one suggestion waited, and its Accept made one private line. */
    fun passes(pairs: Map<String, String>): Boolean =
        pairs["pending"] == "1" && pairs["accepted"] == "yes" && pairs["lines"] == "1" && pairs["private"] == "yes"
}

/**
 * The session's one waiting memory suggestion is accepted through `customization-eval do=suggestion-accept`, the
 * production `SuggestionDesk.answer`, and becomes one learned entry of the new private `memory/owner.md` (main spec 22.8.1
 * and 22.5.5; plan 8H, Task 11). A check that acts; it runs once, last.
 */
object MemorySuggestedAndAccepted : Check {
    override val wire: String get() = "memory-suggested-and-accepted"

    private val ACCEPTED = mapOf("kind" to "memory", "pending" to "1", "accepted" to "yes", "lines" to "1", "files" to "1", "private" to "yes")

    override val needsTask: Boolean get() = true

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean = passes(scope.hooks.suggestionAccept().pairs)

    /** The judgement of the hook's pairs: one memory suggestion waited, and its Accept added one learned line to one private file. */
    fun passes(pairs: Map<String, String>): Boolean = ACCEPTED.all { (key, value) -> pairs[key] == value }
}

/**
 * The skill offer of two verified runs of one task kind, its draft and its approval (main spec 22.8.1 and 22.6.4; plan 8H,
 * "Changes to the design" 15): the session's learning state holds one offer; `skill-draft` answers it yes and drafts it with
 * the scripted model of [SCRIPT], which the check puts into Kestrel's scripts for the call; the draft waits as one group of
 * two candidates; `draft-approve` approves both as private files; and the drafted routine matches one of its phrasings
 * ([PHRASING]) in the session. A check that acts; it runs once, last.
 */
object SkillDraftedAndApproved : Check {
    override val wire: String get() = "skill-drafted-and-approved"

    /** The dry script of the draft's one model call, which `customization-eval do=skill-draft` loads by its name. */
    const val SCRIPT = "skill-draft.json"

    /** One of the phrasings that [SCRIPT] drafts. */
    const val PHRASING = "open saved messages with bread and milk"

    /** The hooks' answers in their order: the offer's state, the draft, the state after it, the approval and the match. */
    data class Answers(
        val offered: Map<String, String>,
        val drafted: Map<String, String>,
        val waiting: Map<String, String>,
        val approved: Map<String, String>,
        val matched: Map<String, String>,
    )

    override val needsTask: Boolean get() = true

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean = passes(collect(scope))

    /** The judgement: one offer waited, its draft staged two files as one draft, both were approved private, and the routine matches. */
    fun passes(answers: Answers): Boolean =
        answers.offered["suggestions"]?.split(',')?.getOrNull(SKILL_OFFERS) == "1" &&
            answers.drafted["drafted"] == "yes" && answers.drafted["staged"] == "2" &&
            answers.waiting["drafts"] == "1" &&
            answers.approved["approved"] == "2" && answers.approved["private"] == "yes" &&
            answers.matched["match"] == "yes"

    private fun collect(scope: RunScope): Answers {
        val hooks = scope.hooks
        val offered = hooks.learningState().pairs
        val drafted = ScriptInstaller(scope.device, hooks, scope.work).placed(SCRIPT, ScriptInstaller.resource(SCRIPT)) { hooks.skillDraft(SCRIPT) }.pairs
        val waiting = hooks.learningState().pairs
        val approved = hooks.draftApprove().pairs
        return Answers(offered, drafted, waiting, approved, hooks.routineMatch(PHRASING, hooks.session).pairs)
    }

    // The skill offers' place in learning-state's `suggestions=<route>,<memory>,<skill-offer>`.
    private const val SKILL_OFFERS = 2
}

/**
 * As [SkillDraftedAndApproved], but the profile's own model drafts, in a live session (release 1.4.1). Kestrel stages a
 * draft only when at least one of its phrasings is one that the routine carries out word for word, so a staged draft shows
 * that the model writes such phrasings; which ones it wrote stays on the phone.
 */
object SkillDraftedLive : Check {
    override val wire: String get() = "skill-drafted-live"

    override val needsTask: Boolean get() = true

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean = failure(scope, answer) == null

    override fun failure(scope: RunScope, answer: HookAnswer): String? {
        val hooks = scope.hooks
        return when {
            hooks.learningState()["suggestions"]?.substringAfterLast(',') != "1" -> "$wire#no-offer"
            hooks.skillDraft(null)["staged"] != "2" -> "$wire#not-drafted"
            hooks.draftApprove().let { it["approved"] != "2" || it["private"] != "yes" } -> "$wire#not-approved"
            else -> null
        }
    }
}

/**
 * A routine whose own first step failed twice in a row (its screen before it is never the recorded one) is off, at step 1,
 * and its phrasing no longer matches it in the session (main spec 22.8.2 and 11.9; plan 8H, decision 9).
 */
object RoutineStopped : Check {
    override val wire: String get() = "routine-stopped"

    /** A phrasing of the `learning-routine` fixture's routine. */
    const val PHRASING = "open the stale chats"

    override val needsTask: Boolean get() = true

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean =
        passes(scope.hooks.learningState().pairs, scope.hooks.routineMatch(PHRASING, scope.hooks.session).pairs)

    /** The judgement of learning-state's and routine-match's pairs. */
    fun passes(state: Map<String, String>, match: Map<String, String>): Boolean =
        state["routinesOff"] == "1" && state["offStep"] == "1" && match["match"] == "no"
}

/**
 * The counts of one failed run that used several apps (main spec 22.8.2; plan 8H, "Changes to the design" 2, 6, 7 and 8),
 * in the `learning` fixture: of its four route lines, the three of the apps in whose windows the run acted (the fixture
 * app's two and Settings' one) count the failure, the Clock's, whose app the request only named, does not; the skill that
 * it loaded and the memory's one entry count it too; nothing is out of date, off or removed yet, and no task was verified.
 */
object MultiAppCounts : Check {
    override val wire: String get() = "multi-app-counts"

    private val COUNTS = mapOf(
        "verified" to "0", "lines" to "4", "linesFailed" to "3", "skills" to "1", "skillsFailed" to "1", "entries" to "1",
        "entriesFailed" to "1", "outOfDate" to "0", "routinesOff" to "0", "removals" to "0",
    )

    override val needsTask: Boolean get() = true

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean = passes(scope.hooks.learningState().pairs)

    /** The judgement of learning-state's pairs. */
    fun passes(pairs: Map<String, String>): Boolean = COUNTS.all { (key, value) -> pairs[key] == value }
}

/**
 * A task of the learning series in the evaluation session of its [fixture] (`none` or a folder of `eval/customizations/`),
 * with the dry scripts that its check loads by name ([checkScripts]); [runScripts] are the dry scripts of its commands, and
 * [scripts] every dry script of the run, which the series checks before its first run.
 */
data class LearningRun(val task: Task, val fixture: String, val checkScripts: List<String> = emptyList()) {
    val runScripts: List<String> get() = task.dryRun!!.scriptsFor(fixture)
    val scripts: List<String> get() = runScripts + checkScripts
}

/**
 * The learning series (main spec 18.8's rows of 8E and 8H, 22.5.7 and 22.8; plans 8E and 8H), each task in an evaluation
 * session of its own that learns by its debug switch, never in the owner's context, with the scripted model, on
 * kestrel-api37 only: ordinary commands, each followed to its end, then the check. `LearningCommand` runs [RUNS]. Only
 * skill-offer's script gives a `signature`, so that no other task makes a skill offer.
 */
object LearningTasks {
    private const val REQUEST = "open Saved Messages in the fixtures"
    private val MESSENGER = listOf(FixtureScreen("MessengerActivity"))

    /** A route's second verified proposal, its suggestion and its acceptance (plan 8E): two commands that must end `FINISHED`. */
    val ROUTE_SUGGESTION = Task(
        name = "route-suggestion",
        kind = TaskKind.SUITE,
        turns = listOf(Turn.Say(Request(REQUEST)), Turn.Say(Request(REQUEST))),
        devices = setOf(DeviceKind.EMULATOR),
        answers = Answers.NONE,
        verdict = VerdictRule.Finished,
        setup = MESSENGER,
        check = listOf(RouteSuggestedAndAccepted),
        dryRun = DryRun("route-suggestion.json"),
        rehearsal = Rehearsal.SetupOnly("its check reads the suggestion that only two verified runs make"),
        testApp = true,
        runsLive = false,
        ownerData = false,
    )

    /**
     * A request that holds both words of a fact (plan 8H, "Changes to the design" 14): its `finish` proposes two entries of one
     * key, and only the one whose words are all the owner's becomes a suggestion, which the check accepts.
     */
    val MEMORY_SUGGESTION = Task(
        name = "memory-suggestion",
        kind = TaskKind.SUITE,
        turns = listOf(Turn.Say(Request("$REQUEST, the gate colour is blue"))),
        devices = setOf(DeviceKind.EMULATOR),
        answers = Answers.NONE,
        verdict = VerdictRule.Finished,
        setup = MESSENGER,
        check = listOf(MemorySuggestedAndAccepted),
        dryRun = DryRun("memory-suggestion.json"),
        rehearsal = Rehearsal.SetupOnly("its check accepts the suggestion that only a verified run's finish makes"),
        testApp = true,
        runsLive = false,
        ownerData = false,
    )

    /** Two verified runs of one task kind (one `signature`), whose second offers a skill, which the check drafts and approves. */
    val SKILL_OFFER = Task(
        name = "skill-offer",
        kind = TaskKind.SUITE,
        turns = listOf(Turn.Say(Request(REQUEST)), Turn.Say(Request(REQUEST))),
        devices = setOf(DeviceKind.EMULATOR),
        answers = Answers.NONE,
        verdict = VerdictRule.Finished,
        setup = MESSENGER,
        check = listOf(SkillDraftedAndApproved),
        dryRun = DryRun("skill-offer.json"),
        rehearsal = Rehearsal.SetupOnly("its check drafts the skill that only two verified runs offer"),
        testApp = true,
        runsLive = false,
        ownerData = false,
    )

    /**
     * Two commands of the `learning-routine` fixture's phrasing: each replay fails at its first step, whose screen before it
     * is never the recorded one, and the agent then finishes the task without a `signature`.
     */
    val ROUTINE_STOPPED = Task(
        name = "routine-stopped",
        kind = TaskKind.SUITE,
        turns = listOf(Turn.Say(Request(RoutineStopped.PHRASING)), Turn.Say(Request(RoutineStopped.PHRASING))),
        devices = setOf(DeviceKind.EMULATOR),
        answers = Answers.NONE,
        verdict = VerdictRule.Finished,
        setup = MESSENGER,
        check = listOf(RoutineStopped),
        dryRun = DryRun("routine-stopped.json"),
        rehearsal = Rehearsal.SetupOnly("its check reads the routine that only two failed replays turn off"),
        testApp = true,
        runsLive = false,
        ownerData = false,
    )

    /**
     * One command of the `learning` fixture that loads its skill, acts in the fixture app and in Settings, and fails by the
     * model's `fail`; its request names the Clock, in whose window it never acts. Its verdict is its check, whatever the end.
     */
    val MULTI_APP = Task(
        name = "multi-app",
        kind = TaskKind.SUITE,
        turns = listOf(Turn.Say(Request("$REQUEST, then look for the Clock in Settings"), ends = null)),
        devices = setOf(DeviceKind.EMULATOR),
        answers = Answers.NONE,
        verdict = VerdictRule.Checked,
        setup = MESSENGER,
        check = listOf(MultiAppCounts),
        dryRun = DryRun("multi-app.json"),
        rehearsal = Rehearsal.SetupOnly("its check reads the counts that only the failed run records"),
        testApp = true,
        runsLive = false,
        ownerData = false,
    )

    /** skill-offer with the draft of the profile's own model; its two commands stay scripted, so that they always make the offer. */
    val LIVE_DRAFT = LearningRun(SKILL_OFFER.copy(name = "skill-offer-live", check = listOf(SkillDraftedLive)), EvaluationSession.NONE)

    /** The series' runs, in their order. */
    val RUNS = listOf(
        LearningRun(ROUTE_SUGGESTION, EvaluationSession.NONE),
        LearningRun(MEMORY_SUGGESTION, EvaluationSession.NONE),
        LearningRun(SKILL_OFFER, EvaluationSession.NONE, checkScripts = listOf(SkillDraftedAndApproved.SCRIPT)),
        LearningRun(ROUTINE_STOPPED, "learning-routine"),
        LearningRun(MULTI_APP, "learning"),
    )
}
