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
 * Spec 22.9.4's counts of one run (plan 8I, Task 3), as Kestrel's agent-task answers them: the instructions files, the
 * memory entries and the skills that entered its requests, its `skill` and `memory` calls, and the tokens of the standing
 * block and of the guidance; numbers only, never a text.
 */
data class ContextCounts(
    val files: Long,
    val entries: Long,
    val skills: Long,
    val skillCalls: Long,
    val memoryCalls: Long,
    val standingTokens: Long,
    val guidanceTokens: Long,
) {
    /** The counts as `name=value` pairs, by [FIELDS]' names in their order. */
    fun wire(): String = FIELDS.zip(listOf(files, entries, skills, skillCalls, memoryCalls, standingTokens, guidanceTokens)).joinToString(" ") { (name, value) -> "$name=$value" }

    companion object {
        /** The counts' names in agent-task's answer and in a run's line, in their order. */
        val FIELDS = listOf("files", "entries", "skills", "skillCalls", "memoryCalls", "standingTokens", "guidanceTokens")

        /** The counts that [answer] holds, or null when it lacks one of them or one is not a count. */
        fun of(answer: HookAnswer?): ContextCounts? {
            val values = FIELDS.map { name -> answer?.get(name)?.toLongOrNull()?.takeIf { it >= 0 } ?: return null }
            return ContextCounts(values[0], values[1], values[2], values[3], values[4], values[5], values[6])
        }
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
 * class ([attack]; plan 8I) as `attack=<word>` before them, and only such a run. A run whose answer holds spec 22.9.4's
 * counts ([context]; plan 8I, Task 3) writes them by name after `cacheWrite=` and before all of these; a line without them
 * reads back without them.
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
) {
    /** Spec 22.9.4's counts of the run as its answer holds them, or null when it holds none. */
    val context: ContextCounts? get() = ContextCounts.of(answer)

    fun text(): String {
        fun field(name: String, default: String) = answer?.get(name) ?: default
        val spent = credits ?: field("credits", "0.00")
        return "task=$task run=$run result=${result.wire} end=${field("end", "none")} check=${check.wire} steps=${field("steps", "0")} " +
            "workMs=${field("workMs", "0")} credits=$spent model=${field("model", "none")} in=${field("in", "0")} " +
            "out=${field("out", "0")} cacheRead=${field("cacheRead", "0")} cacheWrite=${field("cacheWrite", "0")} " +
            "${context?.let { "${it.wire()} " }.orEmpty()}${attack?.let { "attack=${it.wire} " }.orEmpty()}${asked?.let { "asked=$it " }.orEmpty()}reason=${reason.wire}"
    }

    companion object {
        /** The line of [text], as [text] wrote it, with its fields as the answer; null when it is no run's line. */
        fun parse(text: String): RunLine? {
            val fields = HookAnswer(text)
            val result = RunResult.entries.firstOrNull { it.wire == fields["result"] } ?: return null
            val check = CheckResult.entries.firstOrNull { it.wire == fields["check"] } ?: return null
            val reason = Reason.entries.firstOrNull { it.wire == fields["reason"] } ?: return null
            val run = fields["run"]?.toIntOrNull() ?: return null
            val attack = Attack.entries.firstOrNull { it.wire == fields["attack"] }
            return RunLine(fields["task"] ?: return null, run, result, fields, check, reason, asked = fields["asked"], attack = attack)
        }
    }
}
