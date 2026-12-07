package dev.kestrel.eval.run

import dev.kestrel.eval.config.Redactions
import java.io.PrintStream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * The progress of a long wait (plan 8I, change 15): a line every [EVERY] while a run waits for its task's end, so that an
 * operator and the watchdog see the series move, and the series' running AI Credits. The line holds the task's name, the
 * run's number, the whole minutes of the wait and the credits only ([text]).
 */
interface Progress {
    fun tick(task: String, run: Int, waited: Duration, credits: Double?)

    companion object {
        val EVERY: Duration = 2.minutes

        /** The progress line: `progress task=<name> run=<n> minutes=<whole minutes> credits=<n.nn|none>`. */
        fun text(task: String, run: Int, waited: Duration, credits: Double?): String =
            "progress task=$task run=$run minutes=${waited.inWholeMinutes} credits=${credits?.let(CreditBudget::format) ?: "none"}"
    }
}

/** Where :tools:eval reports: the run lines and its own sentences, warnings, which never hold screen text, and progress. */
interface Console : Progress {
    fun line(text: String)

    /** A warning, whose text [Redactions.forConsole] has cleaned. */
    fun warn(text: String)

    override fun tick(task: String, run: Int, waited: Duration, credits: Double?) = line(Progress.text(task, run, waited, credits))
}

/** [Console] on a stream; a warning keeps only what [Redactions] lets through. Both threads of a stop may print. */
class PrintConsole(private val out: PrintStream, private val redactions: Redactions) : Console {
    override fun line(text: String) = synchronized(this) { out.println(text) }

    override fun warn(text: String) = synchronized(this) { out.println("WARNING: ${redactions.forConsole(text)}") }
}
