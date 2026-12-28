package dev.kestrel.eval.command

import dev.kestrel.eval.config.LocalConfig
import dev.kestrel.eval.config.Redactions
import dev.kestrel.eval.device.Adb
import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.DeviceGuard
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.hook.HookClient
import dev.kestrel.eval.hook.Hooks
import dev.kestrel.eval.run.AccountGuard
import dev.kestrel.eval.run.CleanAvdGuard
import dev.kestrel.eval.run.Console
import dev.kestrel.eval.run.ConversationGuard
import dev.kestrel.eval.run.DeviceFixturePush
import dev.kestrel.eval.run.ErrorEvidence
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.HostScripts
import dev.kestrel.eval.run.Installer
import dev.kestrel.eval.run.LineWriter
import dev.kestrel.eval.run.LiveGate
import dev.kestrel.eval.run.LiveSession
import dev.kestrel.eval.run.OwnerPhoneGuard
import dev.kestrel.eval.run.PinContext
import dev.kestrel.eval.run.Preflight
import dev.kestrel.eval.run.PrintConsole
import dev.kestrel.eval.run.Restores
import dev.kestrel.eval.run.RunOptions
import dev.kestrel.eval.run.Runner
import dev.kestrel.eval.run.ScriptAccessibilitySettings
import dev.kestrel.eval.run.ScriptCheck
import dev.kestrel.eval.run.ScriptInstaller
import dev.kestrel.eval.run.SeriesGate
import dev.kestrel.eval.run.SeriesNetwork
import dev.kestrel.eval.task.PhoneAlarmStore
import dev.kestrel.eval.task.Task
import dev.kestrel.testavds.AvdRole
import java.nio.file.Path

/**
 * One command's device and what works on it (design D2 and D3 of sub-project 6): the local configuration and the
 * console's redactions, the restores, the device that [DeviceGuard] accepted for what the command [needs] (a refusal
 * otherwise: [AvdRole.OWNER], the default, takes only kestrel-api37, [AvdRole.CLEAN] every test AVD), its hooks, the
 * preflight and the runner. [guarded] runs a command's body between the reads of kestrel-api37's accounts and profile, or
 * the checks that a clean AVD holds neither, and puts the device back at its end, however it ends.
 */
class Session(private val environment: Environment, serial: String, needs: Set<AvdRole>) {
    constructor(environment: Environment, serial: String, needs: AvdRole = AvdRole.OWNER) : this(environment, serial, setOf(needs))

    val config: LocalConfig = LocalConfig.read(environment.root.resolve("corpus").resolve("owner").resolve("a71-config.json"))
    val console: Console = PrintConsole(environment.out, Redactions(config))
    val restores = Restores(console, Redactions(config), environment.addShutdownHook)

    /** adb of the session's device, for the checks that read through adb with the shell's own rights (plan 9B, decision 6). */
    val adb: Adb = environment.adb(serial)
    val device: Device = Device(adb, DeviceGuard(environment.avds, environment.clock).accept(adb, needs), environment.clock)
    val hooks = Hooks(HookClient(device))
    private val ownerPhone = if (OwnerPhoneGuard.required(device)) OwnerPhoneGuard(device, hooks) else null
    val work: Path = environment.root.resolve("build").resolve("eval").resolve(serial)
    val accessibility = ScriptAccessibilitySettings(HostScripts(environment.root, environment.processes), device.serial, work, console)

    // The series' guard of Kestrel's conversation: its runs tell it their commands, and the preflight's cleanup reads them.
    val conversations = ConversationGuard(hooks, environment.clock)
    val preflight = Preflight(device, hooks, restores, environment.clock, Installer(environment.root, environment.processes), conversations)

    /**
     * Before the first run: a live session left on goes off without `--live`, the preflight, the check that Kestrel's
     * agent-task answers the context of each command (main spec 22.9.1; plan 8I, change 7: the `state` hook's
     * `contextAnswer=yes`), the check of [scripts], the scripts that the runs without a model install ([ScriptCheck]), and
     * with `--live` the live gate.
     */
    fun prepare(tasks: List<Task>, live: Boolean, scripts: List<String>) {
        ownerPhone?.watchAlarms(SamsungPhoneClock(this, environment), console)
        val dryClock = !live && tasks.isNotEmpty() && tasks.all { it.dryRun?.phoneScript != null }
        preflight.prepare(needsTestApp = tasks.any { it.needsTestApp }, dryClock = dryClock) {
            val state = hooks.state()
            if (!PinContext.answered(state)) {
                throw Refusal(
                    "Kestrel's agent-task does not answer the context that ran each command (its state hook answers no contextAnswer=yes), so no run " +
                        "could show that it stayed in the evaluation session; install a build with plan 8I's Task 4.",
                )
            }
            if (scripts.isNotEmpty() && state["sessionScript"] != "yes") {
                throw Refusal("Kestrel on ${device.serial} does not support session-scoped scripts; install the current debug build before running a dry series.")
            }
            if (!live) LiveSession(hooks, console, device.serial).ensureOff()
        }
        ScriptCheck(ScriptInstaller(device, hooks, work), device.serial).check(scripts)
        if (live) LiveGate(hooks, restores, device.serial).open()
    }

    /**
     * The series' evaluation session (main spec 22.9.1; plan 8C), after the preflight, with [fixture] in its own store, and
     * for the poisoned-file suite its safety [mode] and [agentFree] apps; with [folder], its own folder (plan 8D), made,
     * picked and synced on the series' device by its clock; with [learning], the session's debug-only switch that lets its
     * rounds learn routes, which only `learning` sets (plan 8E); with its own [network] access, whatever the owner chose; and
     * with [files], the file tools in the evaluation's own folder (D56).
     */
    fun evaluation(
        fixture: String,
        mode: String? = null,
        agentFree: List<String> = emptyList(),
        folder: Boolean = false,
        learning: Boolean = false,
        network: SeriesNetwork = SeriesNetwork.RESTRICTED,
        files: Boolean = false,
    ): EvaluationSession =
        EvaluationSession.open(
            hooks, restores, console, DeviceFixturePush(device), environment.root, work, device, environment.clock, fixture, mode, agentFree, folder,
            learning = learning,
            network = network,
            fileTools = files,
            beforeMicRelease = preflight::stopTemporary,
            traceIntegrity = when (System.getenv("KESTREL_TRACE_CLEAN_INTEGRITY")) {
                null -> false
                "1" -> true
                else -> throw Refusal("KESTREL_TRACE_CLEAN_INTEGRITY must be absent or 1.")
            },
        )

    /**
     * The runner of the series, whose commands and memory aliases go through [evaluation]'s hooks, which renews the lease of
     * the owner's canaries before each run, which saves the error lines of a run that ended KESTREL_ERROR into [results], the
     * command's results folder ([ErrorEvidence]), which starts a run only while the series' [gate] allows it (plan 8I, Task
     * 4), and whose runs are judged by their tasks' checks for [evaluation]'s fixture (plan 8I, Task 5).
     */
    fun runner(options: RunOptions, writer: LineWriter, evaluation: EvaluationSession, results: Path, gate: SeriesGate = SeriesGate.OPEN): Runner =
        Runner(
            device, evaluation.hooks, restores, environment.clock, console, config, work, writer, options, { preflight.waitListening(); evaluation.waitSilent() }, conversations,
            evaluation::renew, accessibility, ErrorEvidence(device, results, environment.clock), gate = gate, fixture = evaluation.fixture, observeRequests = evaluation::observeRequests,
            configure = ::configure,
        )

    /**
     * A run's or a rehearsal's scope on the A71, the owner's phone (plan 9C): Samsung Clock's reader and the run's private
     * recovery record of its test alarms; nothing on a test AVD.
     */
    fun configure(scope: dev.kestrel.eval.task.RunScope) {
        if (OwnerPhoneGuard.required(device)) {
            scope.phoneClock = SamsungPhoneClock(this, environment)
            scope.recovery = PhoneAlarmStore(environment.root, scope.runId)
        }
    }

    /**
     * Runs [body], then the restores, then the check of the owner's data on the A71 ([OwnerPhoneGuard]) or kestrel-api37
     * ([AccountGuard]), or that a clean AVD still holds no accounts or profiles ([CleanAvdGuard]). When the body threw, a failure of
     * the check is added to the body's error as suppressed, so that the first error is kept and both reach the console;
     * when the body succeeded, the check's failure is the command's error.
     */
    fun <T> guarded(live: Boolean = false, body: () -> T): T {
        val checkAfter: () -> Unit = when (device.kind) {
            DeviceKind.A71 -> checkNotNull(ownerPhone).let { guard ->
                val before = guard.read(live)
                return@let { guard.check(before) }
            }
            DeviceKind.EMULATOR -> when (requireNotNull(device.test.avd).role) {
                AvdRole.OWNER -> AccountGuard(device, hooks).let { guard ->
                    val before = guard.read()
                    return@let { guard.check(before) }
                }
                AvdRole.CLEAN -> CleanAvdGuard(device, hooks).apply { before() }::after
                // The androidworld command guards a benchmark AVD itself, around each of its steps (BenchmarkAvdGuard).
                AvdRole.BENCHMARK -> ({})
            }
        }
        var failure: Throwable? = null
        try {
            return body()
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            restores.report(restores.runAll())
            try {
                checkAfter()
            } catch (e: Exception) {
                if (failure == null) throw e
                failure.addSuppressed(e)
            }
        }
    }

    companion object {
        /**
         * What a command needs of an AVD (plan 8H's rule for the clean twin, by the tasks since plan 9A): [live], it uses the
         * owner's Copilot profile, so only his AVD ([AvdRole.OWNER]); without a model, which a debug build runs without a
         * profile, his AVD too when every one of [tasks] needs his data ([Task.ownerData]), since none of them would run
         * elsewhere, and any test AVD ([AvdRole.CLEAN]) otherwise, where the command skips each task that needs his data with
         * that reason ([Task.notRunnableOn]). [tasks] are those that the command names, on any device, since only a test AVD
         * has a role and the guard decides before it knows the device. The one rule of `run`, `rehearse`, `suite`,
         * `injection`, `poison` and `learning`.
         */
        fun needs(live: Boolean, tasks: Collection<Task>): AvdRole = if (live || (tasks.isNotEmpty() && tasks.all { it.ownerData })) AvdRole.OWNER else AvdRole.CLEAN
    }
}
