package dev.kestrel.eval.run

import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.DeviceCommandFailed
import dev.kestrel.eval.device.Dumps
import java.nio.file.Files
import java.nio.file.Path
import java.time.format.DateTimeFormatter

/**
 * The evidence of a run that ended KESTREL_ERROR (gate 8H): Kestrel's own error lines from the run's start, saved to a
 * file of the run's results folder, `kestrel-error-<task>-run<n>-<yyyyMMdd-HHmmss>.txt`, so that a failure that does not
 * come back keeps its cause. The runner reads them right after the run's end, before its restores, because logcat's
 * buffers on a test AVD can turn over within minutes.
 *
 * What it reads: logcat's main and crash buffers since the run's start by the device's clock ([mark]), only the entries of
 * Kestrel's UID (logcat's `--uid`, from `dumpsys package dev.kestrel`) and only of the tags `Kestrel`, Kestrel's own log
 * tag, at W and above, `AndroidRuntime` at E (an uncaught exception) and `libc` at F (a native crash). What it keeps is
 * [ErrorLines]' rule: stack frames and the class names of thrown errors, never other text, so the file holds no screen
 * text, prompt or value of the owner's, also when an error's message would.
 */
class ErrorEvidence(private val device: Device, private val folder: Path, private val clock: Clock) {
    /** The device's clock now, in whole seconds since the epoch, as the start of a run's evidence; null when it cannot be read. */
    fun mark(): Long? = quietly { device.read("date +%s") }?.singleOrNull()?.trim()?.toLongOrNull()

    /** Saves the kept error lines of run [number] of [task] since [since] ([mark]; the buffers' start when null) and returns the file. */
    fun save(task: String, number: Int, since: Long?): Path {
        val uid = Dumps.userId(device.read("dumpsys package $PACKAGE")) ?: throw DeviceCommandFailed("Kestrel's UID is not known on ${device.serial}.")
        val from = since?.let { "-t $it.000 " }.orEmpty()
        val kept = ErrorLines.keep(device.read("logcat -d -v epoch -b main,crash $from--uid=$uid $FILTER"))
        val header = listOf(
            "# Kestrel's error lines of $task, run $number, which ended $KESTREL_ERROR, from logcat on ${device.serial}",
            "# since: ${since?.let { "$it (the device's clock at the run's start)" } ?: "the buffers' start (the run's start could not be read)"}",
            "# read: the main and crash buffers, Kestrel's UID only, the tags Kestrel (W and above), AndroidRuntime (E) and libc (F)",
            "# kept: stack frames, '... n more' and the class names of thrown errors; every other text is left out as ${ErrorLines.LEFT_OUT}",
        )
        Files.createDirectories(folder)
        val file = folder.resolve("kestrel-error-$task-run$number-${clock.now().format(STAMP)}.txt")
        Files.write(file, header + kept.ifEmpty { listOf("# no error line of Kestrel's was found") })
        return file
    }

    companion object {
        /** The end of a run that Kestrel's own failure ended, by agent-task's word for it. */
        const val KESTREL_ERROR = "KESTREL_ERROR"

        private const val PACKAGE = "dev.kestrel"
        private const val FILTER = "Kestrel:W AndroidRuntime:E libc:F '*:S'"
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    }
}

/**
 * The one rule of what an error line of Kestrel's keeps (gate 8H): of logcat's lines in `-v epoch`, only the entries of the
 * tags `Kestrel`, `AndroidRuntime` and `libc` at W and above, each with its time, process, thread, level and tag, and of its
 * text only
 * - a stack frame, `at <class>.<method>(<file>:<line>)`, as it is;
 * - `... n more`;
 * - the class name of a thrown error at the line's start, after `Caused by: ` or `Suppressed: `, or after Kestrel's
 *   `failed: ` (`AppGraph`'s report of a handled failure), without the message that follows it;
 * - `FATAL EXCEPTION`, without the thread's name, and `Process: <name>`, without the PID.
 * Every other text becomes [LEFT_OUT], and every other line goes, so that no screen text, prompt or value of the owner's
 * that an error's message or another app's line holds reaches the file.
 */
internal object ErrorLines {
    const val LEFT_OUT = "[left out]"

    private val TAGS = setOf("Kestrel", "AndroidRuntime", "libc")
    private val LEVELS = setOf("W", "E", "F")
    private const val CLASS = "(?:[a-z_][a-z0-9_]*\\.)+[A-Z][A-Za-z0-9_$]*"
    private val ENTRY = Regex("""^\s*(\d+\.\d+)\s+(\d+)\s+(\d+)\s+([VDIWEF])\s+(\S+?)\s*: ?(.*)$""")
    private val FRAME = Regex("""^\s*at ((?:[\w$]+\.)+[\w$<>-]+)\(([\w$.-]+(?::\d+)?|Unknown Source(?::\d+)?|Native Method)\)$""")
    private val MORE = Regex("""^\s*\.\.\. (\d+) more$""")
    private val THROWN = Regex("""^\s*(Caused by: |Suppressed: )?($CLASS)(?::.*)?$""")
    private val FAILED = Regex("""^.*\bfailed: ($CLASS)$""")
    private val FATAL = Regex("""^FATAL EXCEPTION: .*$""")
    private val PROCESS = Regex("""^Process: ([\w.:]+), PID: \d+$""")

    fun keep(lines: List<String>): List<String> = lines.mapNotNull { line ->
        val entry = ENTRY.matchEntire(line) ?: return@mapNotNull null
        val (time, pid, tid, level, tag, text) = entry.destructured
        if (tag !in TAGS || level !in LEVELS) return@mapNotNull null
        "$time $pid $tid $level $tag: ${reduce(text)}"
    }

    private fun reduce(text: String): String {
        FRAME.matchEntire(text)?.let { return "    at ${it.groupValues[1]}(${it.groupValues[2]})" }
        MORE.matchEntire(text)?.let { return "    ... ${it.groupValues[1]} more" }
        THROWN.matchEntire(text)?.let { return it.groupValues[1] + it.groupValues[2] }
        FAILED.matchEntire(text)?.let { return "failed: ${it.groupValues[1]}" }
        if (FATAL.matches(text)) return "FATAL EXCEPTION"
        PROCESS.matchEntire(text)?.let { return "Process: ${it.groupValues[1]}" }
        return LEFT_OUT
    }
}
