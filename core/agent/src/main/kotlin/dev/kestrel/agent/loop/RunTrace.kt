package dev.kestrel.agent.loop

import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.GoalPort
import dev.kestrel.agent.goal.TraceEntry
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.port.AppsPort
import dev.kestrel.agent.port.TaskLog
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import kotlinx.coroutines.CancellationException

/**
 * What a run tells the goal around it (plan 7A; design 8.1 of sub-project 7), as it happens: the request, the dialogue
 * (through [TracingOwner]), each data tool's result, each app that a step acted in or opened whenever the run comes to it
 * from another app, each new ledger line, and the name of each skill or instructions file that `skill` loaded (plan 8F).
 * Every text is in its record's form, redacted once and with each vault value as its kind's words, so that no record holds
 * a placeholder (design 7.1), and without datamarking's marks ([quoting]): a later command marks the record by its own
 * setting, and the search and the transcript read it (design D13 of sub-project 6). A failure of the goal's store is
 * logged by its class through [log] and never ends the task.
 */
internal class RunTrace(
    private val goal: GoalPort,
    private val apps: AppsPort,
    private val vault: Vault,
    private val redactor: Redactor,
    private val quoting: Quoting,
    private val log: suspend (TaskLog.Kind, String) -> Unit,
) {
    // The app that the record names last, and how many of the ledger's lines it holds.
    private var lastApp: String? = null
    private var tracedLines = 0

    // The names that the record learned as loaded in this run.
    private val loadedNames = mutableSetOf<String>()

    /** Step [step] starts (design 10.5 of sub-project 7). */
    suspend fun stepStarted(step: Int) = guarded { goal.stepStarted(step) }

    /** What the step does, once Android took its action ([Doing]), in its record's form, so that no vault value is shown or said. */
    suspend fun doing(text: String) = guarded { goal.doing(recordText(text)) }

    /** The owner's request of a run that is no resume, as the task message carries it, redacted once. */
    suspend fun requested(request: Redacted) = traced(TraceEntry.Requested(vault.spoken(request.text)))

    /**
     * The run is about to type a vault value (plan 8E): the goal's record takes the mark that no round of the goal learns a
     * route, before the typing. Its save is attempted like every other entry's; a failure is logged by its class and never
     * ends the task, and the mark still holds in this process, because the goal sets it before it saves the record.
     */
    suspend fun secretTyped() = traced(TraceEntry.SecretTyped)

    /** The run is about to use a web tool (D55), which the goal's record keeps as it keeps [secretTyped]'s mark. */
    suspend fun webUsed() = traced(TraceEntry.WebUsed)

    suspend fun screenWaitUsed() = traced(TraceEntry.ScreenWaitUsed)

    /** The run did something that can change the phone, which its goal's record keeps for the goal's later rounds and its end. */
    suspend fun changed() = traced(TraceEntry.Acted)

    /**
     * The run's context holds the skill that the owner started the command with by its `/` (spec 22.6.3; plan 8F): the
     * record keeps that it started, so that later commands' records never call a `/name` that started nothing a skill.
     */
    suspend fun skillStarted() = traced(TraceEntry.SkillStarted)

    /** What Kestrel said: a `say`, a hand-over's sentence or a permission request's reason. */
    suspend fun said(text: String) = traced(TraceEntry.Said(recordText(text)))

    /** A wait for a time of the owner's ended. */
    suspend fun waited(text: String) = traced(TraceEntry.Waited(text))

    /** A question or a confirmation that Kestrel asks now. */
    suspend fun asked(text: String) = traced(TraceEntry.Asked(recordText(text)))

    /** The owner's answer: his words, a number, yes or no. */
    suspend fun answered(text: String) = traced(TraceEntry.Answered(recordText(text)))

    /** A data tool's [result] of step [step] with its [items], as the model saw it, already redacted and quoted, without marks. */
    suspend fun data(tool: String, step: Int, result: Redacted, items: Int) =
        traced(TraceEntry.Data(tool, step, vault.spoken(quoting.unmarked(result.text)), items))

    /**
     * `skill` loaded the skill or instructions file of [name] (spec 22.6.2; plan 8F), or a file of that skill: the record
     * learns the name once in a run, in its record's form, so that a resumed run's task message names it.
     */
    suspend fun loaded(name: String) {
        if (loadedNames.add(name)) traced(TraceEntry.Loaded(recordText(name)))
    }

    /**
     * An app that an executed step acted in or opened, traced each time that the run comes to it from another app, so that
     * the record knows the order in which the apps were last used (design 8.3 of sub-project 7). Its launcher label, which
     * the app chose, is redacted and cut as a label on the screen is.
     */
    suspend fun acted(packageName: String) {
        if (packageName == lastApp) return
        lastApp = packageName
        guarded { goal.traced(TraceEntry.AppUsed(ScreenText.cut(recordText(apps.label(packageName) ?: packageName), ScreenText.LABEL_LIMIT), packageName)) }
    }

    /** The run's [checklist] after an update that the rules accepted (design 7.2 of sub-project 7). */
    suspend fun checklist(checklist: Checklist) = guarded { goal.checklistChanged(checklist) }

    /** The ledger's [lines] that the record does not hold yet; the ledger only grows. */
    suspend fun ledger(lines: List<String>) {
        for (line in lines.drop(tracedLines)) traced(TraceEntry.Did(vault.spoken(line)))
        tracedLines = lines.size
    }

    // [text] in its record's form: redacted once, here, with each vault value as its kind's words.
    private fun recordText(text: String): String = vault.spoken(redactor.redact(text))

    private suspend fun traced(entry: TraceEntry) = guarded { goal.traced(entry) }

    // A failure of the goal's store, or of the launcher's label, never ends the task.
    private suspend fun guarded(report: suspend () -> Unit) {
        try {
            report()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TaskLog.Kind.ERROR, "goal: ${e.javaClass.name}")
        }
    }

    override fun toString(): String = "RunTrace(lastApp=${lastApp != null}, lines=$tracedLines)"
}
