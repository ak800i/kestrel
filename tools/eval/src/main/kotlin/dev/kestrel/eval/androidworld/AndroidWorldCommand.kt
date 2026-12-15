package dev.kestrel.eval.androidworld

import dev.kestrel.eval.command.Command
import dev.kestrel.eval.command.Environment
import dev.kestrel.eval.command.Session
import dev.kestrel.eval.device.Refusal
import dev.kestrel.testavds.AvdRole

/**
 * `androidworld <do> --device <serial> ...` (plan 9B), only on the benchmark AVD kestrel-aw ([AvdRole.BENCHMARK]); every
 * other command of the tool refuses it. `device-check` reads the device's facts ([BenchmarkDeviceCheck]) and prints them,
 * and with `--attest <open|reopen|attempt id>` sends Kestrel the attestation for that operation of `--session <id>`
 * (`new` for an open, the default), bound to the boot id and the uptime that it read in the same check.
 */
class AndroidWorldCommand(private val environment: Environment, private val command: Command.AndroidWorld) {
    fun execute(): Int {
        val session = Session(environment, command.device, AvdRole.BENCHMARK)
        return when (command.action) {
            Command.AndroidWorld.DEVICE_CHECK -> {
                val facts = BenchmarkDeviceCheck(session.adb).check()
                session.console.line("device-check=pass ${facts.line()}")
                command.attest?.let { bound ->
                    val attested = session.hooks.benchmarkAttest(command.session ?: NEW, bound, facts.bootId, facts.uptimeMillis)
                    session.console.line("attest=${attested.text}")
                }
                0
            }
            Command.AndroidWorld.EGRESS_CHECK -> {
                val judged = BenchmarkEgress.judge(environment.root.resolve(requireNotNull(command.trial)), environment.root.resolve(ALLOWLIST))
                for ((name, result) in judged) session.console.line("egress $name connections=${result.connections.size} failures=${result.failures.size}")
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
            else -> throw IllegalStateException("Arguments takes only the actions of AndroidWorld.ACTIONS")
        }
    }

    // The trial's session, which its first open wrote into the trial's folder.
    private fun trialSession(): String =
        BenchmarkTrial(environment.root.resolve(requireNotNull(command.trial))).session() ?: throw Refusal("The trial's folder ${command.trial} holds no session: run androidworld open first.")

    // The device check of decision 6, and its attestation of [bound] for [id], as one check.
    private fun attest(session: Session, id: String, bound: String) {
        val facts = BenchmarkDeviceCheck(session.adb).check()
        val attested = session.hooks.benchmarkAttest(id, bound, facts.bootId, facts.uptimeMillis)
        if (!attested.text.startsWith("attested ")) throw Refusal("Kestrel did not take the attestation of $bound for $id: $attested.")
    }

    companion object {
        /** The session of an open's attestation, which has no session yet. */
        const val NEW = "new"

        /** The benchmark's egress allowlist for every UID but Kestrel's (plan 9B, decision 6), from the repository's root. */
        const val ALLOWLIST = "tools/androidworld/egress-allowlist.json"
    }
}
