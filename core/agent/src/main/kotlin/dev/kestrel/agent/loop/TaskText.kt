package dev.kestrel.agent.loop

import dev.kestrel.agent.OwnerLines
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.ChecklistItem
import dev.kestrel.agent.goal.ChecklistRules
import dev.kestrel.agent.goal.ChecklistText
import dev.kestrel.agent.goal.ResumeNote
import dev.kestrel.agent.goal.Steer
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.observe.WrittenBy
import dev.kestrel.agent.port.ClockForm
import dev.kestrel.agent.transcript.InputPart
import dev.kestrel.agent.transcript.InputPartKind
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.safety.Redactor

/**
 * A run's context in its parts, each as it entered the run (spec 22.2.1; plan 8A): the standing block of the owner's
 * instructions, the test-mode note, the records block, the memory's facts, and the scoped guidance of
 * the run's start (plan 8C), and nothing else. [text] is the request's context, joined by [InputPart.context], the one rule
 * that the run's input gives it back by.
 */
internal class RunContext private constructor(val parts: List<InputPart>, val text: Redacted) {
    override fun toString(): String = "RunContext(parts=${parts.map { it.kind }})"

    companion object {
        /** The context of [parts], which are all the context's own; null when there are none. */
        fun of(parts: List<InputPart>): RunContext? {
            require(parts.all { it.kind.inContext }) { "A run's context holds only the context's parts." }
            return InputPart.context(parts)?.let { RunContext(parts, Redacted.kestrel(it)) }
        }
    }
}

/**
 * A run's own texts, which never change within the run (design D3 of sub-project 5; design 8.4 and 8.5 of sub-project
 * 7). The context holds first what every command of a conversation shares, so that the providers' automatic prefix
 * caches reuse it from one command to the next: the standing block of the owner's instructions, the same for every
 * command until he approves a change (spec 22.5.1; plan 8C), then the test-mode note, then the conversation's records
 * block, then the memory that this command names, and last the scoped guidance of the run's start. The task message
 * holds the owner's words, the local date and time, what the run may do, and a failed routine's note, each owner's line
 * built by `OwnerLines`.
 */
internal object TaskText {
    const val TEST_MODE_NOTE = "Test mode is on: Kestrel sends only to the owner's own chats, and it never calls anyone."

    /**
     * The context of [task] (spec 22.5.1): the [standing] block first, the same for every command, so that the
     * providers' caches keep it beside the system prompt; then the test-mode note when [testMode] is on, the records
     * block as it came (each of its parts was redacted once, when it entered its run), and the [facts] that the command
     * names, redacted here (plan 8E: an app's routes are lines of its instructions file, which the scoped guidance
     * brings); and last the [guidance] of the run's start: the scoped guidance and the skill that the owner started
     * with its `/` (plan 8F). The standing block and the guidance were redacted as they entered (`RunGuidance`). Null
     * when there is none. It never names the owner's agent-free apps (review B M6 of sub-project 5).
     */
    fun context(task: TaskRequest, testMode: Boolean, facts: String?, redactor: Redactor, standing: Redacted?, guidance: Redacted?): RunContext? {
        val parts = listOfNotNull(
            standing?.let { InputPart(InputPartKind.STANDING, it.text) },
            TEST_MODE_NOTE.takeIf { testMode }?.let { InputPart(InputPartKind.TEST_MODE, it) },
            task.conversation?.let { InputPart(InputPartKind.RECORDS, it.text) },
            facts?.let { InputPart(InputPartKind.FACTS, redactor.redact(it)) },
            guidance?.let { InputPart(InputPartKind.GUIDANCE, it.text) },
        )
        return RunContext.of(parts)
    }

    /**
     * The owner's words of [task] as the run carries them (design 8.2 of sub-project 7): a command's fresh words, redacted
     * here, once; or a resumed goal's first command as its record holds it, which was redacted once when it entered its
     * first run, so never again (design 7.6).
     */
    fun request(task: TaskRequest, redactor: Redactor): Redacted =
        if (task.resume == null) Redacted.of(redactor, task.text) else Redacted.recorded(task.text)

    /**
     * The task message of [task], whose owner's words are [request], at [date]. His words are on their own line, quoted
     * and escaped and never cut; the [allowance] sentence (`TaskAllowance.describe` in the run's mode) and a routine's
     * [note] are built from parts that were redacted already. A resumed goal's message starts with Kestrel's own lines instead (design 7.6 of sub-project 7), whose data
     * [quoting] marks with datamarking (design D13 of sub-project 6). A command that the owner [started] with a skill's `/`
     * holds that skill in its context; his words are only the task after its name ([owner]). The round's [steps] follow, so
     * that the model plans within them (plan 9B, A79): a model that did not know them spent them checking rows one by one. The
     * date's own time shows the 24-hour [form]; a phone in the 12-hour form gets a line that asks for it.
     */
    fun message(task: TaskRequest, request: Redacted, date: String, allowance: String, note: String?, quoting: Quoting, started: Boolean, steps: Int, form: ClockForm, waited: String? = null): Redacted {
        val resume = task.resume
        val opening = when {
            resume != null -> resumed(task, request, resume, quoting, started, waited)
            task.conversation == null -> owner(task, request.text, started, OwnerLines::task)
            else -> owner(task, request.text, started, OwnerLines::newCommand)
        }
        return Redacted.kestrel((opening + listOfNotNull("Today is $date.", TWELVE_HOURS.takeIf { form == ClockForm.TWELVE }, allowance, steps(steps), note)).joinToString("\n"))
    }

    private const val TWELVE_HOURS = "The phone shows times in the 12-hour form: tell the owner 6:04 PM, not 18:04."

    // The round's step budget in Kestrel's words: the result lines name each step, and a loop's actions count one by one.
    private fun steps(steps: Int): String =
        "This round may take up to $steps steps; each result says how many are left, and each action of a repeat is a step of its own."

    /**
     * How many of the round's [of] steps are [left], which every step's result ends with (spec 11.2), and on the round's
     * last reply, that it is the last. A round that [closes] has one reply after its steps, which may only end the task
     * ([TaskRequest.closes]), so that reply is its last.
     */
    fun stepsLeft(left: Int, of: Int, closes: Boolean): Redacted {
        val last = when {
            closes && left == 0 -> " $CLOSING"
            !closes && left == 1 -> " $LAST_STEP"
            else -> ""
        }
        return Redacted.kestrel("Steps left: $left of $of.$last")
    }

    /** The notice of a round that does not close, which leaves the choice to the model: its last action may complete the task. */
    const val LAST_STEP = "This is the last action: the run ends right after it, and nothing can be checked or reported afterwards. " +
        "If one more action completes the task, take it; otherwise finish or fail now."

    /** The notice of a closing reply, which runs no action any more; the last action came before it, without a notice. */
    const val CLOSING = "This is the last step: finish if the task is done, or fail if it cannot be done. Any other call is not run, " +
        "and Kestrel asks the owner whether to go on."
    const val NOT_RUN_AT_LIMIT = "Not run: the steps are used up."
    const val NEXT_ROUND = "The owner agreed to go on."

    // The owner's [words] on the line that [line] builds (spec 22.6.3 and 22.5.4; plan 8F, fix 93). A skill's name is its
    // author's words, never his, so the record keeps it apart from them: when the run's context holds the skill that he
    // [started] and he typed no task, Kestrel's fixed line stands in their place; when the pin holds no such skill that he
    // may start, Kestrel's line names what he typed after `/` as data.
    private fun owner(task: TaskRequest, words: String, started: Boolean, line: (String) -> String): List<String> {
        val skill = task.skill ?: return listOf(line(words))
        val own = line(words).takeIf { words.isNotBlank() }
        return when {
            !started -> listOfNotNull(GuidanceText.notStarted(skill), own)
            own == null -> listOf(GuidanceText.STARTED_ALONE)
            else -> listOf(own)
        }
    }

    // A resumed goal's own lines (design 7.6 of sub-project 7): the goal, why it resumes, its checklist, what Kestrel did,
    // the owner's steering of its earlier rounds, and a fresh look. The checklist's texts came from the model and the
    // ledger's lines hold labels from the screen and contacts' names, so both are quoted as data, and no line break in
    // them can start a line of Kestrel's own; the goal and the steering are the owner's own words, whole, in their
    // record's form, which was redacted once already. The checklist and the notes are data, which [quoting] marks.
    private fun resumed(task: TaskRequest, goal: Redacted, resume: ResumeNote, quoting: Quoting, started: Boolean, waited: String?): List<String> =
        owner(task, goal.text, started, OwnerLines::goal) + listOfNotNull(
            "You are continuing this goal after ${resume.after.words}.",
            task.checklist?.let { checklistLine(it, quoting) },
            doneLine(resume.done, quoting),
            loadedLine(resume.loaded),
            waited,
        ) + earlierSteering(resume) + "Look at the screen afresh; it may have changed."

    fun earlierSteering(resume: ResumeNote): List<String> = resume.steered.map { OwnerLines.added(it.channel, EARLIER_ROUND, it.text) }

    // The skills and instructions files that the goal's earlier runs loaded (spec 22.6.2; plan 8F), by their names in their
    // record's form, each on this one line, so that the model can load them again in a run that starts with nothing loaded.
    private fun loadedLine(loaded: List<String>): String? = loaded.takeIf { it.isNotEmpty() }
        ?.joinToString(", ") { Normalizer.lines(it).joinToString(" ") }
        ?.let { "Earlier runs of this goal loaded with skill: $it. Load them again if the task needs them." }

    // Kestrel's notes of what it did, each quoted whole, because a cut note could name fewer recipients than it reached.
    private fun doneLine(done: List<String>, quoting: Quoting): String =
        if (done.isEmpty()) {
            "What Kestrel did so far: nothing yet."
        } else {
            "What Kestrel did so far, in its own notes: " + done.joinToString(" · ") { quoting.quoteWritten(it, null, WrittenBy.KESTREL) }
        }

    // A checklist of more than 20 items names only its open items, at most 20, and counts its closed ones as a records
    // block does; they stay as they are and need no id from the model (design 7.2 and 8.3 of sub-project 7).
    private fun checklistLine(checklist: Checklist, quoting: Quoting): String {
        fun named(items: List<ChecklistItem>) = items.joinToString(" · ") { "${it.id} [${it.state.wire}] ${quoting.quoteWritten(it.text, ChecklistRules.TEXT_LIMIT, WrittenBy.MODEL)}" }
        if (checklist.items.size <= ChecklistRules.MAX_ITEMS) return "Its checklist: " + named(checklist.items)
        return "Its checklist: ${ChecklistText.closed(checklist)}; open: " + named(checklist.open).ifEmpty { "none" }
    }

    /**
     * The owner's [steer] after step [step], or before the first step when [step] is 0 (design 7.3 of sub-project 7),
     * with [widened], the allowance's sentence, on a line of its own when the steer widened the allowance. His fresh words
     * are redacted here, once, and quoted and escaped, never cut, as his command's are.
     */
    fun steered(steer: Steer, step: Int, widened: String?, redactor: Redactor): Redacted {
        val at = if (step == 0) "before the first step" else "at step $step"
        val line = OwnerLines.added(steer.channel, at, Redacted.of(redactor, steer.text).text)
        return Redacted.kestrel(listOfNotNull(line, widened).joinToString("\n"))
    }

    private const val EARLIER_ROUND = "in an earlier round"
}
