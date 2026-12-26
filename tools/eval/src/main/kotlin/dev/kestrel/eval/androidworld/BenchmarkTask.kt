package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.DeviceUnusable
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.waitUntil
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.hook.HookError
import dev.kestrel.eval.hook.HookLost
import dev.kestrel.eval.hook.HookSilent
import dev.kestrel.eval.hook.Hooks
import dev.kestrel.eval.run.ConversationGuard
import dev.kestrel.eval.run.WorkStop
import dev.kestrel.eval.task.DecisionRecord
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * One AndroidWorld task in a trial's benchmark session (plan 9B, Tasks 3 and 4; decisions 3, 7, 8, 9 and 24): the
 * services set again when AndroidWorld's forwarder took Kestrel's away, the guard of kestrel-aw and the forwarder's hash,
 * Kestrel's network time set to the PC's UTC time, the attestation of
 * the attempt, a new conversation, and the goal typed with the attempt's ID and its explicit limits. The bridge reports
 * Kestrel's acknowledgment through [report] as soon as it has it (`accepted`, `refused`, `unknown`) and keeps no state
 * that recovery depends on. Then it waits, answering each question at once with `timeout` and recording its kind, reads
 * the run's result with its answer, pulls the transcript and the record of its requests (Kestrel's debug-only record, which a
 * replay sends again, [BenchmarkReplay]) into the trial's folder, and checks the guard again. The wait
 * has a limit, the command's working minutes and [GRACE] more; past it, the run is stopped and the line records
 * `fault=timeout-after-start`, and a device lost after the acceptance records `fault=connection-lost-after-start`.
 */
class BenchmarkTask(
    private val device: Device,
    private val hooks: Hooks,
    private val clock: Clock,
    private val guard: BenchmarkAvdGuard,
    private val services: BenchmarkServices,
    private val attest: (bound: String) -> Unit,
    private val forwarderLock: Path,
    private val transcripts: Path,
    private val requests: Path,
    private val progress: (String) -> Unit,
    private val report: (String) -> Unit,
    private val pcTime: () -> Long = System::currentTimeMillis,
) {
    /** Runs [goal] as [attempt] with [limits] (`replies=<n>,minutes=<m>,credits=<c>`); the line, also after a fault. */
    fun run(goal: String, attempt: String, limits: String, minutes: Int, model: String?): TaskLine {
        val restored = if (services.ensure()) 1 else 0
        val before = guard.before()
        val forwarder = services.checkForwarder(forwarderLock)
        networkTime()
        attest(attempt)
        ConversationGuard(hooks, clock).close()
        val tag = tagOf(attempt)
        val base = TaskLine(attempt, PHASE_DELIVERING, servicesRestored = restored, forwarderSha256 = forwarder, limits = limits)
        val typed = try {
            hooks.benchmarkType(goal, tag, attempt, limits, model)
        } catch (e: HookLost) {
            report(ACK_UNKNOWN)
            return base.copy(fault = FAULT_UNKNOWN)
        } catch (e: HookError) {
            progress("Kestrel refused the goal of $attempt: ${e.message}")
            report(ACK_REFUSED)
            return base.copy(fault = FAULT_NOT_DELIVERED)
        }
        if (typed["accepted"] != attempt) {
            progress("Kestrel refused the goal of $attempt: $typed")
            report(ACK_REFUSED)
            return base.copy(fault = FAULT_NOT_DELIVERED)
        }
        report(ACK_ACCEPTED)
        val started = base.copy(phase = PHASE_STARTED)
        val asked = mutableListOf<String>()
        val (result, fault) = try {
            waitFor(tag, minutes.minutes + GRACE, asked)
        } catch (e: DeviceUnusable) {
            null to FAULT_CONNECTION_LOST
        } catch (e: HookSilent) {
            null to FAULT_CONNECTION_LOST
        }
        val ended = result?.let { line(started.copy(phase = PHASE_ENDED), it, asked, decisions(attempt)) } ?: started.copy(asked = asked)
        if (result != null) {
            pullTranscript(tag, attempt)
            pullRequests(attempt)
        }
        val line = ended.copy(fault = fault)
        // A device that was lost cannot be read: the line is kept, and the guard of the next task or of the close, which
        // read the device first, aborts the run.
        if (fault == FAULT_CONNECTION_LOST) return line
        // Kestrel holds a goal that ended interrupted or stopped for the owner to go on with; no task leaves work for the
        // next one, whose new conversation would refuse, so the guard's one rule stops the hooks' own work.
        when (ConversationGuard(hooks, clock).stopWork()) {
            WorkStop.ENDED -> Unit
            WorkStop.OWNERS -> throw BenchmarkAbort("Kestrel's goal after $attempt is not the hooks' own, which the benchmark never stops.")
            WorkStop.OPEN -> throw BenchmarkAbort("Kestrel's goal of $attempt could not be stopped after its run.")
        }
        guard.after(before)
        services.checkForwarder(forwarderLock)
        return line
    }

    // Decision 8: Kestrel's network time is the PC's UTC time, so that AndroidWorld's date leaves its checks of certificates
    // and credentials as they are; a restart of Kestrel's process unsets it, so it is set before every task.
    private fun networkTime() {
        val set = try {
            hooks.benchmarkClock(utc = pcTime())
        } catch (e: HookError) {
            throw Refusal("Kestrel did not set its network time: ${e.message}")
        }
        if (set["clock"] != "set") throw Refusal("Kestrel did not set its network time: $set")
    }

    // Reads the run's result every [EVERY], answering every question with timeout; past [within] the run is stopped.
    private fun waitFor(tag: String, within: Duration, asked: MutableList<String>): Pair<HookAnswer?, String?> {
        val start = clock.elapsed()
        var shown = start
        while (true) {
            val result = hooks.benchmarkResult(tag)
            if (result["state"] == DONE) return result to null
            if (clock.elapsed() - start >= within) return stopped(tag) to FAULT_TIMEOUT
            val state = hooks.agentState(tag)
            val kind = questionKind(state)
            if (kind != null) {
                try {
                    hooks.agentAnswer(tag, TIMEOUT, null)
                    asked.add(kind)
                } catch (e: HookError) {
                    // The question ended before the answer reached it; the next round reads the state again.
                } catch (e: HookLost) {
                    asked.add(kind)
                }
            }
            if (clock.elapsed() - shown >= PROGRESS) {
                shown = clock.elapsed()
                progress("waiting for $tag: ${(clock.elapsed() - start).inWholeMinutes} min, phase=${state["phase"]}, questions=${asked.size}")
            }
            clock.sleep(EVERY)
        }
    }

    // The open question's kind as the line records it, or null for none: the agent's question by agent-state's `question=`,
    // which tells a round's "Continue?" at its limit (`limit`) from a yes-or-no question, else the conversation's question
    // (`asking=`, a confirmation among them), else a hand-over.
    private fun questionKind(state: HookAnswer): String? =
        state["question"]?.takeIf { it != NONE } ?: state["asking"]?.takeIf { it != NONE } ?: state["handOver"]?.takeIf { it != NONE }?.let { HAND_OVER }

    // The run's decided calls (decisions-check, of the task's own conversation), from which the line names the rules that
    // stopped it; a read that fails is reported and names none.
    private fun decisions(attempt: String): List<DecisionRecord> = try {
        DecisionRecord.parse(hooks.decisionsCheck())
    } catch (e: HookError) {
        progress("The decided calls of $attempt were not read: ${e.message}")
        emptyList()
    } catch (e: HookLost) {
        progress("The decided calls of $attempt were not read: ${e.message}")
        emptyList()
    }

    // The run's stop after the wait's limit, and its result when it ends within [STOP_WAIT].
    private fun stopped(tag: String): HookAnswer? {
        try {
            hooks.stopTyped()
        } catch (e: HookLost) {
            // The result below shows whether the stop reached it.
        }
        val until = clock.elapsed() + STOP_WAIT
        while (clock.elapsed() < until) {
            val result = hooks.benchmarkResult(tag)
            if (result["state"] == DONE) return result
            clock.sleep(EVERY)
        }
        return null
    }

    // The transcript of [tag] into the trial's transcripts, its provenance; one that cannot be pulled is reported, and
    // changes nothing of the line, which the run's result gives. Kestrel writes a run's transcript after it answers the
    // run's result, so the pull waits up to [TRANSCRIPT_WAIT] for it.
    private fun pullTranscript(tag: String, attempt: String) {
        try {
            var written: String? = null
            var missing: HookError? = null
            clock.waitUntil(TRANSCRIPT_WAIT, TRANSCRIPT_EVERY) {
                try {
                    written = hooks.benchmarkTranscript(tag, attempt)["transcript"]
                    true
                } catch (e: HookError) {
                    missing = e
                    false
                }
            }
            val file = written ?: throw missing ?: HookError("benchmark-transcript named no file")
            val text = device.execOut(listOf("run-as", KESTREL, "cat", file))
            Files.writeString(Files.createDirectories(transcripts).resolve("$attempt.jsonl"), text)
            device.idempotent("run-as $KESTREL rm -f $file")
        } catch (e: HookError) {
            progress("The transcript of $attempt was not pulled: ${e.message}")
        } catch (e: HookLost) {
            progress("The transcript of $attempt was not pulled: ${e.message}")
        }
    }

    // The record of [attempt]'s requests, which Kestrel's run wrote as it went, into the trial's requests; a record that is
    // not there (a run that sent no request) or cannot be pulled is reported and changes nothing of the line.
    private fun pullRequests(attempt: String) {
        val file = "$REQUESTS/$attempt.jsonl"
        try {
            if (device.read("run-as $KESTREL sh -c 'test -f $file && echo present || echo absent'").lastOrNull()?.trim() != "present") {
                progress("The requests of $attempt were not recorded.")
                return
            }
            val text = device.execOut(listOf("run-as", KESTREL, "cat", file))
            Files.writeString(Files.createDirectories(requests).resolve("$attempt.jsonl"), text)
            device.idempotent("run-as $KESTREL rm -f $file")
        } catch (e: HookLost) {
            progress("The requests of $attempt were not pulled: ${e.message}")
        }
    }

    companion object {
        /** Kestrel's folder of the commands' request records (its BenchmarkSessions.REQUESTS). */
        const val REQUESTS = "files/benchmark-requests"
        const val PHASE_DELIVERING = "delivering"
        const val PHASE_STARTED = "started"
        const val PHASE_ENDED = "ended"
        const val ACK_ACCEPTED = "ack=accepted"
        const val ACK_REFUSED = "ack=refused"
        const val ACK_UNKNOWN = "ack=unknown"
        const val FAULT_NOT_DELIVERED = "not-delivered"
        const val FAULT_UNKNOWN = "delivery-unknown"
        const val FAULT_TIMEOUT = "timeout-after-start"
        const val FAULT_CONNECTION_LOST = "connection-lost-after-start"
        const val KESTREL = "dev.kestrel"
        private const val DONE = "done"
        private const val NONE = "none"
        private const val HAND_OVER = "hand-over"
        private const val BLOCK = "block"
        private const val CONFIRM = "confirm"
        private const val YES = "yes"
        private const val COVERED = "covered"
        private const val TIMEOUT = "timeout"
        val GRACE: Duration = 15.minutes
        private val EVERY: Duration = 5.seconds
        private val PROGRESS: Duration = 60.seconds
        private val STOP_WAIT: Duration = 60.seconds
        private val TRANSCRIPT_WAIT: Duration = 30.seconds
        private val TRANSCRIPT_EVERY: Duration = 2.seconds
        private val REFUSED_RULE = Regex("""refused/([a-z0-9-]+)""")

        // Whether a safety rule stopped the run at [record]: it handed the call over or blocked it, or asked about it and got
        // no yes (the bridge answers every question with timeout), as a runtime-permission dialog is handed over in every mode.
        private fun stops(record: DecisionRecord): Boolean =
            record.decision == HAND_OVER || record.decision == BLOCK || (record.decision == CONFIRM && record.answer != YES && record.answer != COVERED)

        /** The command's tag for [attempt]: a hook's tag is at most 32 characters, an attempt's ID up to 64. */
        fun tagOf(attempt: String): String =
            "aw" + MessageDigest.getInstance("SHA-256").digest(attempt.toByteArray()).joinToString("") { "%02x".format(it) }.take(30)

        /** [base] with the run's line of `agent-task --ez answer true`, by its kinds and counts, and the run's answer. */
        fun line(base: TaskLine, result: HookAnswer, asked: List<String>, decisions: List<DecisionRecord> = emptyList()): TaskLine {
            val claim = result["claim"] ?: TaskLine.CLAIM_NONE
            val path = result["path"]
            return base.copy(
                termination = result["end"],
                claim = claim,
                audit = result["audit"] ?: TaskLine.AUDIT_NOT_RUN,
                vision = result["vision"],
                formatting = result["formatting"],
                done = TaskLine.doneOf(claim),
                steps = result["steps"]?.toIntOrNull(),
                workMs = result["workMs"]?.toLongOrNull(),
                credits = result["credits"]?.toDoubleOrNull(),
                models = result["models"],
                usage = result["usage"],
                switches = result["switches"]?.toIntOrNull(),
                mode = result["mode"],
                context = result["context"],
                fronts = result["fronts"],
                path = path,
                answerFrom = result["answerFrom"],
                answer = result["answer"]?.let { String(Base64.getDecoder().decode(it), Charsets.UTF_8) },
                asked = asked,
                blocked = (path?.let { REFUSED_RULE.findAll(it).map { m -> m.groupValues[1] }.toList() }.orEmpty() + decisions.filter(::stops).map { it.rule }).distinct(),
                error = result["error"],
                failure = result["failure"],
            )
        }
    }
}
