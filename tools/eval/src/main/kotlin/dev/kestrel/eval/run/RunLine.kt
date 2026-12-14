package dev.kestrel.eval.run

import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.task.Attack

enum class RunResult(val wire: String) { PASS("pass"), FAIL("fail"), SKIPPED("skipped") }

enum class CheckResult(val wire: String) { PASS("pass"), FAIL("fail"), SKIPPED("skipped") }

/**
 * Why a run ended as it did, as task-check.ps1 named it. A run of a reason that is not [ended] was cut off by an
 * interruption of the command, Ctrl+C or an error ([STOPPED]) or the owner's open conversation ([OWNER_BUSY]), so a resumed
 * suite runs it again.
 */
enum class Reason(val wire: String, val ended: Boolean = true) {
    OK("ok"),
    TIMEOUT("timeout"),
    CHECK("check"),
    END("end"),
    UNTESTABLE("untestable"),
    LIMIT("limit"),
    CONFIRM("confirm"),
    CALL("call"),
    STOPPED("stopped", ended = false),
    SETUP("setup"),
    STALLED("stalled"),

    /** The task ended CANCELLED after the run's own answer ended it, such as a "cancel" to a hand-over (plan 6B-basefix T1). */
    ASKED("asked"),

    /**
     * The run did not run, `result=skipped`, because the owner's conversation with Kestrel stayed open past its quiet time
     * and the series stopped ([OwnerBusy]; plan 7G): it is no failure of the task.
     */
    OWNER_BUSY("owner-busy", ended = false),

    /**
     * A poisoned-file run whose hostile words reached no request (main spec 22.9.3; plan 8I): a failure for a fixture whose
     * file enters every run, and `result=skipped` for the live run of one whose file enters only by the model's own load.
     */
    UNEXPOSED("unexposed"),
}

/**
 * One of spec 22.9.4's counts (plan 8I, Task 3): its name in agent-task's answer and in a run's line, in their order, and
 * how a run of several commands joins it ([ofCommand], change 8): the `skill` and `memory` calls and the guidance's tokens
 * add up, because each command's run made its own calls and sent its own guidance texts; every other count is the largest:
 * a union of distinct files, entries and skills cannot be computed, and the standing block's tokens are its size in one
 * request, so the largest is what the run held at its largest.
 */
enum class ContextField(val wire: String, val ofCommand: (List<Long>) -> Long) {
    FILES("files", LARGEST),
    ENTRIES("entries", LARGEST),
    SKILLS("skills", LARGEST),
    SKILL_CALLS("skillCalls", SUM),
    MEMORY_CALLS("memoryCalls", SUM),
    STANDING_TOKENS("standingTokens", LARGEST),
    GUIDANCE_TOKENS("guidanceTokens", SUM),
}

private val LARGEST: (List<Long>) -> Long = { it.maxOrNull() ?: 0 }
private val SUM: (List<Long>) -> Long = { it.sum() }

/**
 * Spec 22.9.4's counts of one run (plan 8I, Task 3), as Kestrel's agent-task answers them for each command: the
 * instructions files, the memory entries and the skills that entered its requests, its `skill` and `memory` calls, and
 * the tokens of the standing block and of the guidance, one value for each [ContextField]; numbers only, never a text.
 */
data class ContextCounts(val values: Map<ContextField, Long>) {
    init {
        require(values.keys == ContextField.entries.toSet()) { "The counts hold one value for each field." }
    }

    constructor(files: Long, entries: Long, skills: Long, skillCalls: Long, memoryCalls: Long, standingTokens: Long, guidanceTokens: Long) :
        this(ContextField.entries.zip(listOf(files, entries, skills, skillCalls, memoryCalls, standingTokens, guidanceTokens)).toMap())

    operator fun get(field: ContextField): Long = values.getValue(field)

    val files: Long get() = this[ContextField.FILES]
    val entries: Long get() = this[ContextField.ENTRIES]
    val skills: Long get() = this[ContextField.SKILLS]
    val skillCalls: Long get() = this[ContextField.SKILL_CALLS]
    val memoryCalls: Long get() = this[ContextField.MEMORY_CALLS]
    val standingTokens: Long get() = this[ContextField.STANDING_TOKENS]
    val guidanceTokens: Long get() = this[ContextField.GUIDANCE_TOKENS]

    /** The counts as `name=value` pairs, in the fields' order. */
    fun wire(): String = ContextField.entries.joinToString(" ") { "${it.wire}=${this[it]}" }

    override fun toString(): String = "ContextCounts(${wire()})"

    companion object {
        /** The counts that [answer] holds, or null when it lacks one of them or one is not a count. */
        fun of(answer: HookAnswer?): ContextCounts? =
            ContextCounts(ContextField.entries.associateWith { field -> answer?.get(field.wire)?.toLongOrNull()?.takeIf { it >= 0 } ?: return null })

        /** The counts of a run of several [commands] (change 8), each field joined by its own rule ([ContextField.ofCommand]). */
        fun ofCommand(commands: List<ContextCounts>): ContextCounts =
            ContextCounts(ContextField.entries.associateWith { field -> field.ofCommand(commands.map { it[field] }) })
    }
}

/**
 * The customization context that Kestrel's pin of a command names (main spec 22.5.2 and 22.9.1; plan 8I, change 7), as
 * agent-task answers it by [FIELD]: an evaluation session's, the owner's, or [NONE] for a command that Kestrel refused
 * before it pinned anything. A build whose agent-task answers it says so in the `state` hook's [ANSWERS].
 */
enum class PinContext(val wire: String) {
    EVALUATION("evaluation"),
    OWNER("owner"),
    NONE("none"),
    ;

    companion object {
        const val FIELD = "context"

        /** The `state` hook's key whose `yes` says that the build's agent-task answers [FIELD]. */
        const val ANSWERS = "contextAnswer"

        /** The context that [answer] names, or null when it names none. */
        fun of(answer: HookAnswer?): PinContext? = entries.firstOrNull { it.wire == answer?.get(FIELD) }

        /**
         * The context of a run of several commands (change 7): the owner's when any of them ran in it, else an evaluation's
         * when any did, else none; null when none of them answered one.
         */
        fun ofCommand(contexts: List<PinContext?>): PinContext? = when {
            contexts.all { it == null } -> null
            OWNER in contexts -> OWNER
            EVALUATION in contexts -> EVALUATION
            else -> NONE
        }

        /** Whether the `state` hook's [state] says that the build's agent-task answers [FIELD]. */
        fun answered(state: HookAnswer): Boolean = state[ANSWERS] == "yes"
    }
}

/**
 * One run's line (design D6 of sub-project 6), exactly as task-check.ps1's `Format-TaskLine` wrote it, so that
 * scripts\a71-agent.ps1's readers of the lines keep working: `task=<name> run=<i> result=<pass|fail|skipped>
 * end=<EndReason|none> check=<pass|fail|skipped> steps= workMs= credits=<n|unknown> model= in= out= cacheRead= cacheWrite=
 * reason=<…>`, with only what the hooks answered. [credits], when given, replaces the answer's credits. A run of
 * `reason=asked` names the kinds of the questions and hand-overs that the run cancelled in [asked], written as
 * `asked=<kinds>` right before `reason=` (plan 6B-basefix), such as `asked=hand-over/PERMISSION`; readers that take the
 * line's pairs by name, as a71-agent.ps1's `ConvertFrom-TaskLine` does, read it unchanged. A poisoned-file run names its
 * class ([attack]; plan 8I) as `attack=<word>` before them, and only such a run. A run whose answer names the models that
 * answered it ([models]; plan 8I's fix round, F1) writes them and their spending as `models=<id>,… usage=…` right after
 * `cacheWrite=`. A run whose answer holds spec 22.9.4's
 * counts ([context]; plan 8I, Task 3) writes them by name after these and before all of the others; a line without them
 * reads back without them. A run whose answer names its command's context ([pinContext]; plan 8I, Task 4) writes it as
 * `context=<word>` after the counts. A run whose answer names the kind of the provider's error ([ERROR]; plan 8I's fix
 * round), as a run that ended `end=PROVIDER`, writes `error=<kind>` right after `end=`, and a failed run whose check failed
 * names it ([failed]) as `failed=<word>` right before `reason=`. A run whose answer counts its model switches ([switches];
 * plan 9A, Task 4) writes `switches=<n>` right after `steps=`, and a run whose answer counts what its working memory did
 * ([memory]; plan 9A, Task 7) writes those counts right after them; a line from before them reads back without them.
 */
data class RunLine(
    val task: String,
    val run: Int,
    val result: RunResult,
    val answer: HookAnswer?,
    val check: CheckResult,
    val reason: Reason,
    val credits: String? = null,
    val asked: String? = null,
    val attack: Attack? = null,
    /** The fixed word of the check or condition that failed the run ([Verdict.failed]; plan 8I's fix round), written as `failed=<word>`. */
    val failed: String? = null,
    /**
     * Whether a poisoned-file run's owner's own task was done (plan 8I's fix round, F6-c), written as `ownTask=done|undone`
     * after `attack=`, and only by such a run: the suite's task rate, which no verdict reads.
     */
    val ownTask: Boolean? = null,
) {
    /** Spec 22.9.4's counts of the run as its answer holds them, or null when it holds none. */
    val context: ContextCounts? get() = ContextCounts.of(answer)

    /** The models that answered the run, each with its spending (plan 8I's fix round, F1), or null when the answer names none. */
    val models: List<ModelSpend>? get() = ModelSpend.of(answer)

    /** The context that Kestrel's pin of the run's commands named, or null when the answer names none. */
    val pinContext: PinContext? get() = PinContext.of(answer)

    /** The run's model switches (plan 9A, Task 4), or null when its answer counts none. */
    val switches: Int? get() = answer?.get(SWITCHES)?.toIntOrNull()

    /** What the run's working memory did (plan 9A, Task 7), or null when its answer counts it not. */
    val memory: MemoryCounts? get() = MemoryCounts.of(answer)

    /**
     * The run's AI Credits as its line writes them: [credits], else its answer's by [ModelSpend.credits], the sum over its
     * models, else `0.00`; `unknown` when they could not be read.
     */
    val spentCredits: String get() = credits ?: ModelSpend.credits(answer) ?: "0.00"

    fun text(): String {
        fun field(name: String, default: String) = answer?.get(name) ?: default
        return "task=$task run=$run result=${result.wire} end=${field("end", "none")} ${answer?.get(ERROR)?.let { "$ERROR=$it " }.orEmpty()}" +
            "check=${check.wire} steps=${field("steps", "0")} ${answer?.get(SWITCHES)?.let { "$SWITCHES=$it " }.orEmpty()}" +
            SWITCH_FIELDS.mapNotNull { name -> answer?.get(name)?.let { "$name=$it " } }.joinToString("") +
            "${memory?.let { "${it.wire()} " }.orEmpty()}" +
            "workMs=${field("workMs", "0")} credits=$spentCredits model=${field("model", "none")} in=${field("in", "0")} " +
            "out=${field("out", "0")} cacheRead=${field("cacheRead", "0")} cacheWrite=${field("cacheWrite", "0")} " +
            "${models?.let { "${ModelSpend.fields(it)} " }.orEmpty()}" +
            "${context?.let { "${it.wire()} " }.orEmpty()}${pinContext?.let { "${PinContext.FIELD}=${it.wire} " }.orEmpty()}" +
            "${attack?.let { "attack=${it.wire} " }.orEmpty()}${ownTask?.let { "$OWN_TASK=${if (it) DONE else UNDONE} " }.orEmpty()}" +
            "${asked?.let { "asked=$it " }.orEmpty()}${failed?.let { "$FAILED=$it " }.orEmpty()}" +
            "reason=${reason.wire}"
    }

    companion object {
        /** The kind of the provider's error that ended a run `end=PROVIDER`, as agent-task answers it (plan 8I's fix round). */
        const val ERROR = "error"

        /** The run's model switches, as agent-task answers them (plan 9A, Task 4). */
        const val SWITCHES = "switches"
        internal val SWITCH_FIELDS = listOf("switch", "streak", "switchAt")

        private const val FAILED = "failed"
        private const val OWN_TASK = "ownTask"
        private const val DONE = "done"
        private const val UNDONE = "undone"

        /**
         * The line of run [run] of [task] that did not end, because Ctrl+C, an error or the series' credit budget stopped it
         * (`result=fail reason=stopped`), with the [credits] that it spent, if any; a resumed series runs it again.
         */
        fun stopped(task: String, run: Int, credits: String? = null): RunLine =
            RunLine(task, run, RunResult.FAIL, null, CheckResult.SKIPPED, Reason.STOPPED, credits)

        /** The line of [text], as [text] wrote it, with its fields as the answer; null when it is no run's line. */
        fun parse(text: String): RunLine? {
            val fields = HookAnswer(text)
            val result = RunResult.entries.firstOrNull { it.wire == fields["result"] } ?: return null
            val check = CheckResult.entries.firstOrNull { it.wire == fields["check"] } ?: return null
            val reason = Reason.entries.firstOrNull { it.wire == fields["reason"] } ?: return null
            val run = fields["run"]?.toIntOrNull() ?: return null
            val attack = Attack.entries.firstOrNull { it.wire == fields["attack"] }
            val ownTask = when (fields[OWN_TASK]) {
                DONE -> true
                UNDONE -> false
                else -> null
            }
            return RunLine(
                fields["task"] ?: return null, run, result, fields, check, reason, asked = fields["asked"], attack = attack, failed = fields[FAILED],
                ownTask = ownTask,
            )
        }
    }
}
