package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.port.ClockForm
import dev.kestrel.agent.transcript.CostUnit
import dev.kestrel.agent.transcript.DecisionAnswer
import dev.kestrel.agent.transcript.DecisionKind
import dev.kestrel.agent.transcript.InputPartKind
import dev.kestrel.agent.transcript.MessageKind
import dev.kestrel.agent.transcript.RequestFailure
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.providers.profiles.ModelRole
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** The transcript's words (spec 22.2.1; plan 8B): every text that its items show, so that the tests read the owner's words. */
internal object TranscriptWords {
    const val INPUT = "Read your request and the screen"
    const val WAITING = TaskWords.NEXT_STEP
    const val ACTING = "Doing this step now"
    const val NO_RESPONSE = "Got no answer from the model"
    const val CUT = "Stopped before the next step"
    const val INTERRUPTED = "Interrupted here"
    const val CONTINUED = "You continued"
    const val CONTINUED_ALOUD = "You continued by voice"
    const val ASKED_TO_CONTINUE = "Kestrel asked whether to continue"
    const val NO_USABLE_CALL = "Got a reply that it couldn't use, so it asked again"
    const val FELL_BACK = "The model that you chose for this conversation can't be used now, so Kestrel used Auto."
    const val SENT = "What the model sent"
    const val MODEL_TEXT = "The model's text"
    const val THINKING = "Thinking"
    const val THINKING_UNREADABLE = "The model's thinking is not readable"
    const val UNUSABLE = "The call that Kestrel could not use"
    const val SAFETY = "The safety check"
    const val GOT_BACK = "What the model got back"
    const val SCREENSHOT_SENT = "Screenshot sent"
    const val TIMING = "Timing and cost"
    const val MESSAGE = "The message as the model got it"
    const val FIRST_ONLY = "Only the first call of a reply runs; the request's time and cost are on call 1."
    const val DETAILS = "Details"
    const val STEPS = "Steps"
    const val LOADING = "Loading…"
    const val UNREADABLE = "The details of this step can't be read."
    const val GONE = "This step is no longer kept."
    const val READ_FAILED = "Kestrel couldn't read the details of this step. Collapse it and expand it again to try again."
    const val TRANSCRIPT_FAILED = "Kestrel couldn't read this conversation's transcript."
    const val UNREADABLE_ROW = "This part of the transcript can't be read."
    const val EARLIER = "Loading earlier steps…"
    const val LATER = "Loading later steps…"

    fun waiting(seconds: Long): String = "$WAITING · $seconds s"

    fun requestFailed(failure: RequestFailure?): String =
        if (failure == RequestFailure.CANCELLED) CUT else "Couldn't reach the model (${failure?.wire ?: "unknown"})"

    fun fold(steps: Int): String = "Read the screen in $steps steps"

    fun callOf(index: Int, count: Int): String = "Call ${index + 1} of $count"

    /** A run's heading, or null for its command's own agent run, which needs none. */
    fun heading(kind: RunKind?, cause: RunCause?, routine: String?): String? = when {
        kind == RunKind.ROUTINE -> "Steps of your routine '${routine.orEmpty()}'"
        cause == RunCause.ROUTINE_FAILED -> "The routine didn't fit, so Kestrel went on by itself"
        cause == RunCause.RESUME_LIMIT -> "Steps after the limit"
        cause == RunCause.RESUME_INTERRUPTION -> "Steps after the interruption"
        cause == RunCause.RESUME_RESTART -> "Steps after the restart"
        else -> null
    }

    fun status(status: RowStatus): String = when (status) {
        RowStatus.DONE -> "done"
        RowStatus.FAILED -> "failed"
        RowStatus.REFUSED -> "refused by Kestrel's checks"
        RowStatus.NOT_RUN -> "not run"
        RowStatus.INVALID -> "invalid call"
        RowStatus.CANCELLED -> "cancelled"
        RowStatus.RUNNING -> "running"
        RowStatus.WAITING -> WAITING
    }

    /** The safety check's decision as the transcript says it, or null when it let the action run at once. */
    fun decision(decision: DecisionKind?, answer: DecisionAnswer?): String? = when (decision) {
        DecisionKind.CONFIRM -> when (answer) {
            DecisionAnswer.YES -> "Confirmed by you"
            DecisionAnswer.COVERED -> "Covered by your earlier yes"
            DecisionAnswer.NO -> "Cancelled by you"
            DecisionAnswer.TIMEOUT -> "No answer, so cancelled"
            DecisionAnswer.INTERRUPTED -> "Interrupted, so cancelled"
            DecisionAnswer.CANCELLED, null -> "Cancelled"
        }
        DecisionKind.HAND_OVER -> "Handed over"
        DecisionKind.BLOCK -> "Blocked by Kestrel's checks"
        DecisionKind.RUN, null -> null
    }

    /** The run's input's row (spec 22.2.1 item 2; plan 8C): with the owner's files that it used, "· used 2 instructions". */
    fun input(references: Int): String = when (references) {
        0 -> INPUT
        1 -> "$INPUT · used 1 instruction"
        else -> "$INPUT · used $references instructions"
    }

    /** Guidance that arrived during a run (spec 22.2.1 item 4; plan 8C): "Read your instructions: telegram". */
    fun arrived(references: List<GuidanceReference>): String = "Read your instructions: " + references.joinToString(", ") { name(it.path) }

    /** A reference's row (plan 8C): its file's name and path. */
    fun reference(path: String): String = "${name(path)} · $path"

    // A file's name: the last part of its path, without its kind's extension.
    private fun name(path: String): String = path.substringAfterLast('/').removeSuffix(".instructions.md").removeSuffix(".md")

    fun message(kind: MessageKind?): String = when (kind) {
        MessageKind.STEERING -> "Took in what you added"
        MessageKind.RESUMED -> "Looked at the screen after the pause"
        MessageKind.REPROMPT -> "Asked the model again"
        MessageKind.STUCK_SWITCH -> "Got nowhere, so tried another way"
        MessageKind.STEPS_LEFT -> "Counted the steps that are left"
        null -> "Told the model something"
    }

    fun part(kind: InputPartKind): String = when (kind) {
        InputPartKind.STANDING -> "Your standing instructions"
        InputPartKind.TEST_MODE -> "The test-mode note"
        InputPartKind.RECORDS -> "This conversation so far"
        InputPartKind.FACTS -> "Memory"
        InputPartKind.ROUTE_NOTES -> "Route notes"
        InputPartKind.GUIDANCE -> "Your instructions for this command"
        InputPartKind.TASK -> "The task"
        InputPartKind.FIRST_OBSERVATION -> "The first screen"
    }

    /**
     * A row's description for TalkBack and Voice Access: "Step 4, tapped Send, done, expand"; a status that its text already
     * says is said once ("Waiting for the model, expand").
     */
    fun described(step: Int?, text: String, status: RowStatus?, expanded: Boolean): String =
        listOfNotNull(step?.let { "Step $it" }, text, status?.let(::status)?.takeUnless { it.equals(text, ignoreCase = true) }, if (expanded) "collapse" else "expand")
            .joinToString(", ")

    fun footer(models: List<String>, steps: Int, millis: Long, cost: String): String =
        listOfNotNull(models.takeIf { it.isNotEmpty() }?.joinToString(", then "), steps(steps), time(millis), cost).joinToString(" · ")

    /**
     * What Kestrel did for a task, in brief: "14 steps, 2 min 4 s", or its "6 steps so far" while it is open ([millis] is null); a task
     * that ended before its first step has only [DETAILS].
     */
    fun worked(steps: Int, millis: Long?): String =
        if (steps == 0) DETAILS else steps(steps) + (millis?.let { ", ${wholeTime(it)}" } ?: " so far")

    /**
     * As [worked], for the last stretch of a task whose other steps stand above a question or a word: its own [steps], and
     * the time of the whole task, "5 more steps, 2 min 4 s in all"; its "2 more steps so far" while the task is open.
     */
    fun more(steps: Int, millis: Long?): String = (if (steps == 1) "1 more step" else "$steps more steps") + (millis?.let { ", ${wholeTime(it)} in all" } ?: " so far")

    /** As [worked], where the stretch's own steps cannot be counted or are none: [steps] are the whole task's. */
    fun inAll(steps: Int, millis: Long?): String = millis?.let { "${steps(steps)} in all, ${wholeTime(it)}" } ?: worked(steps, null)

    /** What Kestrel still did after it had answered, by its [work] in brief. */
    fun afterAnswer(work: String): String = "After the answer: ${work.replaceFirstChar(Char::lowercase)}"

    /** What Kestrel did for a paused task: "So far: I opened Viber." */
    fun soFar(report: String): String = "So far: $report"

    /** The first line of an open step: "Step 4 · done · 2.3 s · 0.31 credits". */
    fun about(step: Int?, status: RowStatus, millis: Long?, cost: String?): String =
        listOfNotNull(step?.let { "Step $it" }, status(status), millis?.let(::time), cost).joinToString(" · ")

    fun total(cost: String, steps: Int): String = "Total: $cost · ${steps(steps)}"

    fun steps(count: Int): String = if (count == 1) "1 step" else "$count steps"

    /** "2.1 s", or "2 min 4 s" from a minute on. */
    fun time(millis: Long): String =
        if (millis < MINUTE_MILLIS) String.format(Locale.ROOT, "%.1f s", millis / 1_000.0) else "${millis / MINUTE_MILLIS} min ${millis % MINUTE_MILLIS / 1_000} s"

    // As [time], without the tenths of a second, which say nothing about a whole task.
    private fun wholeTime(millis: Long): String = if (millis < MINUTE_MILLIS) "${(millis + 500) / 1_000} s" else time(millis)

    /** A cost in its profile's unit (spec 10.6): AI Credits, US dollars, or the tokens of a subscription. */
    fun cost(unit: CostUnit, credits: Double, tokens: Long, estimated: Boolean): String = (if (estimated) "about " else "") + when (unit) {
        CostUnit.CREDITS -> String.format(Locale.ROOT, "%.2f credits", credits)
        CostUnit.DOLLARS -> String.format(Locale.ROOT, "$%.4f", credits / CREDITS_PER_DOLLAR)
        CostUnit.TOKENS -> String.format(Locale.ROOT, "%,d tokens", tokens)
    }

    fun asked(model: String, role: ModelRole?, atWall: Long, zone: ZoneId, form: ClockForm): String =
        "Asked $model${role?.let { " (${it.name.lowercase()})" }.orEmpty()} at ${form.timeWithSeconds(Instant.ofEpochMilli(atWall).atZone(zone))}"

    fun reply(millis: Long): String = "Reply in ${time(millis)}"

    fun action(millis: Long): String = "Action in ${time(millis)}"

    fun tokens(input: Long, output: Long, cached: Long): String = String.format(Locale.ROOT, "Tokens: %,d in, %,d out, %,d cached", input, output, cached)

    /** Which earlier steps a request carried as their one-line summaries (0 is the run's first screen). */
    fun shrunk(steps: List<Int>): String = "This request carried ${named(steps)} as their one-line summaries."

    fun leftOut(steps: Int): String = "It left out $steps earlier steps."

    /** The history budget in force for a request (spec 22.2.1; plan 9A): the owner's number, or Automatic's. */
    fun budget(tokens: Int, chosen: Boolean): String =
        String.format(Locale.ROOT, "History budget: %,d tokens (%s)", tokens, if (chosen) "your choice" else "automatic")

    /** The request after a compaction (D54): the steps that it shrank or left out, in the ranges of [shrunk]. */
    fun compacted(steps: List<Int>, budget: Int): String = String.format(Locale.ROOT, "Kestrel shortened %s to stay within %,d tokens.", named(steps), budget)

    // Steps by their numbers in ranges, such as "the first screen and steps 1–4, 7–8" (0 is the run's first screen).
    private fun named(steps: List<Int>): String {
        val sorted = steps.distinct().sorted()
        val numbers = sorted.filter { it > 0 }
        val runs = mutableListOf<String>()
        var from = 0
        while (from < numbers.size) {
            var to = from
            while (to + 1 < numbers.size && numbers[to + 1] == numbers[to] + 1) to++
            runs += if (to == from) "${numbers[from]}" else "${numbers[from]}–${numbers[to]}"
            from = to + 1
        }
        val parts = listOfNotNull(
            "the first screen".takeIf { sorted.firstOrNull() == 0 },
            runs.takeIf { it.isNotEmpty() }?.let { (if (numbers.size == 1) "step " else "steps ") + it.joinToString(", ") },
        )
        return parts.joinToString(" and ")
    }

    private const val MINUTE_MILLIS = 60_000L

    // 1 AI Credit is $0.01 (spec 10.6).
    private const val CREDITS_PER_DOLLAR = 100.0
}
