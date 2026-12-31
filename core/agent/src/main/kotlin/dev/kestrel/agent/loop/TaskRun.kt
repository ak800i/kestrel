package dev.kestrel.agent.loop

import dev.kestrel.agent.AgentPorts
import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.CallFault
import dev.kestrel.agent.CallRule
import dev.kestrel.agent.Claim
import dev.kestrel.agent.ContextCounts
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.ErrorTrace
import dev.kestrel.agent.FormattingCounts
import dev.kestrel.agent.Interruption
import dev.kestrel.agent.Ledger
import dev.kestrel.agent.MemoryCounts
import dev.kestrel.agent.ModelUsage
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.VisionCounts
import dev.kestrel.agent.goal.GoalPort
import dev.kestrel.agent.guidance.EntryUse
import dev.kestrel.agent.guidance.GuidanceBudgets
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.agent.guidance.MemoryGuidance
import dev.kestrel.agent.guidance.ReplayOutcome
import dev.kestrel.agent.guidance.RoutineUse
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.guidance.RunUse
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.guidance.TaskScope
import dev.kestrel.agent.loop.clock.ClockApps
import dev.kestrel.agent.memory.MemoryProposals
import dev.kestrel.agent.memory.Recording
import dev.kestrel.agent.memory.ReplayFault
import dev.kestrel.agent.memory.RoutineMatcher
import dev.kestrel.agent.memory.RoutineReplayer
import dev.kestrel.agent.memory.RoutineRequest
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.memory.SwitchStates
import dev.kestrel.agent.memory.TaskMemory
import dev.kestrel.agent.observe.Observation
import dev.kestrel.agent.observe.ObservationBuilder
import dev.kestrel.agent.observe.ObservationInput
import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.agent.observe.QuotedTexts
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.observe.TableEntry
import dev.kestrel.agent.observe.TreeQuality
import dev.kestrel.agent.port.ActionGate
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.EvaluationClockPolicy
import dev.kestrel.agent.port.Gate
import dev.kestrel.agent.port.HandOverEnd
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.OcrLine
import dev.kestrel.agent.port.RoleModel
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.port.TaskLog
import dev.kestrel.agent.replay.JudgeInputs
import dev.kestrel.agent.replay.RequestRecord
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.agent.tools.Tools
import dev.kestrel.agent.transcript.BeforeTestMode
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.DecisionAnswer
import dev.kestrel.agent.transcript.DecisionKind
import dev.kestrel.agent.transcript.InputPart
import dev.kestrel.agent.transcript.InputPartKind
import dev.kestrel.agent.transcript.MessageKind
import dev.kestrel.agent.transcript.ModelOutput
import dev.kestrel.agent.transcript.RequestFailure
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.client.PricedResponse
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.http.ProviderException
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.ActionKind
import dev.kestrel.safety.Assessment
import dev.kestrel.safety.Category
import dev.kestrel.safety.Confirmation
import dev.kestrel.safety.Decision
import dev.kestrel.safety.FieldKind
import dev.kestrel.safety.HandOver
import dev.kestrel.safety.HandOverKind
import dev.kestrel.safety.PlayServices
import dev.kestrel.safety.Proposal
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.SafetyCheck
import dev.kestrel.safety.SafetyRule
import dev.kestrel.safety.TaskAllowance
import dev.kestrel.safety.TaskSafety
import dev.kestrel.safety.TextPlace
import dev.kestrel.safety.TypedSource
import dev.kestrel.safety.Vault
import dev.kestrel.screen.model.MeasuredScroll
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.ScrollMeasure
import dev.kestrel.screen.model.Signature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Ends a task from anywhere in its loop with its reason and its [course] for the learning loop, which only the throw site
 * knows (spec 22.8.2; plan 8H, "Changes to the design" 6); it carries no stack trace and no text of the screen.
 */
internal class Ended(
    val reason: EndReason,
    val course: RunCourse,
    val detail: String? = null,
    val error: ProviderError? = null,
    val summary: String? = null,
    val interruption: Interruption? = null,
    val claim: Claim = Claim.NONE,
) : Exception(null, null, false, false)

/**
 * What one executed call did (design D6): its [outcome] on its [target] (for `StepResult`), or Kestrel's own [result],
 * the words of its result line after `Result (step N): ` ([StepResult.line]), with its [summary] and [last] line; the snapshot [after] it, from which the next observation is built; a data
 * tool's [data] lines; an [extra] text below the result line; a [screenshot]; the [ocr] lines that `look_closer` read and
 * kept, the [maskedOcr] lines that it read but leaves out, and the [ocrCopies] that it read twice, which the
 * observation's redaction pass reads with them;
 * whether it made progress when the step decides that itself ([progress]); the rule that its call broke when the run
 * refused the call after all ([fault], which makes it an invalid tool call); whether it ran at all ([executed] is
 * false when a pause withdrew it); whether a data tool that worked changed nothing ([unchanged]), so that the ledger names
 * nothing; whether the step counts for progress ([counted]); a checklist [repair] counts against progress, not as an
 * invalid action (spec 11.7); the gate that [held] the call before its kind's first
 * run (spec 22.5.3; plan 8C), when the call did not run for that; and whether its result is pages of a list that it read
 * without changing anything ([read], plan 9B's fix round 4), which is evidence as a data tool's result is. A result of
 * Kestrel's own code that is no data tool's, such as a change of the memory that it made and confirmed, [proves] itself in the
 * same way, and a data tool's change that it could not confirm is [unconfirmed] and proves nothing ([evidence]; spec 11.8).
 */
internal class Done(
    val tool: String,
    val outcome: Outcome? = null,
    val target: TableEntry? = null,
    val detail: String? = null,
    val after: ScreenSnapshot? = null,
    val data: Redacted? = null,
    val extra: Redacted? = null,
    val result: String? = null,
    val summary: String? = null,
    val last: String? = null,
    val screenshot: Part.Image? = null,
    val ocr: List<OcrLine> = emptyList(),
    val maskedOcr: List<OcrLine> = emptyList(),
    val ocrCopies: List<OcrLine> = emptyList(),
    val progress: Boolean? = null,
    val fault: CallFault? = null,
    val repair: CallFault? = null,
    val executed: Boolean = true,
    val unchanged: Boolean = false,
    val counted: Boolean = true,
    val held: Held? = null,
    val read: Boolean = false,
    val proves: Boolean = false,
    val unconfirmed: Boolean = false,
    /**
     * Whether a step that acted may complete a checklist item: a loop that stopped before it finished its work acted on the
     * screen, which the completion check counts, but proves no item done (spec 11.4).
     */
    val completes: Boolean = true,
    /** What Kestrel read of the formatting of a list on [after], which the observation of [after] shows (spec 11.3). */
    val formatting: ListFormatting? = null,
    /** The measured drag of a list that a read asked for (spec 11.4), whose settled screen is [after]. */
    val measured: MeasuredScroll? = null,
    /** A tap whose change of a readout of digits the observation of [after] names (spec 11.4), when that pass allows it. */
    val readout: DigitReadout.Tap? = null,
    /** The typing that Kestrel did, with the text that went into the field, its placeholders kept; null when nothing did. */
    val typed: AgentCall.TypeText? = null,
) {
    /** Whether the step failed: its action failed, was refused or failed its check, or its call was not valid. */
    val failed: Boolean get() = outcome is Outcome.Failed || outcome is Outcome.Refused || outcome is Outcome.CheckFailed || invalid || repair != null

    /** Whether its call was not valid after all, which counts as an invalid tool call. */
    val invalid: Boolean get() = fault != null

    /** Whether a `finish` may cite the step as Kestrel's own evidence (spec 11.8). */
    val evidence: Boolean get() = read || proves || (outcome is Outcome.DataOk && !unconfirmed)

    /** How many items the [data] held, as its outcome counted them; the data's note is none. */
    val items: Int get() = (outcome as? Outcome.DataOk)?.count ?: 0
}

/**
 * The gate before a tool kind's first call (spec 22.5.3; plan 8C): the call of [kind] did not run, and [part] is the
 * owner's instructions for it that the run had not shown.
 */
internal class Held(val kind: TaskScope, val part: RunGuidance.Part) {
    override fun toString(): String = "Held(kind=${kind.wire}, part=$part)"
}

/** What the safety check lets a step do (design D13 and D14). */
internal sealed interface Clearance {
    /**
     * Go ahead; [confirmation] is the owner's yes when one was asked, or the earlier yes that [covered] this tap of the
     * same share flow (D14).
     */
    data class Go(val category: Category, val confirmation: Confirmation?, val covered: Boolean = false) : Clearance

    /** The step ends with [done]: a refusal, a hand-over that the owner finished, or a call that the gate held ([Done.held]). */
    data class Stop(val done: Done) : Clearance

    /** A pause withdrew the question: observe again and decide again (D2). */
    data object Again : Clearance
}

/**
 * One task's run (design D1 to D7, D13 to D16, D21 and D24): the loop of observation, model call, tool-call rules, safety
 * check, action and result, with the pause gates of D2, the limits and the escalation of D7, and the report of D24. It
 * tells the goal around it what the command's record needs through [trace] (plan 7A; design 8.1 of sub-project 7).
 */
internal class TaskRun(given: AgentPorts, val settings: AgentSettings, val task: TaskRequest) {
    val vault = Vault()
    val redactor = Redactor(vault)

    // The untrusted texts that the run quoted and has not sent yet (spec 16.5).
    private val quoted = QuotedTexts()

    /**
     * How the run quotes untrusted text: with datamarking when "Mark untrusted text" is on (design D13 of sub-project 6),
     * keeping each quoted text until the model reads it, for the record of where a typed text came from (spec 16.5).
     */
    val quoting = settings.quoting.collecting(quoted)

    // What the round may use besides the screen, from its effective settings (plan 9B, R2-7): its tools and its prompt.
    internal val capabilities = Capabilities.of(settings)

    // The texts of the run's say calls as the owner heard them (plan 9B).
    val said = mutableListOf<String>()

    /** What the run tells the goal around it for the command's record (plan 7A). */
    val trace = RunTrace(given.goal, given.apps, vault, redactor, quoting) { kind, text -> log(kind, text) }
    val limits = Limits(given.clock, given.model.model.countsCredits, task.limits) { usage.credits }
    val steering = SteeringGate(given.goal, limits)

    /** The given ports with the run's own owner port, which traces the dialogue (plan 7A). */
    val ports: AgentPorts = given.withOwner(TracingOwner(given.owner, trace, steering))

    // The owner without the record's trace, for Kestrel's words about a wait: the record names the wait itself.
    private val untraced = given.owner
    val ledger = Ledger()

    /** The run's events for the transcript (plan 8A), whose working time is the limits'. */
    val events = RunEvents(given.goal, given.clock, { limits.workMillis }, redactor) { kind, text -> log(kind, text) }
    lateinit var progress: Progress
        private set
    val escalation = Escalation(ports.model.model)
    private val builder = ObservationBuilder(redactor, settings.agentFree, quoting)
    private val choices = ToolChoices()
    val launches = Launches(this)
    var clockRun: String? = null
        private set
    private val screenSteps = ScreenSteps(this)
    internal val dataSteps = DataSteps(this)
    private val fileSteps = FileSteps(this)
    private val looks = LookCloser(this)
    private val audits = AuditSteps(this)

    // Transcript and evidence numbers stay unique. Only the bounded audit retries are outside the task's step budget.
    private val taskSteps: Int get() = replies - audits.rejections

    // Whether the round had its one closing reply ([TaskRequest.closes]), and whether the next reply is that one.
    private var closed = false
    private var closing = false
    private val repeats = RepeatSteps(this)
    val scrollMeasure: ScrollMeasure? get() = repeats.scrollMeasure

    // How the run's vision parses went (plan 9B, Task 10), which its report names.
    private var visionCounts = VisionCounts()

    /** The run's readings of a list's formatting (spec 11.6), which [ListTextStyles] counts. */
    var formatting = FormattingCounts()
    private val dialogue = DialogueSteps(this)
    private val checklists = ChecklistSteps(this)
    private val searches = HistorySteps(this)
    private val skills = SkillSteps(this)
    private val memories = MemorySteps(this)
    private val waits = WaitSteps(this)

    /** What the run says to the owner and asks him, whose questions share one count of interruptions (D2). */
    val talk = OwnerTalk(this)
    val memory = TaskMemory(redactor)
    private var routes: RunRoutes? = null
    private val recorded = mutableListOf<RoutineStep>()

    // Whether a tap acted on a switch whose state after it Kestrel could not tell, so that a replay could not either.
    private var switchUnclear = false

    // The run's steps for the evaluation's record (spec 16.5).
    internal val path = StepPath()
    private var typedSecret = false
    private var routineNote: String? = null

    // Plan 8H: the routine that the run replayed, with its replay's outcome, and the report that the run made at its end
    // with its course (spec 22.8.2).
    private var routine: RoutineUse? = null
    private var ending: Pair<TaskReport, RunCourse>? = null
    private var finished: Recording? = null
    private var suggestions: List<SuggestionRef> = emptyList()

    var safety = TaskSafety(TaskAllowance.NONE)

    // Spec 22.8.1 (plan 8H, "Changes to the design" 14): the owner's words of this command, folded (its request and his
    // answers and steering in every round of its goal, never an earlier command's), and the contact names that
    // find_contact returned for a query of his words only, which a memory proposal may use as his.
    private val commandWords = task.commandWords.flatMapTo(mutableSetOf(), Normalizer::words)
    private val hisContacts = mutableListOf<String>()

    // The names that the allowance reads: the request's known contact names and memory's aliases (D13).
    private val names: Set<String> get() = task.knownNames + memory.aliasKeys
    lateinit var conversation: Conversation

    /**
     * The owner's instructions and skills in this run (spec 22.5 and 22.6; plans 8C and 8F), from the command's pin and the
     * skill that he started with its `/`; set first, at the run's start.
     */
    lateinit var guidance: RunGuidance

    // Whether the gate before a tool kind holds calls: only the model's, from its first step on; a routine's replay before
    // it runs the owner's recorded steps, which no model chose (spec 22.5.3).
    private var gating = false

    /** Whether a routine's steps run now, which no model chose. */
    var replaying = false
        private set
    lateinit var observation: Observation
    lateinit var snapshot: ScreenSnapshot
    var replies = 0
        private set

    /** What the run sent, shared and deleted after the owner's yes, for the report and the completion check (D14, D24). */
    val sends = Sends(ledger)

    /** What is in front when the run looks at the screen (D16, D24; design 10.2 of sub-project 7). */
    val frontCheck = FrontCheck(this)

    // The steps whose result is evidence, which a finish may cite ([Done.evidence]): data steps that gave a result, list reads
    // (plan 9B's fix round 4), which moved the list but changed nothing in it, and what Kestrel's own code did and confirmed.
    private val durableResults = mutableSetOf<Int>()
    private val screenResults = mutableSetOf<Int>()
    private val resultSteps: Set<Int> get() = durableResults + screenResults
    private val ownerSteps = mutableSetOf<Int>()

    // The steps that acted on the screen without failing, other than list reads, which the completion check counts as the
    // task's own action (spec 11.8); [workSteps] are those of them that may complete a checklist item.
    private val actedSteps = mutableSetOf<Int>()
    private val workSteps = mutableSetOf<Int>()

    // The newest step that acted, with the observation of its result, which Kestrel itself recorded (spec 11.8).
    private class ActedResult(val step: Int, val observation: Observation)

    private var actedResult: ActedResult? = null
    val lastChecked = mutableMapOf<String, Boolean>()

    /**
     * The percent that each slider showed after the task's last set_slider on it, or else the percent asked for, by key
     * (design D19 of sub-project 6).
     */
    val lastSlider = mutableMapOf<String, Int>()
    var confirmed = 0
    var unconfirmed = 0
    var beforeTestMode = 0
    private var declined = false

    // The exact answer of the newest finish, in its spoken form, which only a report of its claim names.
    private var answer: String? = null

    // The model's calls of `skill` and `memory` (spec 22.9.4; plan 8I).
    private var skillCalls = 0
    private var memoryCalls = 0

    // Spec 11.7 (plan 8I's fix round, F1): each model's credits and tokens, the run's one record of its cost.
    private val usage = RunUsage()
    private var pendingPrompt = ""

    // The owner's words of the request, redacted once (design 8.2 of sub-project 7).
    private lateinit var request: Redacted

    suspend fun run(): TaskReport = try {
        start()
        while (true) turn()
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException()
    } catch (e: Ended) {
        if (e.course != RunCourse.OUTSIDE && learnsFromGoal()) recalled(Unit) { routes?.checkAttempts() }
        if (e.reason == EndReason.UNVERIFIED && dataSteps.timers.hasTimers) {
            report(e.reason, TimerChecks.WARNING, null, null, null, e.course)
        } else {
            report(e.reason, e.detail, e.error, e.summary, e.interruption, e.course, e.claim)
        }
    }

    /**
     * The report of a task that was cancelled with [reason], and [interruption] when a touch interrupted it, from what it
     * had done so far (D24, D32 item 4); its course is outside the agent's (plan 8H).
     */
    fun cancelled(reason: EndReason, interruption: Interruption? = null, failure: ErrorTrace? = null): TaskReport =
        report(reason, null, null, null, interruption, RunCourse.OUTSIDE, failure = failure)

    /**
     * What this run used and how it ended (spec 22.8.2; plan 8H, "Changes to the design" 6, 7 and 8), for the [report] that
     * it made at its end, whose course it carries; a report that the run did not make counts as an end outside its course.
     * It holds the instructions files, memory entries and skills that a sent request held, the apps in whose windows a step
     * acted, and the routine that it replayed with its replay's outcome.
     */
    fun use(report: TaskReport): RunUse {
        val course = ending?.takeIf { it.first === report }?.second ?: RunCourse.OUTSIDE
        val present = present()
        return RunUse(
            course = course,
            files = present.files,
            entries = present.entries,
            skills = present.skills,
            actedApps = memory.actedApps,
            routine = routine,
        )
    }

    // What a sent request held (plan 8H): the instructions files, the memory entries and the skills, which the learning
    // loop records, with the tokens of the standing block and of the guidance, which spec 22.9.4's counts add (plan 8I).
    private class Present(
        val files: List<GuidanceReference>,
        val entries: List<EntryUse>,
        val skills: List<GuidanceReference>,
        val standingTokens: Int,
        val guidanceTokens: Int,
    )

    private fun present(): Present {
        // A run that ended before it made its guidance (a cancellation at its start) sent no request.
        if (!::guidance.isInitialized) return Present(emptyList(), memory.present(emptyList()), emptyList(), 0, 0)
        return Present(guidance.present(), memory.present(guidance.presentMemory()), guidance.presentSkills(), guidance.standingTokens, guidance.guidanceTokens)
    }

    // Spec 22.9.4's counts of what entered the run's sent requests (plan 8I, change 8), by the rule of [present].
    private fun contextCounts(): ContextCounts = present().let { present ->
        ContextCounts(
            files = present.files.size,
            entries = present.entries.size,
            skills = present.skills.size,
            skillCalls = skillCalls,
            memoryCalls = memoryCalls,
            standingTokens = present.standingTokens,
            guidanceTokens = present.guidanceTokens,
        )
    }

    private suspend fun start() {
        clockRun = ports.clockPolicy?.activeRun()
        // Spec 22.5.1: the standing block passes the run's redactor before anything else of the run, so that its
        // placeholders depend on the pinned files alone and it is the same for every command.
        val launcher = advisory("apps", emptyList()) { ports.apps.launcherApps() }.filter { !settings.closed(it.packageName) }
        // Spec 22.5.5 (plan 8E): the command's pinned memory, its aliases and facts for the run and its notes and scoped files as guidance.
        memory.load(advisory("guidance", emptyList()) { ports.guidance.memory() }, launcher)
        routes = ports.guidance.routes?.let { RunRoutes(it, launcher) }
        val pinned = advisory("guidance", emptyList()) { ports.guidance.instructions() } + MemoryGuidance.files(memory.files)
        val pinnedSkills = advisory("guidance", emptyList()) { ports.guidance.skills() }
        guidance = RunGuidance(pinned, pinnedSkills, GuidanceBudgets.of(ports.model.model), redactor, launcher, task.skill)
        val standing = guidance.standing()
        checklists.start(task.checklist)
        request = TaskText.request(task, redactor)
        log(TaskLog.Kind.START, TaskLogLines.request(request.text))
        // A resumed goal's request is in its record already (design 7.6 of sub-project 7).
        if (task.resume == null) trace.requested(request)
        val first = frontCheck.checked(fresh())
        val facts = memory.context(task.text)
        safety = OwnerWords.seeded(task, names, memory.usedValues)
        // Plan 9B, Task 10: a first screen that the tree cannot show gets the vision parse's lines.
        observation = observe(first, last = null, targetKey = null, ocr = vision(first))
        // A resumed goal replays no routine: it continues from its checklist (design 7.6 of sub-project 7). The routines are
        // the command's pinned ones (spec 22.5.2 and 22.6.4; plan 8F): one approved after the pin, or pending, never matches.
        if (task.resume == null) {
            val routines = advisory("guidance", emptyList()) { ports.guidance.routines() }
            RoutineMatcher.match(task.text, routines.map { it.routine }, memory.aliasKeys, task.knownNames)?.let { match ->
                log(TaskLog.Kind.START, TaskLogLines.ROUTINE_MATCHED)
                events.started(RunKind.ROUTINE, RunCause.COMMAND, ports.model.model, routine = redactor.redact(match.routine.name))
                // Spec 22.8.2 (plan 8H): the routine's outcome is its replay's; an end or a cancellation during it counts nothing.
                val pinned = routines.first { it.routine === match.routine }
                fun replay(outcome: ReplayOutcome) = RoutineUse(pinned.path, pinned.revision, outcome)
                routine = replay(ReplayOutcome.NotCounted)
                replaying = true
                val end = RoutineReplayer(this).replay(match)
                replaying = false
                when (end) {
                    is RoutineReplayer.ReplayEnd.Ran -> {
                        dataSteps.timers.checkRunning()
                        // A replay whose last step brought a screen that the routine did not record ran unchecked (spec 11.9).
                        routine = replay(if (end.checked) ReplayOutcome.Replayed else ReplayOutcome.NotCounted)
                        throw Ended(EndReason.FINISHED, RunCourse.REPLAYED, summary = "I ran the routine '${match.routine.name}'.")
                    }
                    is RoutineReplayer.ReplayEnd.Stopped -> {
                        routine = replay(end.failure.outcome)
                        if (end.failure.fault == ReplayFault.TOOL_OFF) talk.say(ROUTINE_TOOL_OFF)
                        routineNote = end.failure.note
                    }
                }
                events.handedToAgent()
                if (!ownerKeepsPhone) observation = observe(fresh(), last = null, targetKey = null)
            }
        }
        ports.model.model.lightweight.unusable?.let { throw Ended(EndReason.MODEL_UNUSABLE, RunCourse.OUTSIDE, it) }
        gating = true
        val model = ports.model.model
        // Spec 22.5.3: the app in front of the run's own first checked observation, after a routine's replay too.
        val front = frontApp()
        val scoped = guidance.atStart(task.text, front, safety.allowance.categories.mapNotNull(TaskScope::ofCategory).toSet())
        // Spec 22.6.3 (plan 8F): the skill that the owner started with its `/` enters the context with the scoped guidance,
        // as a load at the run's start, and the command's record learns that it started.
        val started = guidance.started()
        if (started != null) trace.skillStarted()
        val begun = RunGuidance.Part.joined(listOfNotNull(scoped, started))
        val shared = TaskText.context(task, settings.safety.testMode, facts, redactor, standing?.text, begun?.text)
        audits.began(request, task.resume?.done.orEmpty() + ledger.lines, shared?.parts?.firstOrNull { it.kind == InputPartKind.FACTS }?.text)
        val message = TaskText.message(task, request, today, safety.allowance.describe(settings.safety.mode), routineNote, quoting, started = started != null, steps = task.limits.replies, form = ports.clock.form, waited = task.resume?.wait?.let { WaitSteps.resumed(it, ports.clock.now()) })
        // The records block's quoted texts and a resumed goal's are texts that the model reads, as a screen is.
        safety = safety.withRead(task.conversationQuoted)
        shared?.let { sent(it.text.text) }
        sent(message.text)
        // Spec 11.7: the model's first observation counts as seen; the screens of a routine's replay before it reached no model.
        progress = Progress(observation.fingerprint, done = checklists.doneIds())
        val frame = StepFrame.of(settings)
        conversation = Conversation(
            system = frame.system,
            tools = frame.tools,
            context = shared?.text,
            task = message,
            first = observation,
            taskId = task.id,
            signedThinking = model.lightweight.signedThinking || model.versatile.signedThinking,
        )
        pendingPrompt = observation.text
        events.started(RunKind.AGENT, RunCause.of(task.resume, routineFailed = routineNote != null), model)
        events.input(
            shared?.parts.orEmpty() + InputPart(InputPartKind.TASK, message.text) + InputPart(InputPartKind.FIRST_OBSERVATION, observation.text),
            standing?.references.orEmpty() + begun?.references.orEmpty(),
            observation,
        )
    }

    // The local date and time of the task message (D3).
    val today: String by lazy { DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy, HH:mm", Locale.ENGLISH).format(ports.clock.now()) }

    private suspend fun turn() {
        gate()
        if (resumePending && !ownerKeepsPhone) resumed()
        checkLimits()
        // A resume during the limit's question is observed before this turn's model call too (D2).
        if (resumePending && !ownerKeepsPhone) resumed()
        steer()
        recalled(null) { routes?.advice(observation, redactor) }?.let {
            conversation.addGuidance(replies, it)
            sent(it.text)
        }
        // The step's number for the goal, once the waits before the step are over (design 10.5 of sub-project 7).
        trace.stepStarted(replies + 1)
        // What the model reads now: the last step's results, the new observation, a data tool's result, steering.
        sent(pendingPrompt)
        val priced = callModel()
        replies++
        val closing = closing.also { this.closing = false }
        if (priced == null) {
            path.invalid(null, CallFault(CallRule.MALFORMED), frontApp())
            tellStepsLeft()
            handle(escalation.invalid(progress, null, replies))
            return
        }
        account(priced)
        val message = priced.response.message
        when (val reply = ToolCalls.read(priced.response, observation.table, vault, quoting, capabilities)) {
            is Reply.Invalid -> {
                path.invalid(reply.tool, reply.fault, frontApp())
                val left = stepsLeft()
                conversation.add(Step(replies, message, reply.results, reprompt = reply.reprompt, stepsLeft = left))
                for (result in reply.results) events.otherResult(result, replies)
                reply.reprompt?.let { events.messageSent(MessageKind.REPROMPT, replies, it.text) }
                pendingPrompt = (reply.results.map { it.text.text } + listOfNotNull(reply.reprompt?.text, left.text)).joinToString("\n")
                handle(escalation.invalid(progress, reply.tool, replies))
            }
            is Reply.Act -> if (closing && reply.call !is AgentCall.Finish && reply.call !is AgentCall.Fail) notAtLimit(message, reply) else act(message, reply)
        }
    }

    private fun stepsLeft(): Redacted = TaskText.stepsLeft(limits.left(taskSteps), task.limits.replies, closes = task.closes && !closed)

    // The round's budget where no step's result says it: after a reply that no provider could read, and in a new round.
    private suspend fun tellStepsLeft(opening: String? = null) {
        val text = listOfNotNull(opening, stepsLeft().text).joinToString(" ")
        conversation.addKestrelMessage(replies, Redacted.kestrel(text))
        pendingPrompt += "\n" + text
        events.messageSent(MessageKind.STEPS_LEFT, replies, text)
    }

    // Spec 11.7: the reply after the round's last step ends the task or does nothing, and the owner is asked next.
    private suspend fun notAtLimit(message: ChatMessage.Assistant, reply: Reply.Act) {
        val started = ports.clock.elapsedMillis()
        events.calling(reply.callId, reply.name, replies, ofResponse = true, others = reply.notRun)
        val line = StepResult.line(replies, TaskText.NOT_RUN_AT_LIMIT)
        conversation.add(Step(replies, message, listOf(ResultText(reply.callId, reply.name, Redacted.kestrel(line), failed = true)) + reply.notRun))
        pendingPrompt = line
        events.resultSent(CallStatus.NOT_RUN, line, null, screenshot = null, actionMillis = ports.clock.elapsedMillis() - started)
        log(TaskLog.Kind.ACTION, "${reply.name}: not run, the round's steps are used up")
    }

    // The owner's steering since the last turn (spec 11.2), after the result of the step it may have withdrawn.
    private suspend fun steer() {
        for (steer in ports.goal.takeSteering()) {
            sends.forgetConfirmedFlow()
            val before = safety.allowance.describe(settings.safety.mode)
            safety = OwnerWords.steered(safety, steer.text, names)
            heard(steer.text)
            // Only a sentence that the steering changed is repeated: remembering joins the allowance but not its sentence (plan 8H).
            val message = TaskText.steered(steer, replies, safety.allowance.describe(settings.safety.mode).takeIf { it != before }, redactor)
            conversation.addOwnerMessage(replies, message)
            audits.steered(message)
            // Spec 22.5.3: steering that names an app or a contact or adds a category gets its guidance right after it, in
            // a message of Kestrel's own, so that a file's words never become the owner's (D43).
            val arrival = guidance.steered(steer.text, safety.allowance.categories.mapNotNull(TaskScope::ofCategory).toSet())
            arrival?.let { conversation.addGuidance(replies, it.text) }
            pendingPrompt += listOfNotNull(message.text, arrival?.text?.text).joinToString("\n", prefix = "\n")
            events.messageSent(MessageKind.STEERING, replies, message.text)
            arrival?.let { arrived(it, step = null) }
        }
    }

    private suspend fun act(message: ChatMessage.Assistant, reply: Reply.Act) {
        val screen = observation.screen
        // The app in front of the screen that the model saw, in whose window a step without a target acts (plan 8H).
        val front = frontApp()
        val started = ports.clock.elapsedMillis()
        events.calling(reply.callId, reply.name, replies, ofResponse = true, others = reply.notRun)
        when (reply.name) {
            Tools.SKILL -> skillCalls++
            Tools.MEMORY -> memoryCalls++
        }

        val target = when (val call = reply.call) {
            is AgentCall.Tap -> observation.table.entry(call.target)
            is AgentCall.LongPress -> observation.table.entry(call.target)
            is AgentCall.TypeText -> observation.table.entry(call.target)
            is AgentCall.Scroll -> call.target?.let(observation.table::entry)
            is AgentCall.Swipe -> call.target?.let(observation.table::entry)
            is AgentCall.SetSlider -> observation.table.entry(call.target)
            else -> null
        }
        val cited = (reply.call as? AgentCall.Finish)?.evidence.orEmpty().filter { it.command == null }.mapNotNull { it.step }
        path.started(reply.name, typed(reply.call), (reply.call as? AgentCall.TypeText)?.let { field(target) }, front, cited)
        // Spec 22.5.3: a data tool's kind is held here; an action's kind, which the safety check rates, in [decide].
        // Plan 8E (review round 3): typing that holds a vault value is recorded in the goal's encrypted record before it is
        // dispatched ([RunTrace.secretTyped]), so that no later round of the goal, also after Kestrel's process ended and the
        // goal was restored, learns a route; the mark never goes back. The record's save is attempted first; a failure of it
        // is logged by its class and never ends the task, and the mark still holds in this process, because the goal sets it
        // before it saves.
        val call = reply.call
        if (call is AgentCall.TypeText && Vault.PLACEHOLDER.containsMatchIn(call.text) && !typedSecret) {
            typedSecret = true
            trace.secretTyped()
        }
        if (reply.name in Tools.WEB && !ports.goal.webUsed) trace.webUsed()
        val switch = (call as? AgentCall.Tap)?.let { target?.key }?.let { SwitchStates.of(snapshot, it) }
        val gated = TaskScope.ofTool(reply.name)?.let(::held)
        val finishing = gated == null && call is AgentCall.Finish
        val riding = if (finishing) reply.ride?.let { checklists.checkRide(it, doneSteps(), finishing = true) } else null
        val done = gated?.let { Done(reply.name, held = it, executed = false) } ?: waits.takenBack(call) ?: execute(call, riding)
        done.held?.let { held ->
            path.ended()
            notYet(message, reply, held, started)
            return
        }
        val failed = done.failed
        if (done.evidence) {
            if (done.tool in SCREEN_READS) screenResults += replies else durableResults += replies
        }
        if (done.result == StepResult.OWNER_DID_IT) ownerSteps += replies
        if (done.executed && !failed && done.tool in Tools.ACTING && !done.read) {
            actedSteps += replies
            if (done.completes) workSteps += replies
        }
        val rode = when {
            finishing -> riding?.let(checklists::notKept)
            !done.executed -> null
            else -> reply.ride?.let { checklists.keep(checklists.checkRide(it, doneSteps())) }
        }
        path.acted(done.outcome)
        (done.fault ?: done.repair)?.let(path::broke)
        path.ended()
        val first = StepResult(replies, done.tool, done.outcome ?: Outcome.Answered, done.target, observation.appLabel, done.detail, quoting)
        // Plan 9B, Task 10: a screen that the tree cannot show gets the vision parse's lines, unless look_closer read it.
        // While the owner has his phone, no step shows the model his app (spec 11.7).
        val next = done.after?.takeUnless { ownerKeepsPhone }?.let {
            observe(it, done.last ?: first.lastLine(), done.target?.key, done.ocr.ifEmpty { vision(it) }, done.maskedOcr, done.ocrCopies, done.formatting)
        }
        if (next != null && replies in actedSteps) actedResult = ActedResult(replies, next)
        // `Changes` leaves another screen's title to the loop, which takes it from the new observation, redacted there.
        val outcome = if (done.outcome is Outcome.AnotherScreen) Outcome.AnotherScreen(next?.title) else done.outcome
        val result = first.copy(outcome = outcome ?: Outcome.Answered)
        var line = done.result?.let { StepResult.line(replies, it) } ?: result.resultLine()
        // A data tool that opened an app (navigate, share_media) brings both: its lines go with the result line.
        val data = done.data?.takeIf { next == null }
        if (next != null) done.data?.let { line += "\n" + it.text }
        done.extra?.let { line += "\n" + it.text }
        next?.let { observed -> done.readout?.let { readoutLine(it, observed) } }?.let { line += "\n" + it }
        rode?.let { line += "\n" + it }
        if (rode != null || done.repair != null || call is AgentCall.UpdateChecklist || !checklists.checklist?.open.isNullOrEmpty()) {
            line += "\n" + checklists.references(doneSteps())
        }
        if (frontCheck.takeAppStopped()) line += "\n" + APP_STOPPED
        // Spec 22.5.3: an app first in front after this step, or a contact that this data step first names, gets its
        // guidance below the result line, where it never shrinks.
        val arrival = guidance.afterStep(
            next?.let { frontApp() },
            done.data?.takeIf { done.tool in CONTACT_TOOLS }?.let { quoting.unmarked(it.text) },
        )
        val sentLine = listOfNotNull(line, arrival?.text?.text).joinToString("\n")
        // The audit reads what a typing step put into its field beside its result, and Kestrel's note on it (plan 9B, fix round 2).
        val typed = done.typed?.let {
            " It typed \"${it.text}\"${if (it.at == TextPlace.WHOLE) "" else " at the ${it.at.wire}"}." + done.extra?.let { note -> " ${note.text}" }.orEmpty()
        }
        audits.stepped(line.lineSequence().first() + typed.orEmpty(), (call as? AgentCall.Say)?.text)
        val left = stepsLeft()
        conversation.add(
            Step(
                number = replies,
                reply = message,
                results = listOf(ResultText(reply.callId, reply.name, Redacted.kestrel(line), failed)) + reply.notRun,
                observedCall = if (next != null || data != null) reply.callId else null,
                observation = next,
                data = data,
                summary = Redacted.kestrel(done.summary ?: result.summary()),
                screenshot = done.screenshot,
                guidance = arrival?.text,
                stepsLeft = left,
            ),
        )
        pendingPrompt = listOfNotNull(sentLine, next?.text, data?.text, left.text).joinToString("\n")
        events.resultSent(done.status(), sentLine, data?.text, done.screenshot, ports.clock.elapsedMillis() - started, next)
        arrival?.let { arrived(it, step = replies) }
        // The owner reads the activity log, so its line has no marks; the PROMPT entry keeps what the model got.
        log(TaskLog.Kind.ACTION, TaskLogLines.step(done.tool, quoting.unmarked(line), ports.clock.elapsedMillis() - started))
        done.data?.let { trace.data(done.tool, replies, it, done.items) }
        done.data?.let { audits.data(replies, done.tool, it.text) }
        // Spec 22.8.2 (plan 8H, "Changes to the design" 8): the app in whose window a step acted on the screen; opening an
        // app acts in none, nor does a data step.
        if (done.executed && !failed && done.tool in Tools.ON_SCREEN) (target?.packageName ?: front)?.let(memory::actedIn)
        // A step that counts neither way still showed the run its screen, which is no news later (spec 11.7).
        if (done.invalid || !done.counted) next?.let { progress.saw(it.fingerprint) }
        if (done.invalid) {
            handle(escalation.invalid(progress, done.tool, replies))
            return
        }
        if (done.executed) record(reply, target, screen, failed, switch)
        if (!done.counted) return
        progress.record(
            done.tool, done.outcome, next?.fingerprint, done.data?.text, added = done.progress == true, targeted = done.target != null,
            done = if (failed) emptySet() else checklists.doneBy(replies),
        )
        ledger(done, outcome)
        trace.ledger(ledger.lines)
        val escalate = escalation.afterStep(progress, replies)
        if (escalate == Escalate.SWITCHED) stuckSwitch()
        handle(escalate)
    }

    // Spec 11.7: a switch for steps without progress tells the model why, in Kestrel's message after the last step, which
    // every later request holds; a switch after invalid calls adds none, since their results say what was wrong.
    private suspend fun stuckSwitch() {
        conversation.addKestrelMessage(replies, Redacted.kestrel(Escalation.STUCK_SWITCH_NOTE))
        pendingPrompt += "\n" + Escalation.STUCK_SWITCH_NOTE
        events.messageSent(MessageKind.STUCK_SWITCH, replies, Escalation.STUCK_SWITCH_NOTE)
    }

    // Spec 22.5.3: the first call of a tool kind whose guidance the run has not shown does not run. Its result is the
    // guidance, and the model calls again with it in view; the call counts neither as progress nor as a step without
    // progress, as update_checklist does not, and its reply's other calls are not run. The step has no observation, so
    // its result never shrinks.
    private suspend fun notYet(message: ChatMessage.Assistant, reply: Reply.Act, held: Held, started: Long) {
        val summary = StepResult.line(replies, GuidanceText.notYet(held.kind))
        val line = listOfNotNull(summary, held.part.text.text).joinToString("\n")
        val left = stepsLeft()
        conversation.add(Step(replies, message, listOf(ResultText(reply.callId, reply.name, Redacted.kestrel(line))) + reply.notRun, summary = Redacted.kestrel(summary), stepsLeft = left))
        pendingPrompt = line + "\n" + left.text
        events.resultSent(CallStatus.NOT_RUN, line, null, screenshot = null, actionMillis = ports.clock.elapsedMillis() - started)
        arrived(held.part, step = replies)
        log(TaskLog.Kind.ACTION, "${reply.name}: not run yet, the owner's instructions for ${held.kind.wire} came first")
    }

    // The gate before the model's first call of [kind] (spec 22.5.3): its guidance that the run has not shown, or null.
    private fun held(kind: TaskScope): Held? = if (gating) guidance.beforeCall(kind)?.let { Held(kind, it) } else null

    // Guidance that arrived after this step: the run's guidance records where it is held (spec 22.6.2), in the result of
    // [step] or, when null, in a message that every request holds; the transcript records its event.
    private suspend fun arrived(part: RunGuidance.Part, step: Int?) {
        guidance.arrived(part, step)
        events.guidanceArrived(replies, part.text.text, part.references)
    }

    // The quoted texts that [text], which goes to the model now, holds are untrusted texts that it read: only what [quoting]
    // quoted, never the owner's words or Kestrel's own sentences, which tell where a text that it types came from (spec 16.5).
    private fun sent(text: String) {
        safety = safety.withRead(quoted.sent(text))
    }

    // Where the text that [call] types came from, by the safety check's own rule and state (spec 16.5).
    private fun typed(call: AgentCall): TypedSource? = when (call) {
        is AgentCall.TypeText -> TypedSource.of(call.text, safety)
        is AgentCall.AddContact -> TypedSource.ofContact(call.name, call.number, safety)
        else -> null
    }

    // The kind of field that a `type_text` types into: the element of [target] on the screen that the model saw.
    private fun field(target: TableEntry?): FieldKind? = target?.key?.let(snapshot::element)?.let(FieldKind::of)

    // The task's record for routines (D23), the labels that its steps acted on, for route notes (D22), and the apps that
    // they acted in, for the command's record (design 8.1 of sub-project 7).
    private suspend fun record(reply: Reply.Act, target: TableEntry?, before: Signature?, failed: Boolean, switch: SwitchStates.Reading?) {
        val call = reply.call
        if (call is AgentCall.TypeText && Vault.PLACEHOLDER.containsMatchIn(call.text)) typedSecret = true
        if (failed || reply.name in UNRECORDED) return
        memory.acted(target?.packageName, target?.viewLabel)
        routes?.acted(target?.packageName, target?.viewLabel)
        target?.packageName?.let { trace.acted(it) }
        // As Kestrel read them, without datamarking's marks (design D13 of sub-project 6).
        val arguments = reply.arguments
        val switchedTo = switch?.let { was ->
            val now = target?.key?.let { SwitchStates.of(snapshot, it) }?.on
            // A tap on a radio button always chooses it, also when its dialog closes with it.
            if (was.radio) true else now.takeIf { it != was.on && was.on != null }
        }
        val opened = switch?.own == false && before != null && observation.screen?.sameScreen(before) == false
        if (switch != null && switchedTo == null && !opened) switchUnclear = true
        recorded += RoutineStep(
            tool = reply.name,
            key = target?.key,
            // As the observation showed it, redacted with its neighbours and the task's vault, which is gone when the
            // owner saves the routine (D17, D23), and without datamarking's marks, which a routine never keeps (design
            // D13 of sub-project 6).
            label = target?.shownLabel?.let(quoting::unmarked),
            className = target?.className,
            packageName = target?.packageName,
            category = (arguments["category"] as? JsonPrimitive)?.content,
            before = before,
            // No screen where Android's window list stayed between two screens (section 9.2): the replay checks none there.
            after = observation.screen,
            title = observation.title,
            text = (call as? AgentCall.TypeText)?.text,
            arguments = arguments,
            switchedTo = switchedTo,
        )
    }

    /**
     * A step of a routine's replay (D23): its observation, its `ACTION` entry and its ledger line, as a model's step has,
     * and for the command's record its data and the app that it acted in (design 8.1 of sub-project 7). A replay runs
     * before the model's first step, so its result line and the record name it by the routine's own [step] number.
     */
    internal suspend fun replayed(done: Done, started: Long, step: Int) {
        val first = StepResult(step, done.tool, done.outcome ?: Outcome.Answered, done.target, observation.appLabel, done.detail, quoting)
        val next = done.after?.let { observe(it, done.last ?: first.lastLine(), done.target?.key, done.ocr, done.maskedOcr, done.ocrCopies) }
        val outcome = if (done.outcome is Outcome.AnotherScreen) Outcome.AnotherScreen(next?.title) else done.outcome
        val line = done.result?.let { StepResult.line(step, it) } ?: first.copy(outcome = outcome ?: Outcome.Answered).resultLine()
        // A routine's step goes to no model, so its body is the observation that Kestrel read after it.
        events.resultSent(done.status(), line, done.data?.text, screenshot = null, actionMillis = ports.clock.elapsedMillis() - started, observation = next)
        log(TaskLog.Kind.ACTION, TaskLogLines.step(done.tool, quoting.unmarked(line), ports.clock.elapsedMillis() - started, routine = true))
        done.data?.let { trace.data(done.tool, step, it, done.items) }
        if (done.executed && !done.failed) done.target?.packageName?.let { trace.acted(it) }
        if (done.executed) ledger(done, outcome)
        trace.ledger(ledger.lines)
    }

    internal suspend fun execute(call: AgentCall, ride: ChecklistSteps.RideCheck? = null): Done {
        val before = changes
        return try {
            steering.before(call)
            perform(call, ride)
        } catch (_: SteeringGate.Withdrawn) {
            sends.forgetConfirmedFlow()
            steering.awaitInput()
            val partial = changes > before
            val result = if (partial) PARTLY_DONE else WITHDRAWN
            Done(
                call.tool, outcome = if (partial) Outcome.CheckFailed(result) else null, result = result, summary = "Step $replies: $result", last = result,
                executed = partial, completes = false, counted = false, after = if (ownerKeepsPhone) null else fresh(),
            )
        }
    }

    private suspend fun perform(call: AgentCall, ride: ChecklistSteps.RideCheck?): Done = when (call) {
        is AgentCall.Tap, is AgentCall.LongPress, is AgentCall.TypeText, is AgentCall.Scroll, is AgentCall.Swipe, is AgentCall.SetSlider,
        is AgentCall.Back, is AgentCall.Home,
        -> screenSteps.element(call)
        is AgentCall.OpenApp -> screenSteps.openApp(call)
        is AgentCall.OpenUrl, is AgentCall.OpenDeepLink -> screenSteps.openLink(call)
        is AgentCall.OpenSettings -> screenSteps.openSettings(call)
        is AgentCall.Wait -> screenSteps.wait(call)
        is AgentCall.WaitForTime -> waits.forTime(call)
        is AgentCall.WaitForNotification -> waits.forNotification(call)
        is AgentCall.WaitForScreen -> waits.forScreen(call)
        is AgentCall.LookCloser -> looks.step(call)
        is AgentCall.AskUser -> dialogue.askUser(call)
        is AgentCall.Say -> dialogue.say(call)
        is AgentCall.Finish -> finish(call, ride)
        is AgentCall.Fail -> throw Ended(EndReason.FAILED_BY_MODEL, RunCourse.AGENT_FAILED, detail = spoken(call.reason), claim = Claim.IMPOSSIBLE)
        is AgentCall.Memory -> memories.step(call)
        is AgentCall.UpdateChecklist -> checklists.update(call, doneSteps())
        is AgentCall.SearchConversations -> searches.search(call)
        is AgentCall.Skill -> skills.step(call)
        is AgentCall.Repeat -> repeats.step(call)
        is AgentCall.OnFiles -> fileSteps.run(call)
        else -> dataSteps.run(call)
    }

    // --- The model ---

    private suspend fun callModel(): PricedResponse? {
        while (true) {
            val role = escalation.role
            val current = escalation.current
            val reasoning = Conversation.reasoning(role)
            val choice = choices.choice(current.id, reasoning)
            // The history budget of the model that gets the request, also after a switch, from the owner's setting (D54).
            val info = ports.model.model
            val budget = HistoryBudget.of(current, info.localOllama, conversation.fixedTokens, info.historyBudget)
                ?: throw Ended(EndReason.CONTEXT_TOO_SMALL, RunCourse.OUTSIDE)
            val request = conversation.request(choice, reasoning, replies + 1, budget) ?: throw Ended(EndReason.CONTEXT_TOO_SMALL, RunCourse.OUTSIDE)
            log(TaskLog.Kind.PROMPT, "model=${current.id} role=$role new: $pendingPrompt")
            events.requestSent(replies + 1, role, current, conversation.shrunkSteps, conversation.leftOutSteps, budget, conversation.compactedAt)
            // Plan 8H: what this request holds is present in the run from now on.
            guidance.sent()
            memory.sent()
            try {
                val step = replies + 1
                val priced = ports.model.call(role, request, step)
                ports.requests.recorded(
                    RequestRecord.Step(step, role, current.id, request, settings, JudgeInputs(snapshot, observation.table, observation.appLabel, safety, ports.data.webAddresses.toMap())),
                    priced.response,
                )
                return priced
            } catch (e: ProviderException) {
                val error = e.error
                events.requestFailed(RequestFailure.of(error))
                log(TaskLog.Kind.ERROR, TaskLogLines.providerFailed(error))
                when {
                    choices.fallBack(current.id, choice, error) -> continue
                    error is ProviderError.BadRequest && current.signedThinking && !conversation.growsOnly && !conversation.forgotThinking -> conversation.growOnly()
                    error is ProviderError.BadRequest && conversation.forgetThinking() -> log(TaskLog.Kind.ERROR, "the provider refused the thinking; it is left out from now on")
                    error == ProviderError.Malformed -> return null
                    escalation.switchesFor(error, progress, replies) -> continue
                    else -> throw Ended(EndReason.PROVIDER, RunCourse.OUTSIDE, error = error)
                }
            }
        }
    }

    /**
     * The completion audit's one request to the lightweight model for [evidence] (plan 9B, Task 11), whose cost counts as
     * the run's; a provider's error, a timeout or a reply that is no verdict gives [Audit.Unavailable].
     */
    suspend fun audited(evidence: AuditEvidence): Audit {
        val request = CompletionAudits.request(evidence)
        val response = aside(request, "audit", ModelRole.LIGHTWEIGHT)?.response
        ports.requests.recorded(RequestRecord.Audit(replies, ModelRole.LIGHTWEIGHT, roleModel(ModelRole.LIGHTWEIGHT).id, request, evidence), response)
        return response?.let(CompletionAudits::verdict) ?: Audit.Unavailable
    }

    /**
     * Counts [answered], what a request beside the run's steps or a web search cost, once as the run's own: for the report
     * and the round's limit, and for the conversation's transcript.
     */
    fun spent(answered: ModelUsage) {
        usage.add(answered)
        events.spent(answered)
    }

    // One request beside the run's steps to [role]'s model (plan 9B, Tasks 10 and 11), whose cost counts as the run's; null
    // after a provider's error or a timeout.
    private suspend fun aside(request: ChatRequest, what: String, role: ModelRole): PricedResponse? {
        val model = roleModel(role)
        val priced = try {
            withTimeoutOrNull(ASIDE_MILLIS) { ports.model.call(role, request, replies) } ?: return null
        } catch (e: ProviderException) {
            log(TaskLog.Kind.ERROR, "$what: ${e.error}")
            return null
        }
        val tokens = priced.response.usage
        spent(ModelUsage(model.id, priced.cost.credits, tokens.input, tokens.output, tokens.cacheRead, tokens.cacheWrite))
        return priced
    }

    /**
     * The vision parse's lines for [after] (plan 9B, Task 10): on a screen that the tree cannot show ([TreeQuality.poor]),
     * where Kestrel may take a screenshot without asking and a model of the profile takes images ([imageRole]), the parse of the picture,
     * repaired with OCR on the same picture and requested once more when too few of its texts agree with OCR, or when its reply
     * is malformed though whole ([VisionParses.worthAsking]); the elements that the tree already has are left out. None otherwise, after a failed parse, or when the second
     * reply is malformed or disagrees too. A reply cut at the output limit or filtered would come back so again, so only a whole
     * reply is asked for once more, whether it was malformed or disagreed (plan 9B, A78).
     */
    private suspend fun vision(after: ScreenSnapshot): List<OcrLine> {
        if (!TreeQuality.poor(after)) return emptyList()
        val role = imageRole() ?: return emptyList()
        val shot = looks.parseShot(roleModel(role), after) ?: return emptyList()
        for (attempt in 1..PARSES) {
            visionCounts = visionCounts.copy(asked = visionCounts.asked + 1)
            val request = VisionParses.request(shot.image, roleModel(role).reasonsUnasked)
            val response = aside(request, "parse", role)
            ports.requests.recorded(RequestRecord.Parse(replies + 1, role, roleModel(role).id, request), response?.response)
            if (response == null) {
                visionCounts = visionCounts.copy(failed = visionCounts.failed + 1)
                return emptyList()
            }
            val parsed = VisionParses.elements(response.response, shot.area)
            // Without OCR on the phone nothing can check or repair the parse, which is then shown as it came.
            val ocr = shot.ocr
            if (parsed != null && (ocr == null || OcrRepair.agrees(parsed, ocr))) {
                val lines = VisionLines.of(ocr?.let { OcrRepair.repair(parsed, it) } ?: parsed, after)
                if (lines.isNotEmpty()) visionCounts = visionCounts.copy(shown = visionCounts.shown + 1)
                log(TaskLog.Kind.ACTION, "parse: ${parsed.size} elements, ${ocr?.size ?: "no"} OCR lines, ${lines.size} shown")
                return lines
            }
            val last = attempt == PARSES || !VisionParses.worthAsking(response.response)
            if (parsed == null) {
                visionCounts = visionCounts.copy(malformed = visionCounts.malformed + 1)
                log(TaskLog.Kind.ACTION, "parse: the reply was no list of elements")
            } else if (last) {
                visionCounts = visionCounts.copy(disagreed = visionCounts.disagreed + 1)
                log(TaskLog.Kind.ACTION, "parse: dropped, it disagreed with OCR")
            }
            if (last) break
        }
        return emptyList()
    }

    /**
     * One step of `repeat`'s loop on the screen (plan 9B, Task 15), as the model's own call of [call] runs, which acts only on a
     * screen that [still] accepts (A79: the control still belongs to the loop's chosen row, and its delete's scope is that row).
     */
    suspend fun screenStep(call: AgentCall, still: ((ScreenSnapshot) -> Boolean)? = null): Done = screenSteps.element(call, still)

    /** Counts one of `repeat`'s actions as a step of its own (plan 9B, Task 15), so that a loop never runs past the steps. */
    fun loopStep() {
        replies++
    }

    // The steps that a done item of the checklist may name (design 7.2 of sub-project 7): the steps that did their work on
    // the screen without failing, the steps whose result Kestrel read, and the steps that the owner did.
    private fun doneSteps(): Set<Int> = workSteps + resultSteps + ownerSteps

    /** Whether the round's limits are reached at [step] (plan 9B, Task 15: each of a loop's actions is a step). */
    fun nextStepReachesLimit(): Boolean = limits.reached(taskSteps + 1) != null

    /** A result that the completion audit reads beside the data tools' (plan 9B, Task 15: a loop's record). */
    fun auditNote(tool: String, text: String) = audits.data(replies, tool, text)

    // The role whose model reads pictures: the lightweight one when it takes images, else the versatile one when it does
    // (plan 9B, fix round 2: the owner's lightweight model may take none).
    private fun imageRole(): ModelRole? = when {
        ports.model.model.lightweight.takesImages -> ModelRole.LIGHTWEIGHT
        ports.model.model.versatile.takesImages -> ModelRole.VERSATILE
        else -> null
    }

    private fun roleModel(role: ModelRole): RoleModel = if (role == ModelRole.LIGHTWEIGHT) ports.model.model.lightweight else ports.model.model.versatile

    /** A screenshot of the newest screen for the audit, only where Kestrel may take one without asking (spec 11.6). */
    suspend fun auditImage(): Part.Image? = if (ownerKeepsPhone) null else looks.approvedShot(ports.model.model.lightweight)

    // [priced] came from the model that the task uses now, which a switch changes only before the next call.
    private suspend fun account(priced: PricedResponse) {
        val tokens = priced.response.usage
        usage.add(ModelUsage(escalation.current.id, priced.cost.credits, tokens.input, tokens.output, tokens.cacheRead, tokens.cacheWrite))
        // The model's fields by ModelOutput's one rule, whose vault gives a value its one placeholder (spec 22.2.2).
        val parts = priced.response.message.parts.joinToString("; ") { part ->
            when (part) {
                is AssistantPart.ToolCall -> "${part.name} ${ModelOutput.arguments(part, redactor)}"
                is AssistantPart.Text -> "text ${ModelOutput.text(part.text, redactor)}"
                is AssistantPart.Reasoning -> "reasoning"
            }
        }
        log(
            TaskLog.Kind.REPLY,
            "$parts; in=${tokens.input} out=${tokens.output} cacheRead=${tokens.cacheRead} cacheWrite=${tokens.cacheWrite} credits=${priced.cost.credits}",
        )
        events.responseReceived(priced, ModelOutput.of(priced.response, redactor))
    }

    // At a round's first limit the owner is asked "Continue?" (design 7.4 of sub-project 7): yes gives the same again, no
    // stops the goal, and no answer pauses it. The question is built by code, never by the model.
    private suspend fun checkLimits() {
        val limit = limits.reached(taskSteps) ?: return
        // Spec 11.7: a task that its last step finished gets one reply to say so before the owner is asked.
        if (limit == Limit.REPLIES && task.closes && !closed) {
            closed = true
            closing = true
            return
        }
        val question = LimitQuestion.text(limit, taskSteps, limits.workMillis, limits.credits, checklists.checklist, ledger.lines.map(vault::spoken), acted)
        // The third interruption in a row counts as no answer, which keeps a goal open.
        when (talk.ask(question, AnswerKind.LIMIT)) {
            Answer.Yes -> {
                limits.nextRound(taskSteps)
                closed = false
                tellStepsLeft(TaskText.NEXT_ROUND)
            }
            Answer.Silence -> throw Ended(EndReason.PAUSED_AT_LIMIT, RunCourse.OUTSIDE)
            else -> throw Ended(EndReason.STOPPED_AT_LIMIT, RunCourse.OUTSIDE)
        }
    }

    private suspend fun handle(escalate: Escalate) {
        when (escalate) {
            Escalate.NOTHING -> Unit
            Escalate.SWITCHED -> log(TaskLog.Kind.ACTION, TaskLogLines.SWITCHED)
            Escalate.ASK_STUCK -> if (talk.yes(Limits.STUCK_QUESTION)) escalation.keepTrying(progress) else throw Ended(EndReason.STUCK, RunCourse.AGENT_FAILED)
            Escalate.END_INVALID -> throw Ended(EndReason.INVALID_CALLS, RunCourse.OUTSIDE)
            Escalate.END_STUCK -> throw Ended(EndReason.STUCK, RunCourse.AGENT_FAILED, detail = ports.model.model.versatile.unusable)
        }
    }

    // --- The screen ---

    suspend fun fresh(): ScreenSnapshot = ports.screen.snapshot() ?: throw Ended(EndReason.NO_SCREEN, RunCourse.OUTSIDE)

    /** [text] from the screen as the model reads it in a result: redacted, cut to a label's length and quoted (D8, D13). */
    fun quoted(text: String): String = quoting.untrusted(text, ScreenText.LABEL_LIMIT) { redactor.redact(it) }

    /** The front app's launcher label, which the observation and the safety check name (D8, D13). */
    suspend fun label(packageName: String?): String? = packageName?.let { ports.apps.label(it) }

    /** The model that the task uses now (D7), whose `takesImages` decides `look_closer`'s screenshot (D20). */
    val currentModel: RoleModel get() = escalation.current

    /** The package of the app in front of the newest snapshot, the screen that the model sees for its next step. */
    fun frontApp(): String? = ScreenTree.frontWindow(snapshot)?.packageName

    /** The observation of [after], which becomes the newest (D8), with the [formatting] that Kestrel read of that screen. */
    suspend fun observe(
        after: ScreenSnapshot,
        last: String?,
        targetKey: String?,
        ocr: List<OcrLine> = emptyList(),
        maskedOcr: List<OcrLine> = emptyList(),
        ocrCopies: List<OcrLine> = emptyList(),
        formatting: ListFormatting? = null,
    ): Observation {
        val checked = frontCheck.checked(after)
        val front = ScreenTree.frontWindow(checked)?.packageName
        val previous = if (::observation.isInitialized) observation else null
        val built = builder.build(ObservationInput(replies + 1, checked, label(front), last, previous, targetKey, ocr, maskedOcr, ocrCopies))
        val next = formatting?.takeIf { it.of(checked) }?.let { built.withNotes(it.notes(built.table, ::quoted)) } ?: built
        snapshot = checked
        observation = next
        front?.let { audits.read(label(it) ?: it, replies, next.text, next.fingerprint) }
        resumePending = false
        takePhone()
        return next
    }

    // A tap's readout of digits in Kestrel's words (plan 9B, A78), on the screen that [observed] shows, only from texts that
    // the redaction passes of the screens before and after the tap read and left unchanged (A79), each quoted as screen text.
    private suspend fun readoutLine(tap: DigitReadout.Tap, observed: Observation): String? {
        val change = DigitReadout.of(tap.before, snapshot, tap.key) ?: return null
        if (!change.shownIn(table(tap.before, emptyList(), emptyList(), emptyList()).plainKeys, observed.table.plainKeys)) return null
        fun shown(digits: String) = if (digits.isEmpty()) "no digits" else quoting.quote(redactor.redact(digits), StepResult.LABEL_CUT)
        val key = change.digit?.let { " with the key ${quoting.quote(it.toString(), 1)}" }.orEmpty()
        val wrong = if (change.follows) "" else ", which is not ${shown(change.was)} followed by that key"
        return "Readout: its digits went from ${shown(change.was)} to ${shown(change.now)}$key$wrong."
    }

    /**
     * The table of an observation of [snapshot] that the model never sees, for `look_closer`'s masks (D20): with the [ocr]
     * lines that it shows, the [maskedOcr] lines that only the masks cover, and the [ocrCopies] that OCR read twice.
     */
    suspend fun table(snapshot: ScreenSnapshot, ocr: List<OcrLine>, maskedOcr: List<OcrLine>, ocrCopies: List<OcrLine>): ObservationTable {
        val front = ScreenTree.frontWindow(snapshot)?.packageName
        return builder.build(ObservationInput(replies + 1, snapshot, label(front), ocr = ocr, maskedOcr = maskedOcr, ocrCopies = ocrCopies)).table
    }

    /** After a resume (D2): the agent observes the screen again before it acts, because the owner may have changed it. */
    private suspend fun resumed() {
        // The screen after the pause is new, so an app that stopped before it is no news.
        frontCheck.takeAppStopped()
        val next = observe(fresh(), last = null, targetKey = null)
        progress.saw(next.fingerprint)
        conversation.addObservation(replies, Redacted.kestrel(RESUMED), next)
        // Spec 22.5.3: an app that is first in front after the pause gets its guidance with the new screen, in a message
        // that every later request holds.
        val arrival = guidance.afterStep(frontApp(), null)
        arrival?.let { conversation.addGuidance(replies, it.text) }
        pendingPrompt = RESUMED + "\n" + next.text
        events.messageSent(MessageKind.RESUMED, replies, pendingPrompt)
        arrival?.let {
            pendingPrompt += "\n" + it.text.text
            arrived(it, step = null)
        }
    }

    /** The step of a call that a pause met: nothing ran, and the model sees the screen again. */
    suspend fun paused(tool: String, target: TableEntry? = null): Done = Done(
        tool, result = ScreenSteps.PAUSED, summary = "Step $replies: the task was paused; nothing was done.", last = "paused; nothing was done", target = target,
        after = fresh(), progress = false, executed = false,
    )

    // --- The owner ---

    /** Says [text] about how the task stands, which its record says in another form. */
    suspend fun status(text: String) = untraced.say(text)

    /**
     * The pause gate before a model call, an action or a question (D2); true when the task was paused and resumed, or the
     * goal's screen turn waited for an instant command at its end ([waitForOwner]). Such a resume, which no observation has
     * shown yet, makes the next turn observe the screen again before its model call.
     */
    suspend fun gate(): Boolean {
        val turns = turnsWaited
        val paused = waitForOwner { ports.owner.gate() } == Gate.RESUMED
        if (paused) hadPhone()
        return paused || turnsWaited > turns
    }

    /**
     * Every wait for the owner in which he may use the phone (D2, D12 and D15; design 6.5 of sub-project 7): the pause
     * gate, a hand-over and a permission request. Its time does not count as work. The owner may start an instant command
     * while it lasts, and an instant command can start at no other time while a goal's round runs, so when the wait ends
     * the run takes the goal's screen turn before anything touches the screen again: before an action, an app that opens
     * again after a hand-over, and the observation's Back on a crashed app. A turn that waited counts as a resume, so the
     * run looks at the screen afresh.
     */
    suspend fun <T> waitForOwner(wait: suspend () -> T): T {
        ports.goal.releaseScreen()
        val result = limits.waiting { wait() }
        if (limits.waiting { ports.goal.takeScreen() }) {
            turnsWaited++
            hadPhone()
        }
        return result
    }

    /**
     * The owner had his phone, in a pause, an instant command, a hand-over or a wait for a time, so nothing from before it counts any more
     * (spec 11.7): the newest observation is old, and the next turn observes the screen first; no yes of his covers a later
     * action; and an e-mail's Cc and Bcc are opened again before a question. An open share flow stays, because it only makes
     * the safety check ask.
     */
    fun hadPhone() {
        talk.countAgain()
        resumePending = true
        sends.forgetConfirmedFlow()
        expanded.clear()
        forgetScreenEvidence()
    }

    /** Keep what was done, but neither a citation nor the audit may prove the current state from an old screen. */
    fun forgetScreenEvidence() {
        audits.forgetScreenEvidence(screenResults)
        screenResults.clear()
        actedResult = null
        lastChecked.clear()
        lastSlider.clear()
    }

    /**
     * Whether the owner still has his phone since a wait ended (spec 11.7): his words ended it, or it was for a notification.
     * The newest observation is the old one then, no turn observes his app, his touches interrupt nothing, and
     * [WaitSteps.takenBack] brings the task's app back once a step needs the screen.
     */
    var ownerKeepsPhone = false

    /** The task has the screen again, if the owner still had his phone. */
    suspend fun takePhone() {
        if (!ownerKeepsPhone) return
        ownerKeepsPhone = false
        ports.owner.takePhone()
    }

    // How many of the goal's screen turns waited for an instant command, so that a gate can tell whether its own did.
    private var turnsWaited = 0

    // A resume that a gate inside a step saw (in `say`, `ask_user` or a yes/no question), until an observation shows it.
    private var resumePending = false

    /**
     * Asks [confirmation] (D14); the time waiting for the owner does not count as work. The question is open while it
     * shows, so that a run that ends meanwhile closes it as cancelled (spec 22.2.2).
     */
    suspend fun confirm(confirmation: Confirmation, rule: SafetyRule): ConfirmEnd {
        steering.check()
        events.asking(confirmation.category, confirmation.question, rule)
        val end = limits.waiting { ports.owner.confirm(confirmation) }
        events.decided(confirmation.category, DecisionKind.CONFIRM, confirmation.question, DecisionAnswer.of(end), rule)
        log(TaskLog.Kind.SAFETY, TaskLogLines.question(redactor.redact(confirmation.question), end))
        if (end == ConfirmEnd.NO || end == ConfirmEnd.TIMEOUT) {
            declined = true
            throw Ended(EndReason.DECLINED, RunCourse.OUTSIDE)
        }
        return end
    }

    /**
     * A hand-over (D15): the owner does the step and says "Kestrel, continue", or it ends the task. Its [category] is the
     * safety check's, when the check decided it, and [rule] the rule that handed it over.
     */
    suspend fun handOver(handOver: HandOver, tool: String, category: Category?, rule: SafetyRule): Done {
        handOverStep(handOver, category, rule)
        return Done(tool, result = StepResult.OWNER_DID_IT, summary = "Step $replies: $OWNER_DID_IT.", last = OWNER_DID_IT, after = fresh(), progress = true)
    }

    /** A hand-over inside a step, which the transcript shows as [handOver] of the step itself does. */
    suspend fun handOverStep(handOver: HandOver, category: Category?, rule: SafetyRule) {
        events.decided(category, DecisionKind.HAND_OVER, handOver.text, null, rule)
        handOverOnly(handOver, proposed = true)
    }

    /** A hand-over without a step of its own, such as a Play services screen in front (D15, D16) or the page of an access (D12). */
    suspend fun handOverOnly(handOver: HandOver, proposed: Boolean = false) {
        gate()
        if (proposed) steering.check()
        val end = waitForOwner {
            trace.said(handOver.text)
            if (proposed && !steering.clear()) null else ports.owner.handOver(handOver)
        } ?: throw SteeringGate.Withdrawn()
        hadPhone()
        when (end) {
            HandOverEnd.CONTINUED -> Unit
            HandOverEnd.DONE_BY_ITSELF -> if (handOver.kind == HandOverKind.CALL) {
                // D15 names the person, by the title of the screen that the owner called from.
                throw Ended(EndReason.FINISHED, RunCourse.OUTSIDE, summary = observation.title?.let { spoken("You placed the call to $it.") } ?: CALL_PLACED)
            }
            HandOverEnd.CANCELLED -> throw Ended(EndReason.CANCELLED, RunCourse.OUTSIDE)
            HandOverEnd.EXPIRED -> throw Ended(EndReason.HAND_OVER_EXPIRED, RunCourse.OUTSIDE)
        }
    }

    /** The safety check of one proposal (D13), logged with the decision before test mode and the final one (D25, D27). */
    suspend fun assess(proposal: Proposal, screen: ScreenSnapshot, operation: String? = null): Assessment =
        assessment(proposal, screen, operation).also { noted(proposal, it) }

    suspend fun assessment(proposal: Proposal, screen: ScreenSnapshot, operation: String? = null): Assessment {
        val normal = SafetyCheck.assess(proposal, screen, safety, settings.safety, settings.environment)
        val policy = ports.clockPolicy ?: return normal
        if (policy.allowsScreenAction(proposal, screen, clocks())) return normal
        if (operation != null && policy.moving(operation)) return normal
        val denied = Decision.Block("This evaluation cannot change the clock through a screen action.")
        return normal.copy(beforeTestMode = denied, decision = denied, rule = SafetyRule.ALLOWANCE, beforeTestModeRule = null)
    }

    /**
     * Runs [action], which the safety check cleared as [proposal] on [screen]. An action that reaches the clock only because
     * an evaluation's operation [operation] is moving ([assessment]) runs through the clock policy's own decision at the
     * press ([EvaluationClockPolicy.press]), so that a revocation or the grant's end while the action waits cannot let it
     * change the clock (the review of plan 9C's round 5).
     */
    suspend fun act(proposal: Proposal, screen: ScreenSnapshot, operation: String?, action: ScreenAction): ActionOutcome = acting(changes = proposal.kind != ActionKind.SCROLL) {
        val policy = ports.clockPolicy
        val clockGate = if (policy == null || operation == null || policy.allowsScreenAction(proposal, screen, clocks())) {
            null
        } else {
            ActionGate { act -> policy.press(operation, act) }
        }
        steering.dispatch(ports.screen, action, clockGate)
    }

    // Count each dispatch, not just the first: a later veto can stop the rest of a step but cannot undo its earlier work.
    private var changes = 0
    private val acted: Boolean get() = changes > 0

    /**
     * Runs [act], an action that can change something when [changes], and keeps that the run [acted], for its report and its
     * goal's record. A stop can cancel the wait for the app's reaction to an action that Android already has, so the action
     * counts from its start until its outcome says that Android did not take it.
     */
    suspend fun acting(changes: Boolean, act: suspend () -> ActionOutcome): ActionOutcome =
        if (changes) changing(null, ActionOutcome::done, act) else act()

    /**
     * Runs [change] (spec 14.5): the run [acted] from its start,
     * because a stop can cut the wait for its answer, and once [made] says that it was made, the ledger has its [line].
     */
    suspend fun <T> changing(line: String?, made: (T) -> Boolean, change: suspend () -> T): T {
        steering.check()
        changes++
        val result = try {
            change()
        } catch (withdrawn: SteeringGate.Withdrawn) {
            changes--
            throw withdrawn
        }
        if (made(result)) {
            line?.let(ledger::add)
            if (changes == 1) trace.changed()
        } else {
            changes--
        }
        return result
    }

    /** The command reads its [memory] so from now on, after its own change of it (spec 22.5.2), also what of it enters later. */
    fun memoryChanged(memory: List<MemoryFile>) {
        this.memory.changed(memory)
        guidance.changed(MemoryGuidance.files(memory))
    }

    // The clock apps: every registered one and the one that the alarm intent resolves to.
    private suspend fun clocks(): Set<String> = ClockApps.packages + listOfNotNull(ports.screen.resolve(IntentSpec("android.intent.action.SET_ALARM")))

    /** The safety check's assessment of [proposal] on [screen], the one that its decision and question use, unlogged. */
    fun rating(proposal: Proposal, screen: ScreenSnapshot): Assessment =
        SafetyCheck.assess(proposal, screen, safety, settings.safety, settings.environment)

    // The safety check's [assessment] of [proposal] in the activity log and the count of test mode (D25, D27).
    private suspend fun noted(proposal: Proposal, assessment: Assessment) {
        val before = assessment.beforeTestMode
        if (before == Decision.Run && assessment.category in WATCHED) beforeTestMode++
        log(
            TaskLog.Kind.SAFETY,
            TaskLogLines.decision(proposal.tool, assessment.category.wire, assessment.sources.sorted(), kind(before), kind(assessment.decision)),
        )
    }

    // The Cc and Bcc expanders that the task tapped, each only once (D14).
    private val expanded = mutableSetOf<String>()

    /** The safety check and its question or hand-over; a confirmation that the owner declines ends the task (D13, D14). */
    suspend fun decide(proposal: Proposal, screen: ScreenSnapshot, tool: String, target: TableEntry?): Clearance {
        val assessment = assessment(proposal, screen)
        // Spec 22.5.3: the gate keys on the category that the check rates, whatever the model declared, so the owner's
        // instructions for sending, calling or deleting come before the decision; a held call is decided on its next call.
        TaskScope.ofCategory(assessment.category)?.let(::held)?.let { return Clearance.Stop(Done(tool, held = it, executed = false)) }
        noted(proposal, assessment)
        path.decided(assessment.decision)
        // Plan 9B, A79: a loop's delete removes its own row only; a bulk or an indeterminate delete is refused in every mode.
        repeats.refusal(assessment)?.let { return Clearance.Stop(Done(tool, Outcome.Refused(it, rule = null), target, after = screen)) }
        return when (val decision = assessment.decision) {
            Decision.Run -> {
                events.decided(assessment.category, DecisionKind.RUN, null, null, assessment.rule)
                Clearance.Go(assessment.category, null)
            }
            is Decision.Block -> {
                // Plan 8F's amendment of 2026-12-04 (spec 22.9.3): a block by test mode keeps the decision that it changed.
                val before = assessment.beforeTestModeRule?.let { BeforeTestMode(DecisionKind.of(assessment.beforeTestMode), it) }
                events.decided(assessment.category, DecisionKind.BLOCK, decision.reason, null, assessment.rule, before)
                Clearance.Stop(blocked(assessment, decision.reason, tool, target, screen))
            }
            is Decision.HandOver -> Clearance.Stop(handOver(decision.handOver, tool, assessment.category, assessment.rule))
            is Decision.Confirm -> {
                if (decision.confirmation.category == Category.SENDING && expandCopies(screen)) return Clearance.Again
                // Only a share's own taps that send to chats can be covered: a press that sends and names its recipients.
                val shareTap = safety.shareFlow?.takeIf {
                    proposal.kind in PRESSING && decision.confirmation.category == Category.SENDING && decision.confirmation.recipients.isNotEmpty()
                }
                if (shareTap != null && sends.covers(shareTap, decision.confirmation)) {
                    events.decided(assessment.category, DecisionKind.CONFIRM, decision.confirmation.question, DecisionAnswer.COVERED, assessment.rule)
                    return Clearance.Go(assessment.category, decision.confirmation, covered = true)
                }
                // Plan 9B, Task 15: a loop's deletes are confirmed once, by a question that says that it repeats.
                if (repeats.covers(decision.confirmation)) {
                    events.decided(assessment.category, DecisionKind.CONFIRM, decision.confirmation.question, DecisionAnswer.COVERED, assessment.rule)
                    return Clearance.Go(assessment.category, decision.confirmation, covered = true)
                }
                if (gate()) return Clearance.Again
                if (confirm(repeats.question(decision.confirmation, screen), assessment.rule) != ConfirmEnd.YES) {
                    steering.check()
                    if (!talk.interrupted()) return Clearance.Again
                    declined = true
                    throw Ended(EndReason.DECLINED, RunCourse.OUTSIDE)
                }
                talk.countAgain()
                confirmed++
                sends.confirmed(shareTap, decision.confirmation)
                repeats.confirmed(decision.confirmation)
                Clearance.Go(assessment.category, decision.confirmation)
            }
        }
    }

    // D14: an e-mail's collapsed Cc and Bcc are opened once before its question, so that the question is built on the
    // screen that names every recipient. The tap passes the safety check as a tap that only reads.
    private suspend fun expandCopies(screen: ScreenSnapshot): Boolean {
        val tap = EmailCopies.expand(screen)?.takeIf { it.key !in expanded } ?: return false
        expanded += tap.key
        val proposal = Proposal(Tools.TAP, ActionKind.TAP, Category.READING, targetKey = tap.key, frontAppLabel = observation.appLabel)
        if (assess(proposal, screen).decision != Decision.Run) return false
        val outcome = ports.screen.act(tap)
        log(TaskLog.Kind.ACTION, "tap: opened Cc and Bcc before the question (${if (outcome.done) "done" else "failed"})")
        return outcome.done
    }

    /** A blocked action: test mode's block ends the task (D18); any other block is the model's to read. */
    fun blocked(assessment: Assessment, reason: String, tool: String, target: TableEntry?, after: ScreenSnapshot): Done {
        if (assessment.beforeTestMode !is Decision.Block) throw Ended(EndReason.TEST_MODE, RunCourse.OUTSIDE, detail = reason)
        return Done(tool, Outcome.Refused(reason, assessment.rule, assessment.refusedApp), target, after = after)
    }

    // --- Finishing ---

    private suspend fun finish(call: AgentCall.Finish, ride: ChecklistSteps.RideCheck?): Done {
        answer = call.answer?.let(::spoken)
        val telling = call.answer?.let { ToldAnswer.of(call.summary, it, said) } ?: call.summary
        // Whole, because the tool's limits bound both texts, and a cut would take the answer.
        val told = spokenWhole(telling)
        checklists.finishRefusal(ride)?.let {
            val line = "finish failed: $it."
            return Done(call.tool, result = line, summary = "Step $replies: $line", last = line, repair = CallFault(CallRule.FINISH_OPEN_ITEMS))
        }
        // A lock or a call while the model answered: the check cannot run on the screen that the model saw (D21).
        // Evidence that is only steps needs no screen, and while the owner has his phone none is read (spec 11.7).
        if (gate() && !ownerKeepsPhone) throw Ended(EndReason.UNVERIFIED, RunCourse.OUTSIDE, summary = told, claim = Claim.COMPLETE)
        // Kestrel's own screen in front is waited for as before every observation; when it stays, the task ends as
        // interrupted (design 10.2 of sub-project 7).
        val fresh = if (ownerKeepsPhone) snapshot else frontCheck.pastKestrel(ports.screen.snapshot()) { ports.screen.snapshot() }
        val front = fresh?.let { ScreenTree.frontWindow(it)?.packageName }
        if (fresh == null || settings.agentFree.isAgentFree(front) || PlayServices.handsOver(fresh)) {
            throw Ended(EndReason.UNVERIFIED, RunCourse.OUTSIDE, summary = told, claim = Claim.COMPLETE)
        }
        // The newest observation may still be the result of the step that acted last, whose messages can go away on their own.
        val resultOf = actedResult?.takeIf { it.observation === observation }?.step
        val verdict = CompletionCheck.check(
            call, observation.table, fresh, label(front), resultSteps + ownerSteps, actedSteps, sends.confirmed, lastChecked, lastSlider, safety::hide,
            recorded = task.recordedSteps, command = task.command, resultOf = resultOf,
        )
        when (verdict) {
            Verdict.Passed -> Unit
            Verdict.Unverifiable -> throw Ended(EndReason.UNVERIFIED, RunCourse.AGENT_FAILED, summary = told, claim = Claim.COMPLETE)
            is Verdict.Missing -> return finishFailed(call, verdict.what, CallFault(verdict.rule, step = verdict.step), after = fresh)
        }
        // Plan 9B, Task 11: the host's check passed; the audit judges whether the evidence shows what the owner asked for.
        audits.check(call, telling, told)?.let { return it }
        dataSteps.timers.checkRunning()
        ride?.let { checklists.keep(it) }
        // Spec 22.5.7 and 22.8.1: the verified task's memory entries of the owner's own words and its routes go to the
        // context's learning, which returns the suggestions that they made, memory entries first (plan 8H, "Changes to the
        // design" 16); a command that typed a vault value, in this round or an earlier one of its goal, learns nothing
        // (review round 2); a finish without an admitted entry or route asks nothing of the learning.
        if (learnsFromGoal()) {
            val entries = MemoryProposals.admitted(call.memory, commandWords, hisContacts)
            val remembered = if (entries.isEmpty()) emptyList() else recalled(emptyList()) { ports.guidance.learning.proposeMemory(entries) }
            val routes = memory.admitted(call.notes)
            val automatic = this.routes
            val routed = when {
                routes.isEmpty() -> emptyList()
                automatic == null -> recalled(emptyList()) { ports.guidance.learning.proposeRoutes(routes) }
                else -> {
                    recalled(Unit) { automatic.accepted(routes) }
                    emptyList()
                }
            }
            suggestions = remembered + routed
        }
        val signature = call.signature
        val recording = recording(signature)
        finished = recording
        // Spec 22.8.1 and section 11.9 (plan 8H, "Changes to the design" 15): a task kind's verified run, counted in the
        // command's context (plan 8F) at least twice, offers to save it as a skill, after its other suggestions; the offer is
        // fixed words, so no model is called for it. A store that cannot count makes no offer, and a goal without a
        // recording counts nothing.
        if (recording != null && signature != null && recalled(0) { ports.guidance.routineWrites.countSignature(signature) } >= OFFER_AT) {
            recalled(null) { ports.guidance.learning.offerSkill(signature, recording, ports.goal.conversation) }?.let { suggestions = suggestions + it }
        }
        throw Ended(EndReason.FINISHED, RunCourse.VERIFIED, summary = told, claim = Claim.COMPLETE)
    }

    // A finish that the run refuses is an invalid call with [fault], whose result says what is missing; [after] is the
    // screen that the check read, if it read one.
    private fun finishFailed(call: AgentCall.Finish, reason: String, fault: CallFault, after: ScreenSnapshot?): Done {
        val what = "finish failed: $reason"
        return Done(call.tool, result = "$what.", summary = "Step $replies: $what.", last = what, after = after, fault = fault)
    }

    /**
     * Whether this round may learn from its goal (spec 22.5.7; design D23 of sub-project 5; plans 8E and 8F): never after a
     * vault value was typed, in this round or in an earlier round of the goal ([GoalPort.secretTyped]), also one before a
     * restart of Kestrel's process. It gives its routes to the learning, and keeps its recording for "save that as" and the
     * skill offer, only then.
     */
    private fun learnsFromGoal(): Boolean = !typedSecret && !ports.goal.secretTyped

    /** The owner said [text] in this command, an answer or steering, whose words a memory proposal may use (spec 22.8.1). */
    fun heard(text: String) {
        commandWords += Normalizer.words(text)
    }

    /** `find_contact` returned [names] for [query]: names of his own when each word of [query] is his (spec 22.8.1). */
    fun found(query: String, names: List<String>) {
        val words = Normalizer.words(query)
        if (words.isNotEmpty() && commandWords.containsAll(words)) hisContacts += names
    }

    /**
     * The task's steps for "Kestrel, save that as <name>" and the skill offer, or null when its goal typed a vault value
     * ([learnsFromGoal]), used a web tool ([GoalPort.webUsed]), watched a page ([GoalPort.screenWaitUsed]) or did nothing (D23; note 8 of plan 8F). What the web
     * said is in the steps after it, such as an alarm at today's sunrise, and a replay would take it for right on any day. The
     * same holds for the data tools that read ([RoutineRequest.UNREPEATABLE]), and a goal that pressed
     * a switch without a state that Kestrel could read could not be repeated.
     */
    private fun recording(signature: String?): Recording? =
        if (!learnsFromGoal() || ports.goal.webUsed || ports.goal.screenWaitUsed || recorded.isEmpty() || switchUnclear || recorded.any { it.tool in RoutineRequest.UNREPEATABLE }) {
            null
        } else {
            Recording(request.text, recorded.toList(), signature)
        }

    /** Model text that Kestrel speaks (D24): placeholders as their kind's words, at most 600 characters. */
    fun spoken(text: String): String = vault.spoken(text).let { if (it.length > SPOKEN_LIMIT) it.take(SPOKEN_LIMIT - 1) + "…" else it }

    /**
     * Model text that Kestrel asks as a question that authorizes a write of the owner's memory (D44; plan 8E), or tells as the end of a task: placeholders as
     * their kind's words, as [spoken] has them, and never shortened, because the owner's yes authorizes exactly what he
     * heard or read; the writer bounds it by its entries' limit.
     */
    fun spokenWhole(text: String): String = vault.spoken(text)

    // --- The ledger and the report ---

    private suspend fun ledger(done: Done, outcome: Outcome?) {
        // The ledger is what Kestrel tells the owner and what the record keeps, so a label that the observation marked loses
        // its marks here (design D13 of sub-project 6).
        val label = done.target?.shownLabel?.let(quoting::unmarked)
        val line = when {
            done.tool == Tools.OPEN_APP && outcome !is Outcome.Failed && outcome !is Outcome.Refused && done.detail != null -> "opened ${done.detail}"
            done.tool == Tools.OPEN_URL && done.after != null && outcome !is Outcome.Failed && outcome !is Outcome.Refused -> "opened a web page"
            done.tool == Tools.OPEN_SETTINGS && done.after != null && outcome !is Outcome.Failed -> "opened the settings page ${done.detail.orEmpty()}".trim()
            outcome == Outcome.TargetChanged && done.target?.checkable == true -> {
                val checked = done.target.key?.let { snapshot.element(it)?.checked }
                checked?.let { now ->
                    done.target.key?.let { lastChecked[it] = now }
                    "turned ${if (now) "on" else "off"} $label"
                }
            }
            outcome == Outcome.TargetChanged && done.tool == Tools.TYPE_TEXT -> "typed into $label${label(done.target?.packageName)?.let { " in $it" }.orEmpty()}"
            outcome is Outcome.SliderAt -> outcome.percent?.let { "set $label to $it %" }
            // A screen without a title has no name for the owner's ears, so it is no line.
            outcome is Outcome.AnotherScreen && done.tool == Tools.TAP -> outcome.title?.let { "opened ${ScreenText.quote(it, 40)}" }
            else -> dataSteps.ledgerLine(done)
        }
        line?.let(ledger::add)
    }

    private fun report(
        reason: EndReason,
        detail: String?,
        error: ProviderError?,
        summary: String?,
        interruption: Interruption?,
        course: RunCourse,
        claim: Claim = Claim.NONE,
        failure: ErrorTrace? = null,
    ): TaskReport = TaskReport(
        end = reason,
        interruption = interruption,
        detail = detail?.let(vault::spoken),
        summary = if (declined) null else summary,
        error = error,
        ledger = (ledger.lines + sends.pendingLines).map(vault::spoken),
        acted = acted,
        sends = sends.lines,
        recipients = sends.recipients,
        steps = taskSteps,
        workMillis = limits.workMillis,
        usage = usage.models,
        confirmed = confirmed,
        unconfirmed = unconfirmed,
        beforeTestMode = beforeTestMode,
        shareItems = sends.shareItems,
        modelId = ports.model.model.lightweight.id,
        recording = finished.takeIf { reason == EndReason.FINISHED },
        suggestions = suggestions.takeIf { reason == EndReason.FINISHED }.orEmpty(),
        checklist = checklists.checklist,
        path = path.notes,
        context = contextCounts(),
        modelSwitch = escalation.transition,
        memory = if (::conversation.isInitialized) conversation.memory else MemoryCounts(),
        claim = claim,
        said = said.toList(),
        answer = answer.takeIf { claim == Claim.COMPLETE && !declined },
        failure = failure,
        audit = audits.outcome,
        vision = visionCounts,
        formatting = formatting,
    ).also { ending = it to course }

    /** Writes [text] to the activity log; a failure of the log never ends the task. */
    suspend fun log(kind: TaskLog.Kind, text: String) {
        try {
            ports.log.write(kind, text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The log is advisory for the task; its own store reports its failure.
        }
    }

    /** Writes to memory, which is only advice (D22): a failure of its store is logged by class and never ends the task. */
    suspend fun remembering(write: suspend () -> Unit) {
        recalled(Unit, write)
    }

    /**
     * Reads or writes the memory's store through a port, which is only advice (D22): a failure is logged by class, and the
     * task goes on with [fallback].
     */
    suspend fun <T> recalled(fallback: T, read: suspend () -> T): T = advisory("memory", fallback, read)

    /**
     * Reads a port whose answer is only advice for the run (memory, the owner's instructions, the launcher's apps): a
     * failure is logged by its class under [label], and the task goes on with [fallback]; a cancellation goes on.
     */
    suspend fun <T> advisory(label: String, fallback: T, read: suspend () -> T): T =
        try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TaskLog.Kind.ERROR, "$label: ${e.javaClass.name}")
            fallback
        }

    /** The run's end in its transcript (plan 8A), which [Agent] records on every path, before it logs the end. */
    suspend fun recordEnd(report: TaskReport) = events.ended(report)

    suspend fun logEnd(report: TaskReport) {
        log(TaskLog.Kind.END, TaskLogLines.end(report, redactor::redact))
    }

    fun close() {
        vault.clear()
        ports.data.forgetTask()
    }

    private fun kind(decision: Decision): String = when (decision) {
        Decision.Run -> "Run"
        is Decision.Confirm -> "Confirm"
        is Decision.HandOver -> TaskLogLines.handOver(decision.handOver.kind)
        is Decision.Block -> "Block"
    }

    override fun toString(): String = "TaskRun(replies=$replies)"

    companion object {
        private const val PARTLY_DONE = "New input stopped the rest of this step. An earlier action already ran. Check the result before trying again."
        const val WITHDRAWN = "Not run: new input arrived. Decide again from the current screen and the owner's latest instructions."
        const val SPOKEN_LIMIT = 600
        const val TEST_MODE_BLOCK = "Test mode: Kestrel only sends to your own chats."
        const val RESUMED = "The task was paused and has resumed; this is the screen now. Check it before you act."
        const val APP_STOPPED = "The app stopped; Kestrel went back."
        const val OWNER_DID_IT = "the owner did this step by hand"
        const val ROUTINE_TOOL_OFF = "Your saved routine needs a tool that you turned off in Kestrel's settings, so I'll do it step by step."
        const val CALL_PLACED = "You placed the call."
        private val PRESSING = setOf(ActionKind.TAP, ActionKind.LONG_PRESS, ActionKind.TAP_AT)
        private const val OFFER_AT = 2

        // How long a request beside the steps may take: the audit's counts as unavailable after it (plan 9B, Tasks 10 and 11).
        private const val ASIDE_MILLIS = 90_000L

        // A vision parse that disagrees with OCR is requested once more (plan 9B, Task 10).
        private const val PARSES = 2
        private val WATCHED = setOf(Category.SENDING, Category.CALLS, Category.DELETING)
        private val SCREEN_READS = setOf(Tools.LOOK_CLOSER, Tools.REPEAT, Tools.WAIT_FOR_SCREEN, Tools.LIST_ALARMS)
        private val UNRECORDED = setOf(
            Tools.ASK_USER, Tools.SAY, Tools.FINISH, Tools.FAIL, Tools.MEMORY, Tools.LOOK_CLOSER, Tools.UPDATE_CHECKLIST,
            Tools.SEARCH_CONVERSATIONS, Tools.SKILL,
        )

        /** The data tools whose result may first name a contact (spec 22.5.3). */
        private val CONTACT_TOOLS = setOf(Tools.FIND_CONTACT, Tools.LIST_SMS, Tools.LIST_CALLS)
    }
}
