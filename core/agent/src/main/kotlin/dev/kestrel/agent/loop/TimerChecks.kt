package dev.kestrel.agent.loop

import dev.kestrel.agent.DataResultText
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.loop.clock.ClockApps
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.CheckedLaunch
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.TimerNotice
import dev.kestrel.agent.tools.AgentCall
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant

/** A launch is a request, not a receipt. Only a new countdown can prove it, and only while that countdown lasts. */
internal class TimerChecks(private val run: TaskRun) {
    private class Receipt(val notice: TimerNotice, val due: Long, val expires: Long)

    private val receipts = mutableMapOf<String, MutableList<Receipt>>()
    private val clock = run.ports.clock
    val hasTimers: Boolean get() = receipts.isNotEmpty()

    suspend fun start(call: AgentCall.SetTimer, launch: CheckedLaunch): Done {
        val app = launch.target
        val before = app?.let { read(it) }
        val sent = wall()
        val elapsed = clock.elapsedMillis()
        val opened = run.changing("asked the clock to set a timer", ActionOutcome::done) { run.launches.open(launch) }
        if (!opened.done) return Done(call.tool, Outcome.Failed(opened.reason ?: DataSteps.NOT_OPENED), detail = "${call.seconds} s")
        val line = if (run.ports.clockPolicy != null && opened.untouched) {
            // The phone evaluation records the intent instead of sending it (plan 9C, decision 19).
            "The evaluation recorded a ${call.seconds} s timer request. No timer was started."
        } else {
            if (app == null || before == null) unverified()
            val receipt = withTimeoutOrNull(WAIT_MILLIS) { await(app, before, sent, elapsed, call.seconds) } ?: unverified()
            receipts.getOrPut(app) { mutableListOf() } += receipt
            "A new ${call.seconds} s timer is running."
        }
        val data = DataResult.Ok(listOf(DataLine(line, emptyList())))
        return Done(call.tool, Outcome.DataOk(1), detail = "${call.seconds} s", data = DataResultText.of(data, run.redactor, run.quoting))
    }

    private suspend fun await(app: String, before: List<TimerNotice>, sent: Long, elapsed: Long, seconds: Int): Receipt? {
        val reader = ClockApps.of(app)?.app
        val zone = clock.now().zone
        fun deadline(notice: TimerNotice): Long? = notice.due ?: notice.sortKey?.let {
            reader?.timerDeadline(it, Instant.ofEpochMilli(notice.posted).atZone(zone), seconds)
        }
        val keys = before.map { it.key }.toSet()
        val deadlines = before.mapNotNull(::deadline).toSet()
        while (true) {
            val current = read(app) ?: return null
            val now = wall()
            val fresh = current.mapNotNull { notice ->
                if (notice.key in keys || notice.posted !in sent..now) return@mapNotNull null
                val due = deadline(notice) ?: return@mapNotNull null
                if (due <= now || due in deadlines) return@mapNotNull null
                val started = due - seconds * 1000L
                // The clock starts after dispatch and posts after starting. A whole second of slack could accept a shorter timer.
                if (started !in sent..notice.posted || notice.posted - started >= 1000) return@mapNotNull null
                Receipt(notice, due, elapsed + (due - sent))
            }
            if (fresh.isNotEmpty()) return fresh.singleOrNull()
            delay(POLL_MILLIS)
        }
    }

    suspend fun checkRunning() {
        for ((app, expected) in receipts) {
            val current = read(app) ?: unverified()
            val now = wall()
            val elapsed = clock.elapsedMillis()
            if (expected.any { it.notice !in current || it.due <= now || it.expires <= elapsed }) unverified()
        }
    }

    private suspend fun read(app: String): List<TimerNotice>? =
        withTimeoutOrNull(WAIT_MILLIS) { run.advisory("timer", null) { run.ports.data.timerNotices(app) } }

    private fun wall(): Long = clock.now().toInstant().toEpochMilli()

    private fun unverified(): Nothing =
        throw Ended(EndReason.UNVERIFIED, RunCourse.OUTSIDE, detail = WARNING)

    companion object {
        const val WARNING = "I couldn't check that the new timer is running. Please check the clock."
        private const val WAIT_MILLIS = 3_000L
        private const val POLL_MILLIS = 100L
    }
}
