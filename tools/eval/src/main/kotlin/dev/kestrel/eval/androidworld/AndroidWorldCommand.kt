package dev.kestrel.eval.androidworld

import dev.kestrel.eval.command.Command
import dev.kestrel.eval.command.Environment
import dev.kestrel.eval.command.Resume
import dev.kestrel.eval.command.Session
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.egress.PcapdroidKeys
import dev.kestrel.testavds.AvdRole
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * `androidworld <do> --device <serial> ...` (plan 9B), only on the benchmark AVD kestrel-aw ([AvdRole.BENCHMARK]); every
 * other command of the tool refuses it. `device-check` reads the device's facts ([BenchmarkDeviceCheck]) and prints them,
 * and with `--attest <open|reopen|attempt id>` sends Kestrel the attestation for that operation of `--session <id>`
 * (`new` for an open, the default), bound to the boot id and the uptime that it read in the same check. `open` and `close`
 * are a trial's ([BenchmarkOpen]), `task` one AndroidWorld task in its session ([BenchmarkTask]), and `probe` the fixed
 * probe of decision 27's B3 in a probe's folder, inside its capture, with `--frozen-date` under AndroidWorld's clock.
 * `services` sets Kestrel's service and the forwarder again (decision 9), for the platform gate after AndroidWorld's
 * controller connected, which turns Kestrel's off. `actions` appends the session's action record to the trial's
 * `actions.txt` before each close, because the uptimes that it holds are of one boot. `replay` sends one recorded request of a
 * trial's task again with the installed build's code ([BenchmarkReplay]), with no AndroidWorld and no run (plan 9B's fast loop).
 */
class AndroidWorldCommand(private val environment: Environment, private val command: Command.AndroidWorld) {
    fun execute(): Int {
        val session = Session(environment, command.device, AvdRole.BENCHMARK)
        return when (command.action) {
            Command.AndroidWorld.DEVICE_CHECK -> {
                val facts = deviceCheck(session).check()
                session.console.line("device-check=pass ${facts.line()}")
                command.attest?.let { bound ->
                    val attested = session.hooks.benchmarkAttest(command.session ?: NEW, bound, facts.bootId, facts.uptimeMillis)
                    session.console.line("attest=${attested.text}")
                }
                0
            }
            Command.AndroidWorld.EGRESS_CHECK -> {
                val judged = BenchmarkEgress.judge(environment.root.resolve(requireNotNull(command.trial)))
                for ((name, result) in judged) {
                    session.console.line("egress $name connections=${result.connections.size} failures=${result.failures.size} otherDestinations=${result.others.size}")
                }
                BenchmarkEgress.gate(judged)
                session.console.line("egress-check=pass captures=${judged.size}")
                0
            }
            Command.AndroidWorld.ATTEMPT_STATE -> {
                val answer = BenchmarkAttemptState(session.hooks) { id, bound -> attest(session, id, bound) }.of(trialSession(), requireNotNull(command.attempt))
                session.console.line("attempt=${command.attempt} state=$answer")
                0
            }
            Command.AndroidWorld.QUIESCE -> {
                val quiet = BenchmarkQuiesce(session.hooks, environment.clock, BridgeJobs.Local).quiesce(trialSession(), requireNotNull(command.attempt), command.bridgeJob)
                session.console.line("attempt=${command.attempt} quiet=yes uptimeMs=$quiet")
                0
            }
            Command.AndroidWorld.OPEN -> {
                val opened = opening(session).open()
                session.console.line("session=$opened")
                0
            }
            Command.AndroidWorld.CLOSE -> {
                opening(session).close(command.endTrial)
                session.console.line("closed=yes endTrial=${if (command.endTrial) "yes" else "no"}")
                0
            }
            Command.AndroidWorld.TASK -> {
                val goal = Files.readString(Path.of(requireNotNull(command.goalFile))).trim()
                if (goal.isEmpty()) throw Refusal("The goal's file ${command.goalFile} is empty.")
                val line = task(session, goal, requireNotNull(command.attempt), requireNotNull(command.budget))
                Files.writeString(Path.of(requireNotNull(command.out)), TaskLine.encode(line) + "\n")
                session.console.line("task=${line.attempt} phase=${line.phase} end=${line.termination ?: "none"} claim=${line.claim} fault=${line.fault ?: "none"}")
                0
            }
            Command.AndroidWorld.PROBE -> {
                val folder = environment.root.resolve(requireNotNull(command.trial))
                if (BenchmarkManifest.read(folder).kind != BenchmarkManifest.PROBE) throw Refusal("${command.trial} is no probe's folder: its manifest's kind is not probe (plan 9B, decision 27, B2).")
                if (!capture(session).running()) throw Refusal("No egress capture runs on ${session.device.serial}: a live probe runs only inside one (plan 9B, decision 27, B1).")
                val attempt = "probe-" + environment.stamp().replace(Regex("[^A-Za-z0-9]"), "")
                val line = if (command.frozenDate) {
                    FrozenDate(session.adb, session.device).around(BenchmarkRestores(folder)) { task(session, PROBE_GOAL, attempt, PROBE_BUDGET) }
                } else {
                    task(session, PROBE_GOAL, attempt, PROBE_BUDGET)
                }
                session.console.line(TaskLine.encode(line))
                0
            }
            Command.AndroidWorld.ACTION_RECORD -> {
                val record = session.hooks.benchmarkActions(trialSession())
                val file = environment.root.resolve(requireNotNull(command.trial)).resolve(ACTIONS_FILE)
                Files.writeString(file, record.text.trim() + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                session.console.line("actions=${record["actions"]} into=$ACTIONS_FILE")
                0
            }
            Command.AndroidWorld.SERVICES -> {
                val restored = BenchmarkServices(session.device, session.hooks, environment.clock).ensure()
                session.console.line("services restored=${if (restored) 1 else 0} kestrel=bound")
                0
            }
            Command.AndroidWorld.REPLAY -> {
                BenchmarkReplay(session.device, session.hooks, environment.clock, session.console::line, environment::stamp).replay(
                    environment.root.resolve(requireNotNull(command.trial)), requireNotNull(command.task), requireNotNull(command.step),
                    command.kind ?: BenchmarkReplay.STEP, command.samples ?: 1,
                )
                0
            }
            else -> throw IllegalStateException("Arguments takes only the actions of AndroidWorld.ACTIONS")
        }
    }

    // The device check of decision 6 for the benchmark AVD that the session's guard accepted.
    private fun deviceCheck(session: Session): BenchmarkDeviceCheck = BenchmarkDeviceCheck(session.adb, requireNotNull(session.device.test.avd).name)

    // The trial's open and close, with the device's guard, its accessibility settings, its capture and its device check.
    private fun opening(session: Session): BenchmarkOpen = BenchmarkOpen(
        environment.root.resolve(requireNotNull(command.trial)), session.device, session.hooks, environment.clock, BenchmarkAvdGuard(deviceCheck(session), session.hooks),
        session.accessibility, capture(session), { deviceCheck(session).check() }, environment::stamp,
        { from, to -> Resume.kestrelChanges(environment, from, to) },
    )

    private fun capture(session: Session) =
        BenchmarkCapture(session.device, environment.clock, PcapdroidKeys(environment.root.resolve("eval").resolve("local").resolve("pcapdroid-keys.json")), ProcessCollectors)

    // One task of the trial in its session, with the manifest's model and limits for [budget] replies.
    private fun task(session: Session, goal: String, attempt: String, budget: Int): TaskLine {
        val folder = environment.root.resolve(requireNotNull(command.trial))
        val manifest = BenchmarkManifest.read(folder).kestrel
        val id = trialSession()
        return BenchmarkTask(
            session.device, session.hooks.inSession(id), environment.clock, BenchmarkAvdGuard(deviceCheck(session), session.hooks),
            BenchmarkServices(session.device, session.hooks, environment.clock), { bound -> attest(session, id, bound) },
            environment.root.resolve(BenchmarkServices.LOCK), folder.resolve(TRANSCRIPTS), folder.resolve(REQUESTS), session.console::line, session.console::line,
        ).run(goal, attempt, manifest.limits.forReplies(budget), manifest.limits.minutes, manifest.model)
    }

    // The trial's session, which its first open wrote into the trial's folder.
    private fun trialSession(): String =
        BenchmarkTrial(environment.root.resolve(requireNotNull(command.trial))).session() ?: throw Refusal("The trial's folder ${command.trial} holds no session: run androidworld open first.")

    // The device check of decision 6, and its attestation of [bound] for [id], as one check.
    private fun attest(session: Session, id: String, bound: String) {
        val facts = deviceCheck(session).check()
        val attested = session.hooks.benchmarkAttest(id, bound, facts.bootId, facts.uptimeMillis)
        if (!attested.text.startsWith("attested ")) throw Refusal("Kestrel did not take the attestation of $bound for $id: $attested.")
    }

    companion object {
        /** The session of an open's attestation, which has no session yet. */
        const val NEW = "new"

        /** The probe's one fixed task and its replies (plan 9B, Task 3). */
        const val PROBE_GOAL = "Open the Clock app."
        const val PROBE_BUDGET = 10

        /** The folder of a trial's transcripts. */
        const val TRANSCRIPTS = "transcripts"

        /** The folder of a trial's request records, one file for each attempt ([BenchmarkReplay] reads them). */
        const val REQUESTS = "requests"

        /** The trial's action records, one line for each boot of kestrel-aw, which summary.py holds against the quiet times (R3-2). */
        const val ACTIONS_FILE = "actions.txt"
    }
}
