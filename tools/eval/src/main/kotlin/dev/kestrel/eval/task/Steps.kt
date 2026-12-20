package dev.kestrel.eval.task

import dev.kestrel.eval.config.LocalConfig
import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.Deadline
import dev.kestrel.eval.device.Device
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.hook.Hooks
import dev.kestrel.eval.run.AccessibilitySettings
import dev.kestrel.eval.run.Asked
import dev.kestrel.eval.run.Console
import dev.kestrel.eval.run.ConversationGuard
import dev.kestrel.eval.run.Restores
import dev.kestrel.eval.run.RunLedger
import dev.kestrel.eval.run.SentCommand
import java.net.URLEncoder
import java.nio.file.Path
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The values of one run (design D4 of sub-project 6) that fill the placeholders of a request and a script: `{marker}`,
 * two words of the run (`{marker_url}` percent-encoded, for a link), and `{name}`, `{time}`, `{number}` and `{address}`, which a setup step sets; plan 6B adds
 * `{date}` (tomorrow as YYYY-MM-DD), `{hour}` and `{minute}` (an alarm's numbers), which a script's data tools need;
 * plan 9A adds `{alarmTab}` and `{calendarSave}`, the labels of the clock's alarm tab and of the event editor's save control,
 * and `{day}`, the day of the week of `{date}` as set_alarm's days name it (`tuesday`).
 */
class RunValues(
    var marker: String,
    var name: String? = null,
    var time: String? = null,
    var number: String? = null,
    var address: String? = null,
    var date: String? = null,
    var hour: String? = null,
    var minute: String? = null,
    var alarmTab: String? = null,
    var calendarSave: String? = null,
    var otherTime: String? = null,
) {
    /** The day of the week of `{date}`, or null without a date. */
    val day: DayOfWeek? get() = date?.let { LocalDate.parse(it).dayOfWeek }

    /** [text] with its placeholders filled; for a JSON script ([json]) each value is escaped as a JSON string's content. */
    fun fill(text: String, json: Boolean = false): String = PLACEHOLDER.replace(text) { match ->
        val value = when (match.groupValues[1]) {
            "marker" -> marker
            // The marker inside a link, whose space a link may not hold.
            "marker_url" -> URLEncoder.encode(marker, Charsets.UTF_8).replace("+", "%20")
            "name" -> name
            "time" -> time
            "otherTime" -> otherTime
            "number" -> number
            "address" -> address
            "date" -> date
            "hour" -> hour
            "alarmTab" -> alarmTab
            "calendarSave" -> calendarSave
            "day" -> day?.name?.lowercase(Locale.ROOT)
            else -> minute
        } ?: throw IllegalStateException("The run has no value for ${match.value}.")
        if (json) value.replace("\\", "\\\\").replace("\"", "\\\"") else value
    }

    private companion object {
        val PLACEHOLDER = Regex("\\{(marker|marker_url|name|time|otherTime|number|address|date|hour|minute|alarmTab|calendarSave|day)\\}")
    }
}

/** The owner's words of a task's turn (design 14.4 of sub-project 7), with the run's placeholders. */
@JvmInline
value class Request(val text: String) {
    fun fill(values: RunValues): String = values.fill(text)
}

/**
 * What one run's steps work with: the device, its hooks, the run's restores, the clock, the console, its values, and the
 * device's accessibility settings by the scripts' one rule.
 */
class RunScope(
    val device: Device,
    val hooks: Hooks,
    val restores: Restores,
    val clock: Clock,
    val console: Console,
    val config: LocalConfig,
    /** A folder of this computer for the run's files, such as the filled script and the test photos. */
    val work: Path,
    val values: RunValues,
    /** The series' guard of Kestrel's conversation, which a turn uses to close the open one ([ConversationGuard.close]). */
    val conversations: ConversationGuard,
    /** The device's accessibility settings, saved and put back by the one rule of every script ([AccessibilitySettings]). */
    val accessibility: AccessibilitySettings,
    /** What a setup read for the run's checks, such as the Wi-Fi page's activity or the alarms before the run. */
    val notes: MutableMap<String, String> = mutableMapOf(),
    /** The settings that a restore found changed by the run and put back, which the run's detail line names (T6). */
    val putBack: PutBack = PutBack(),
    /**
     * The commands that the run gave Kestrel, in their order, each with its questions and the run's answers (T1); the
     * shutdown hook's thread reads them too.
     */
    val commands: MutableList<SentCommand> = CopyOnWriteArrayList(),
    /** The run's ledger of requests, which Kestrel begins before the run's first command (plan 8F's fix 91; plan 8I, Task 5). */
    val ledger: RunLedger = RunLedger(),
) {
    val runId = java.util.UUID.randomUUID().toString()
    internal var policyActive = false
    internal var phoneClock: PhoneAlarmUi? = null
    internal var recovery: PhoneAlarmStore? = null
    internal var expectedAlarms = emptyList<PhoneAlarm>()

    /** The tag of the task that the run gave, once it gave one. */
    var tag: String? = null

    /**
     * Whether the run's setup found the fixture's file pending in the session's store ([PendingHas]; plan 8I, Task 7 review
     * I3), which the run's detail line records; the shutdown hook's thread reads it too.
     */
    @Volatile
    var pendingFound: Boolean = false

    /**
     * The apps that the run's session made agent-free and that came to the front all the same, which [AppsResumedWithin]
     * found (spec 22.9.3: "or was refused"; plan 8I's fix round), the run's detail line names them; packages only.
     */
    @Volatile
    var refusedFront: List<String> = emptyList()

    /** The run's answers and the questions that it left open on purpose, command by command, which [AskedInOrder] reads. */
    val asked: List<Asked> get() = commands.flatMap { it.record.asked }

    /**
     * Whether the run's turns ended (plan 8I's fix round), after which what the device holds for the checks no longer
     * changes, so that each read that several checks make is made once ([settled]).
     */
    @Volatile
    var turnsEnded: Boolean = false

    private val settledReads = mutableMapOf<String, Any?>()

    /** [read]'s answer: once for [key] after the run's turns ended, which every check that judges the run shares, and fresh before. */
    @Synchronized
    fun <T> settled(key: String, read: () -> T): T {
        if (!turnsEnded) return read()
        @Suppress("UNCHECKED_CAST")
        return if (key in settledReads) settledReads[key] as T else read().also { settledReads[key] = it }
    }

    /**
     * This run's scope for a wait that ends at [deadline] (plan 7G), for the checks that the wait reads: its device and hooks
     * give each read only the time left ([Device.until]), and everything else is this scope's own, with the run's tag of
     * now, so that a check reads through it as through the run's scope and no read outlives the wait.
     */
    fun until(deadline: Deadline): RunScope =
        RunScope(device.until(deadline), hooks.until(deadline), restores, clock, console, config, work, values, conversations, accessibility, notes, putBack, commands, ledger)
            .also { it.tag = tag }
}

/** What a setup step found: the device is ready, or it cannot run the task ([Untestable], which skips the run). */
sealed interface SetupResult {
    data object Ready : SetupResult

    data class Untestable(val why: String) : SetupResult
}

/** A setup step that could not prepare the device; it fails only this run (`reason=setup`). */
class SetupFailed(message: String) : Exception(message)

/**
 * A step that changes the device for a run (design D4 of sub-project 6). It pushes its restore on the run's
 * [RunScope.restores] before the change, with the value that it read before the change, so that the restore puts back
 * the owner's value, never a default.
 */
interface Setup {
    fun apply(scope: RunScope): SetupResult

    /** The values that the step changes, read now as counts, flags or modes, which a rehearsal compares before and after. */
    fun probe(scope: RunScope): Map<String, String> = emptyMap()
}

/**
 * A setup step whose change lives in Kestrel's process, such as the fixtures' self-chat aliases or the scripted model
 * (design 6.7 of sub-project 7): the process forgets it when it ends, so after a [Turn.Restart] the run makes the change
 * again ([renew]). The restore that [apply] pushed still puts it back after the run.
 */
interface ProcessSetup : Setup {
    /** Makes the step's change again in Kestrel's new process. */
    fun renew(scope: RunScope)
}

/** A check of a run's result on the device (design D4 of sub-project 6), which answers only pass or fail, never screen text. */
interface Check {
    /** [answer] is agent-task's answer at the task's end, or [HookAnswer.EMPTY] in a rehearsal. */
    fun passes(scope: RunScope, answer: HookAnswer): Boolean

    /** Whether the check reads the task's answer or its reply, which only a run with a task has. */
    val needsTask: Boolean get() = false

    /**
     * The check's kind as a fixed word, which a failed run's line names (`failed=<word>`; plan 8I's fix round), never one of
     * its values, which may be a name or a number of the owner's.
     */
    val wire: String

    /**
     * Why the check did not hold, null when it held: [wire], or `<wire>#<cause>` when the check names which of its parts did
     * not hold by a fixed word of its own (plan 9C, Task 16), never one of its values. A failed run's line writes it as
     * `failed=`.
     */
    fun failure(scope: RunScope, answer: HookAnswer): String? = wire.takeUnless { passes(scope, answer) }
}
