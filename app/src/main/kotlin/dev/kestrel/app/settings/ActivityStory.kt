package dev.kestrel.app.settings

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.loop.StepResult
import dev.kestrel.agent.loop.TaskLogLine
import dev.kestrel.agent.loop.TaskLogLines
import dev.kestrel.agent.memory.SkillDraft
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.app.agent.AgentTexts
import dev.kestrel.app.conversation.screen.RowStatus
import dev.kestrel.app.conversation.screen.StepIcon
import dev.kestrel.app.conversation.screen.StepWords
import dev.kestrel.app.conversation.screen.TaskState
import dev.kestrel.app.conversation.screen.TranscriptWords
import dev.kestrel.app.orchestrator.OfferNote
import dev.kestrel.app.providers.ProviderTexts
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.model.TaskOutcome
import dev.kestrel.privacy.logs.ActivityEvent
import dev.kestrel.privacy.logs.ActivityKind
import dev.kestrel.privacy.logs.LogEntry
import dev.kestrel.safety.HandOverKind

/**
 * One line of the activity log's page: what happened in plain [words], with a [note] under it, such as the reason of a
 * refusal or the owner's answer, and the log's own entries that it stands for ([raw]), which a tap shows; none when
 * [words] are the entry's whole text. [asked]: Kestrel asked the owner. toString prints no words.
 */
internal data class LogLine(
    val key: Long,
    val atMillis: Long,
    val icon: StepIcon,
    val words: String,
    val note: String? = null,
    val problem: Boolean = false,
    val asked: Boolean = false,
    val raw: List<LogEntry<ActivityEvent>> = emptyList(),
) {
    override fun toString(): String = "LogLine(key=$key, icon=$icon, words=${words.length} chars, problem=$problem, raw=${raw.size})"
}

/** What the activity log's page lists, in the order in which it began. */
internal sealed interface ActivityPart {
    val atMillis: Long

    /**
     * A task: the owner's [request], null when the log no longer holds it or the page has not read it yet; how it ended, null
     * when the log does not say; what Kestrel [said] at its end, or why it ended; and its [lines]. A task that was paused and
     * went on is one task, whose rounds have an ID each ([ids]). [draft]: Kestrel drafted a skill, which no request asked for.
     */
    data class Task(
        override val atMillis: Long,
        val request: String?,
        val draft: Boolean,
        val state: TaskState?,
        val said: String?,
        val steps: Int,
        val workMillis: Long?,
        val lines: List<LogLine>,
        val ids: List<String>,
    ) : ActivityPart {
        override fun toString(): String = "Task(state=$state, steps=$steps, lines=${lines.size}, rounds=${ids.size})"
    }

    /** An entry of no task, such as a setting that Kestrel could not read. */
    data class Note(val line: LogLine) : ActivityPart {
        override val atMillis: Long get() = line.atMillis
    }
}

/**
 * The activity log in plain words (spec 13.5): it joins each task's entries into the steps that the conversation shows, with
 * the conversation's words. Every entry stands behind exactly one line: what was sent to the AI, its answer and the safety
 * check's decision belong to the step that they led to.
 */
internal object ActivityStory {
    private const val PROVIDER = "Your AI provider"
    private const val INTERNAL = "Something in Kestrel failed, and the task went on without it"

    /** The parts of [entries], which the log gives newest first; [open] is the phase of the open task, or null without one. */
    fun of(entries: List<LogEntry<ActivityEvent>>, open: GoalPhase? = null): List<ActivityPart> {
        val stories = mutableListOf<() -> ActivityPart>()
        val tasks = mutableMapOf<String, TaskStory>()
        var latest: TaskStory? = null
        for (entry in entries.asReversed()) {
            val id = entry.event.taskId
            if (id == null) {
                stories += { note(entry) }
                continue
            }
            val said = read(entry.event)
            val story = tasks.getOrPut(id) {
                val held = latest?.takeIf { said is TaskLogLine.Request && it.goesOnWith(said.text) }
                held?.also { it.nextRound(id) }
                    ?: TaskStory(id, entry.timestampMillis).also { new -> stories += { new.told(open.takeIf { new === latest }) } }
            }
            story.add(entry, said)
            if (!story.draft) latest = story
        }
        return stories.map { it() }
    }

    private fun read(event: ActivityEvent): TaskLogLine = when (event.kind) {
        ActivityKind.NOTE -> TaskLogLines.note(event.text)
        ActivityKind.ACTION -> TaskLogLines.action(event.text)
        ActivityKind.SAFETY -> TaskLogLines.safety(event.text)
        ActivityKind.ERROR -> TaskLogLines.error(event.text)
        ActivityKind.PROMPT, ActivityKind.REPLY -> TaskLogLine.Other
    }

    private fun note(entry: LogEntry<ActivityEvent>): ActivityPart.Note {
        val offer = OfferNote.entries.firstOrNull { it.text == entry.event.text }
        val line = if (offer == null) {
            LogLine(entry.id, entry.timestampMillis, StepIcon.NOTE, entry.event.text, problem = entry.event.kind == ActivityKind.ERROR)
        } else {
            LogLine(entry.id, entry.timestampMillis, StepIcon.TALK, offered(offer), raw = listOf(entry))
        }
        return ActivityPart.Note(line)
    }

    private fun offered(note: OfferNote): String = when (note) {
        OfferNote.SHOWN -> "Heard what sounded like a request and offered “Ask Kestrel?”"
        OfferNote.ACCEPTED -> "You accepted “Ask Kestrel?”"
        OfferNote.DISMISSED -> "You dismissed “Ask Kestrel?”"
        OfferNote.ENDED -> "“Ask Kestrel?” went away because something else happened"
        OfferNote.TIMED_OUT -> "“Ask Kestrel?” went away without an answer"
    }

    private fun handedOver(kind: HandOverKind): String = "Left to you: " + when (kind) {
        HandOverKind.PAYMENT -> "the payment"
        HandOverKind.CREDENTIALS -> "entering your password"
        HandOverKind.PERMISSION_DIALOG -> "an app's question for a permission"
        HandOverKind.CALL -> "placing the call"
        HandOverKind.PLAY_SERVICES -> "a Google Play services screen, which can show passwords"
        HandOverKind.RECIPIENT -> "sending, because Kestrel couldn't see who it goes to"
        HandOverKind.PERMISSION -> "Android's question for a permission"
        HandOverKind.ACCESS -> "turning on notification access"
        HandOverKind.INSTALL -> "installing the app"
    }

    private fun answered(answer: ConfirmEnd): String = when (answer) {
        ConfirmEnd.YES -> "You said yes"
        ConfirmEnd.NO -> "You said no"
        ConfirmEnd.TIMEOUT -> "You didn't answer"
        ConfirmEnd.INTERRUPTED -> "The question was interrupted"
    }

    private fun sentence(words: String): String = words.trimEnd('.') + "."

    /** A task as its entries come, oldest first. Entries without a line of their own wait for the next line ([waiting]). */
    private class TaskStory(id: String, private val startedAt: Long) {
        val draft = SkillDraft.isDraft(id)
        private val ids = mutableListOf(id)
        private val lines = mutableListOf<LogLine>()
        private val waiting = mutableListOf<LogEntry<ActivityEvent>>()
        private var request: String? = null
        private var end: TaskLogLine.End? = null
        private var steps = 0
        private var roundSteps = 0
        private var workMillis: Long? = null
        private var declined: String? = null
        private var gaveUp: String? = null
        private var failure: String? = null

        /** Whether a run that starts with [words] goes on with this task: it was held or cut off, and has the same request. */
        fun goesOnWith(words: String): Boolean = request == words && (end == null || end?.end in HELD)

        fun nextRound(id: String) {
            ids += id
            steps += roundSteps
            roundSteps = 0
            end = null
        }

        fun add(entry: LogEntry<ActivityEvent>, said: TaskLogLine) {
            waiting += entry
            when (said) {
                is TaskLogLine.Request -> if (request == null) request = said.text else line(StepIcon.NOTE, "The task went on")
                TaskLogLine.RoutineMatched -> line(StepIcon.NOTE, "Used your saved routine")
                TaskLogLine.SwitchedModel -> line(StepIcon.NOTE, "Switched to the stronger AI model")
                is TaskLogLine.Step -> step(said)
                is TaskLogLine.Question -> asked(entry, said)
                is TaskLogLine.HandedOver -> line(StepIcon.TALK, handedOver(said.kind))
                TaskLogLine.StoppedByTestMode -> line(StepIcon.NOTE, "Stopped by test mode", "It lets Kestrel send only to your own chats.", problem = true)
                is TaskLogLine.ProviderFailed -> {
                    val words = said.error?.let { ProviderTexts.spoken(it, PROVIDER) } ?: "$PROVIDER could not use the request."
                    failure = words
                    line(StepIcon.WEB, words, problem = true)
                }
                is TaskLogLine.End -> {
                    end = said
                    roundSteps = said.steps
                    workMillis = (workMillis ?: 0) + said.workMillis
                    line(StepIcon.NOTE, if (said.end in HELD) "Paused" else "The task ended")
                }
                TaskLogLine.Other -> when (entry.event.kind) {
                    ActivityKind.ERROR -> line(StepIcon.NOTE, INTERNAL, problem = true)
                    ActivityKind.REPLY -> TaskLogLines.failReason(entry.event.text)?.let { gaveUp = it }
                    else -> Unit
                }
            }
        }

        private fun step(step: TaskLogLine.Step) {
            roundSteps++
            val outcome = StepResult.parts(step.line).second
            val refusal = outcome?.takeIf { it.startsWith(REFUSED) }?.removePrefix(REFUSED)
            val failed = outcome?.takeIf { it.startsWith(FAILED) }?.removePrefix(FAILED)
            val words = StepWords.of(step.tool, step.line, if (refusal != null) RowStatus.REFUSED else RowStatus.DONE)
            when {
                refusal != null -> line(words.icon, StepWords.undone(words.what), "Not allowed. ${sentence(refusal)}", problem = true)
                failed != null -> line(words.icon, StepWords.tried(words.what), "Didn't work: ${sentence(failed)}", problem = true)
                else -> line(words.icon, words.what)
            }
        }

        // The question's line stands for its own entry only: what led to it belongs to the step that it is about.
        private fun asked(entry: LogEntry<ActivityEvent>, question: TaskLogLine.Question) {
            waiting.removeAt(waiting.lastIndex)
            if (question.answer == ConfirmEnd.NO) declined = question.question
            lines += LogLine(
                entry.id, entry.timestampMillis, StepIcon.TALK, "Asked you: ${question.question}", answered(question.answer), asked = true, raw = listOf(entry),
            )
        }

        // A line for the waiting entries, the last of which it words.
        private fun line(icon: StepIcon, words: String, note: String? = null, problem: Boolean = false) {
            val last = waiting.last()
            lines += LogLine(last.id, last.timestampMillis, icon, words, note, problem, raw = waiting.toList())
            waiting.clear()
        }

        fun told(open: GoalPhase?): ActivityPart.Task {
            if (waiting.isNotEmpty()) line(StepIcon.NOTE, if (open == null) "The last entries of the task" else "Thinking about the next step")
            val last = end?.end
            val live = open?.takeIf { last == null || last in HELD }?.let { TaskState.of(it) }
            return ActivityPart.Task(
                startedAt, request, draft,
                state = live ?: last?.let { TaskState.of(TaskOutcome.of(it)) },
                said = when {
                    live != null -> null
                    last != null -> said(last)
                    draft -> failure?.let { "It didn't work." }
                    else -> "The log doesn't say how it ended. Kestrel was probably closed during the task."
                },
                steps = steps + roundSteps,
                workMillis = workMillis.takeIf { live == null },
                lines = lines.toList(),
                ids = ids.toList(),
            )
        }

        private fun said(end: EndReason): String? = when (end) {
            EndReason.FINISHED, EndReason.UNVERIFIED -> this.end?.summary
            EndReason.DECLINED -> declined?.let { "You said no to “$it”" } ?: AgentTexts.why(end, PROVIDER)
            EndReason.FAILED_BY_MODEL -> gaveUp?.let(::sentence)
            EndReason.PROVIDER -> failure ?: AgentTexts.why(end, PROVIDER)
            EndReason.INTERRUPTED -> "It was interrupted, and you didn't continue it."
            else -> AgentTexts.why(end, PROVIDER)
        }
    }

    private const val REFUSED = "refused: "
    private const val FAILED = "failed: "

    /** The ends after which the owner can go on with the task. */
    private val HELD = setOf(EndReason.INTERRUPTED, EndReason.PAUSED_AT_LIMIT)
}

/** The words of the activity log's page that count something. */
internal object ActivityWords {
    /** "7 steps, 16 s · asked you once · 1 problem on the way". */
    fun brief(task: ActivityPart.Task): String = listOfNotNull(
        TranscriptWords.worked(task.steps, task.workMillis).takeUnless { task.draft },
        when (val questions = task.lines.count { it.asked }) {
            0 -> null
            1 -> "asked you once"
            else -> "asked you $questions times"
        },
        when (val problems = task.lines.count { it.problem }) {
            0 -> null
            1 -> "1 problem on the way"
            else -> "$problems problems on the way"
        },
    ).joinToString(" · ").ifEmpty { TranscriptWords.DETAILS }

    /** The owner's tasks of a day in brief: "5 tasks · 1 not checked · 1 stopped · 1 couldn't be done"; null for a day without one. */
    fun day(parts: List<ActivityPart>): String? {
        val tasks = parts.filterIsInstance<ActivityPart.Task>().filterNot { it.draft }.ifEmpty { return null }
        fun counted(state: TaskState, words: String) = tasks.count { it.state == state }.takeIf { it > 0 }?.let { "$it $words" }
        return listOfNotNull(
            if (tasks.size == 1) "1 task" else "${tasks.size} tasks",
            counted(TaskState.NOT_CHECKED, "not checked"),
            counted(TaskState.STOPPED, "stopped"),
            counted(TaskState.COULD_NOT, "couldn't be done"),
        ).joinToString(" · ")
    }
}
