package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.guidance.GuidanceReference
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
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The transcript's words (spec 22.2.1; plan 8B): every text that its items show, so that the tests read the owner's words. */
internal object TranscriptWords {
    const val INPUT = "What the model got first"
    const val WAITING = "Waiting for the model"
    const val NO_RESPONSE = "The model did not answer"
    const val INTERRUPTED = "This run was interrupted here."
    const val NO_USABLE_CALL = "The model's reply had no usable call; asked again"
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
    const val LOADING = "Loading…"
    const val UNREADABLE = "The details of this step can't be read."
    const val GONE = "This step is no longer kept."
    const val READ_FAILED = "Kestrel couldn't read the details of this step. Collapse it and expand it again to try again."
    const val TRANSCRIPT_FAILED = "Kestrel couldn't read this conversation's transcript."
    const val UNREADABLE_ROW = "This part of the transcript can't be read."
    const val EARLIER = "Loading earlier steps…"
    const val LATER = "Loading later steps…"

    fun waiting(seconds: Long): String = "$WAITING · $seconds s"

    fun requestFailed(failure: RequestFailure?): String = "The request to the model failed (${failure?.wire ?: "unknown"})"

    fun fold(steps: Int): String = "Read the screen in $steps steps"

    fun callOf(index: Int, count: Int): String = "Call ${index + 1} of $count"

    /** A run's heading, or null for its command's own agent run, which needs none. */
    fun heading(kind: RunKind?, cause: RunCause?, routine: String?): String? = when {
        kind == RunKind.ROUTINE -> "Routine '${routine.orEmpty()}'"
        cause == RunCause.ROUTINE_FAILED -> "Agent"
        cause == RunCause.RESUME_LIMIT -> "Resumed after the limit"
        cause == RunCause.RESUME_INTERRUPTION -> "Resumed after the interruption"
        cause == RunCause.RESUME_RESTART -> "Resumed after the restart"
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
        RowStatus.WAITING -> "waiting for the model"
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

    /** Guidance that arrived during a run (spec 22.2.1 item 4; plan 8C): "Your instructions arrived: telegram". */
    fun arrived(references: List<GuidanceReference>): String = "Your instructions arrived: " + references.joinToString(", ") { name(it.path) }

    /** A reference's row (plan 8C): its file's name and path. */
    fun reference(path: String): String = "${name(path)} · $path"

    // A file's name: the last part of its path, without its kind's extension.
    private fun name(path: String): String = path.substringAfterLast('/').removeSuffix(".instructions.md").removeSuffix(".md")

    fun message(kind: MessageKind?): String = when (kind) {
        MessageKind.STEERING -> "Kestrel told the model what you added"
        MessageKind.RESUMED -> "Kestrel showed the model the screen after the pause"
        MessageKind.REPROMPT -> "Kestrel asked the model again"
        MessageKind.STUCK_SWITCH -> "Kestrel told the model that its last steps brought nothing new"
        MessageKind.STEPS_LEFT -> "Kestrel told the model how many steps are left"
        null -> "Kestrel told the model something"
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

    fun worked(millis: Long, steps: Int): String = "Worked ${time(millis)} · ${steps(steps)}"

    fun total(cost: String, steps: Int): String = "Total: $cost · ${steps(steps)}"

    fun steps(count: Int): String = if (count == 1) "1 step" else "$count steps"

    /** "2.1 s", or "2 min 4 s" from a minute on. */
    fun time(millis: Long): String =
        if (millis < MINUTE_MILLIS) String.format(Locale.ROOT, "%.1f s", millis / 1_000.0) else "${millis / MINUTE_MILLIS} min ${millis % MINUTE_MILLIS / 1_000} s"

    /** A cost in its profile's unit (spec 10.6): AI Credits, US dollars, or the tokens of a subscription. */
    fun cost(unit: CostUnit, credits: Double, tokens: Long, estimated: Boolean): String = (if (estimated) "about " else "") + when (unit) {
        CostUnit.CREDITS -> String.format(Locale.ROOT, "%.2f credits", credits)
        CostUnit.DOLLARS -> String.format(Locale.ROOT, "$%.4f", credits / CREDITS_PER_DOLLAR)
        CostUnit.TOKENS -> String.format(Locale.ROOT, "%,d tokens", tokens)
    }

    fun asked(model: String, role: ModelRole?, atWall: Long, zone: ZoneId): String =
        "Asked $model${role?.let { " (${it.name.lowercase()})" }.orEmpty()} at ${CLOCK.format(Instant.ofEpochMilli(atWall).atZone(zone))}"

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

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ENGLISH)
}
