package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.Dumps
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.waitUntil
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.hook.HookError
import dev.kestrel.eval.hook.HookLost
import dev.kestrel.eval.hook.Hooks
import dev.kestrel.eval.report.KestrelBuild
import dev.kestrel.eval.report.NetworkAllowlist
import dev.kestrel.eval.run.AccessibilitySettings
import dev.kestrel.eval.run.ConversationGuard
import dev.kestrel.eval.run.EvalPermissions
import dev.kestrel.eval.run.LiveGate
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.time.Duration.Companion.seconds

/**
 * A trial's `open` and `close` on kestrel-aw (plan 9B, Task 3; decisions 6, 7, 9, 10 and 21). [open] runs the benchmark's
 * preflight from the trial's manifest, which is authoritative: the guard of kestrel-aw ([BenchmarkAvdGuard]: the device,
 * its SIM, no Google account, a Copilot profile with its credential, the global test mode on), the installed build that
 * the manifest names, listening off, the evaluation's kept set, both accessibility services, the live gate, the egress
 * capture; then it creates the trial's benchmark session with the manifest's overrides, or reopens the session that the
 * trial's folder names, and refuses when Kestrel's stored overrides differ from the manifest. Every change is pushed onto
 * the trial's restores before it is made ([BenchmarkRestores]), which [close] runs newest first, as does a failure in the
 * middle of [open]. [close] keeps the session for the next open, unless it ends the trial.
 */
class BenchmarkOpen(
    private val trial: Path,
    private val device: Device,
    private val hooks: Hooks,
    private val clock: Clock,
    private val guard: BenchmarkAvdGuard,
    private val accessibility: AccessibilitySettings,
    private val capture: BenchmarkCapture,
    private val check: () -> BenchmarkDeviceCheck.Facts,
    private val stamp: () -> String,
    private val kestrelChanges: (String, String) -> List<String>?,
) {
    private val restores = BenchmarkRestores(trial)
    private val folder = BenchmarkTrial(trial)

    /** The trial's session, opened or reopened; the restores of an earlier close that failed run first. */
    fun open(): String {
        val manifest = BenchmarkManifest.read(trial)
        putBack("an earlier close of the trial left changes that could not be put back")
        try {
            preflight(manifest)
            return session(manifest)
        } catch (e: Exception) {
            restores.runAll(restorer()).forEach { e.addSuppressed(IllegalStateException("not put back: $it")) }
            throw e
        }
    }

    /**
     * Gives Kestrel back the device's clock as its network time (decision 8), stops the capture, puts the device back and
     * checks its guard; with [endTrial] it also ends the trial's session.
     */
    fun close(endTrial: Boolean) {
        val cleared = hooks.benchmarkClock(clear = true)["clock"]
        val failures = restores.runAll(restorer()) + listOfNotNull("the network time is $cleared, not the device's clock".takeIf { cleared != DEVICE_CLOCK })
        if (endTrial) {
            folder.session()?.let { session ->
                val warnings = mutableListOf<String>()
                ConversationGuard(hooks, clock).deleteRun { warnings.add(it) }
                if (warnings.isNotEmpty()) throw IllegalStateException("The trial's conversations were not all deleted: ${warnings.joinToString("; ")}")
                val closed = hooks.customizationClose(session)["closed"]
                if (closed != "yes" && closed != "no") throw IllegalStateException("The trial's session $session did not close (closed=$closed).")
                folder.endSession()
            }
        }
        if (failures.isNotEmpty()) throw IllegalStateException("The trial's close could not put back: ${failures.joinToString("; ")}")
        val incomplete = BenchmarkCapture.incomplete(trial.resolve(BenchmarkEgress.FOLDER))
        if (incomplete.isNotEmpty()) throw IllegalStateException("The trial's egress capture is not whole, so its egress gate cannot pass: ${incomplete.joinToString("; ")} (plan 9B, decision 6).")
        guard.after(guard.before())
    }

    private fun preflight(manifest: BenchmarkManifest) {
        // AndroidWorld needs root and otherwise restarts adbd itself, which would end the capture's adb reverse (A49).
        device.root()
        try {
            guard.before()
        } catch (e: BenchmarkAbort) {
            throw Refusal(e.message.orEmpty())
        }
        installed(manifest.kestrel)
        listeningOff()
        EvalPermissions.grant(device, clock)
        val saved = accessibility.save()
        restores.push(DeviceRestore.Accessibility(saved))
        BenchmarkServices(device, hooks, clock).ensure()
        val live = hooks.agentLive()["live"] == "on"
        restores.push(DeviceRestore.Live(live))
        LiveGate.check(hooks.providerStandin(), device.serial)
        openLive()
        capture.start(stamp(), trial.resolve(BenchmarkEgress.FOLDER)) { restores.push(it) }
        val allowlist = NetworkAllowlist.of(hooks.networkAllowlist())
        val uid = Dumps.userId(device.read("dumpsys package $KESTREL")) ?: throw IllegalStateException("Kestrel's UID is not known on ${device.serial}.")
        BenchmarkEgress.record(trial, KestrelEgress(uid, allowlist.hosts, allowlist.modelHosts))
    }

    // The trial's session: reopened by the ID in its folder, or created; either way its stored overrides are the manifest's.
    private fun session(manifest: BenchmarkManifest): String {
        val known = folder.session()
        val facts = check()
        Files.writeString(trial.resolve(DEVICE_CHECKS), facts.line() + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
        val answer: HookAnswer
        val session: String
        if (known != null) {
            attest(known, BenchmarkAttemptState.BOUND_REOPEN, facts)
            answer = hooks.benchmarkReopen(known)
            if (answer["reopened"] != "yes") throw Refusal("The trial's session $known did not reopen: $answer")
            session = known
        } else {
            attest(AndroidWorldCommand.NEW, BOUND_OPEN, facts)
            answer = hooks.benchmarkOpen(manifest.kestrel.overrides.extras())
            session = answer["session"] ?: throw Refusal("customization-eval opened no benchmark session: $answer")
            folder.keepSession(session)
        }
        val stored = answer["overrides"]
        if (stored != manifest.kestrel.overrides.stored()) {
            throw Refusal("The benchmark session $session's stored overrides ($stored) are not the manifest's (${manifest.kestrel.overrides.stored()}) (plan 9B, R2-8).")
        }
        return session
    }

    private fun attest(session: String, bound: String, facts: BenchmarkDeviceCheck.Facts) {
        val attested = try {
            hooks.benchmarkAttest(session, bound, facts.bootId, facts.uptimeMillis)
        } catch (e: HookError) {
            throw Refusal("Kestrel refused the attestation of $bound for $session: ${e.message}")
        }
        if (!attested.text.startsWith("attested ")) throw Refusal("Kestrel did not take the attestation of $bound for $session: $attested.")
    }

    // The installed Kestrel must be the build that the manifest names: its APK's hash, and a build of a commit without
    // other changes that is the manifest's, or differs from it only in the paths that change no run of Kestrel (the
    // `kestrel-neutral` paths of .gitattributes, Resume.kestrelChanges' one rule), so that a commit of the harness or the
    // documentation after the build keeps the build valid for the trials (plan 9B, Task 5).
    private fun installed(kestrel: BenchmarkManifest.Kestrel) {
        val build = KestrelBuild.current(device, hooks) ?: throw Refusal("Kestrel is not installed on ${device.serial}.")
        val commit = build.commit ?: throw Refusal("The installed Kestrel names no commit, so it is not the manifest's ${kestrel.commit}.")
        if (build.dirty != false) throw Refusal("The installed Kestrel was built from a worktree with changes beside its commit $commit, so it is not the manifest's build.")
        if (commit != kestrel.commit) {
            val changes = kestrelChanges(commit, kestrel.commit)
                ?: throw Refusal("git could not compare the installed Kestrel's commit $commit with the manifest's ${kestrel.commit}.")
            if (changes.isNotEmpty()) {
                throw Refusal("The installed Kestrel is from commit $commit, and the manifest's ${kestrel.commit} changes paths that can change a run of Kestrel (${changes.joinToString()}).")
            }
        }
        val path = device.read("pm path $KESTREL").firstOrNull { it.startsWith("package:") && it.endsWith("base.apk") }?.removePrefix("package:")?.trim()
            ?: throw Refusal("Kestrel's base.apk is not found on ${device.serial}.")
        val hash = device.read("sha256sum '$path'").firstOrNull()?.substringBefore(' ')
        if (hash != kestrel.apkSha256) throw Refusal("The installed Kestrel's APK ($hash) is not the manifest's (${kestrel.apkSha256}).")
    }

    // Decision 10: Kestrel's listening is off for the whole benchmark, and checked off.
    private fun listeningOff() {
        if (hooks.voiceState()["mode"] == LISTENING) {
            try {
                hooks.voiceSend("off")
            } catch (e: HookLost) {
                // Read back below.
            }
        }
        val off = clock.waitUntil(LISTENING_OFF, LISTENING_EVERY) { hooks.voiceState()["mode"] != LISTENING }
        if (!off) throw Refusal("Kestrel's listening on ${device.serial} stays on; a benchmark runs with it off (plan 9B, decision 10).")
    }

    private fun openLive() {
        val answer = try {
            hooks.agentLive(true)
        } catch (e: HookLost) {
            hooks.agentLive()
        }
        if (answer["live"] != "on") throw Refusal("The live session on ${device.serial} did not open.")
    }

    private fun putBack(why: String) {
        val failures = restores.runAll(restorer())
        if (failures.isNotEmpty()) throw Refusal("$why: ${failures.joinToString("; ")}")
    }

    private fun restorer() = DeviceRestorer { change ->
        when (change) {
            is DeviceRestore.Accessibility -> check(accessibility.restore(change.saved)) { "the accessibility settings did not all come back" }
            is DeviceRestore.Live -> {
                val answer = try {
                    hooks.agentLive(change.before)
                } catch (e: HookLost) {
                    hooks.agentLive()
                }
                check(answer["live"] == if (change.before) "on" else "off") { "the live session is ${answer["live"]}" }
            }
            is DeviceRestore.Capture -> capture.stop(change, trial.resolve(BenchmarkEgress.FOLDER))
            is DeviceRestore.Clock -> FrozenDate.restore(device, change)
        }
    }

    companion object {
        const val KESTREL = "dev.kestrel"
        const val BOUND_OPEN = "open"

        /** `benchmark-clock`'s answer once the network time is the device's clock again (decision 8). */
        const val DEVICE_CLOCK = "device"

        /** The device checks of the trial's opens, one line each, for its manifest's provenance (decision 21). */
        const val DEVICE_CHECKS = "device-checks.txt"
        private const val LISTENING = "listening"
        private val LISTENING_OFF = 15.seconds
        private val LISTENING_EVERY = 1.seconds
    }
}
