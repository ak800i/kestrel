package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.TestDevice
import dev.kestrel.eval.report.Baseline
import dev.kestrel.eval.report.Comparison
import dev.kestrel.eval.report.KestrelChanges
import dev.kestrel.eval.report.PlannedRuns
import dev.kestrel.eval.report.Reflog
import dev.kestrel.eval.report.SeriesKind
import dev.kestrel.eval.report.SuiteCall
import dev.kestrel.eval.report.SuiteFolder
import dev.kestrel.eval.run.Datamarking
import kotlin.time.Duration.Companion.seconds

/**
 * The folder that `--resume` continues, once it passed the checks: the same device and the same `--live` as this call, the
 * same kind of series ([SeriesKind]: a suite, its multi-turn tasks (plan 7G), the injection or the poisoned-file
 * fixtures) and `--datamarking` (plan 6C), one model in its runs, and a commit that differs from HEAD at most in paths
 * that change no run of Kestrel ([KESTREL_PATHS]), because the baseline names one commit for the whole folder, HEAD's.
 * [call] is the folder's call with HEAD's commit; a folder from before `suite.json` counts as a suite of this call's
 * [plan]'s tasks, with the commit that git's reflog shows for HEAD at the time of its name. [plan] is the folder's plan of
 * the runs that this tool still has (plan 8I, Task 2). [commit] is the commit that the folder's runs ran at; when it is
 * not HEAD's ([sameCommit] false), the task that was cut short runs whole again, and the kept tasks are named on the
 * console.
 */
class Resume private constructor(val folder: SuiteFolder, val call: SuiteCall, val commit: String, val plan: List<Pair<String, Int>>) {
    val sameCommit: Boolean get() = commit == call.commit

    companion object {
        /**
         * git's pathspec of the paths that can change a run of Kestrel: every path but those that the repository's
         * `.gitattributes` marks `kestrel-neutral` ([KestrelChanges.NEUTRAL]), the pathspec through which build-logic's
         * BuildCommitTask reads a build's dirty flag too.
         */
        val KESTREL_PATHS = listOf("--", ".", KestrelChanges.NEUTRAL)

        /** git's pathspec of the paths that the shipped Kestrel contains (plan 8I, change 11): every path but the debug-only ones. */
        val SHIPPED_PATHS = listOf("--", ".") + KestrelChanges.DEBUG_ONLY

        /** The folder that `--resume` names, [path] in the repository's folder, read once for the whole call; null without one. */
        fun folder(environment: Environment, path: String?): SuiteFolder? = path?.let { SuiteFolder.read(environment.root.resolve(it)) }

        /**
         * The resumed [folder], checked against this call: of a series of the kind [series] on [device] (by its folder name, so
         * that a series goes on only on the test AVD or the phone that ran it), [live] or not, with
         * [datamarking], whose run names this tool has in [plan] (each with its runs, of a call that is not resumed).
         */
        fun open(
            environment: Environment,
            folder: SuiteFolder,
            device: TestDevice,
            live: Boolean,
            plan: List<Pair<String, Int>>,
            head: String,
            recordBaseline: Boolean,
            series: SeriesKind,
            datamarking: Boolean?,
        ): Resume {
            val recorded = folder.call
            val name = recorded?.device ?: folder.device
                ?: throw Refusal("${folder.path} is no suite's results folder: its name is not <device>-<yyyyMMdd-HHmmss>, and it has no suite.json.")
            if (name != device.folder) {
                val label = DeviceKind.entries.firstOrNull { it.folder == name }?.label ?: name
                throw Refusal("${folder.path} holds a suite of $label, and this call's device is ${device.label}; give --device the serial of $label.")
            }
            val ran = recorded?.live ?: folder.live ?: live
            if (ran != live) throw Refusal("${folder.path}'s suite ran ${with(ran)}, and this call runs ${with(live)}; give the same.")
            // A folder from before suite.json holds a suite, never the multi-turn tasks.
            val kind = recorded?.series ?: SeriesKind.SUITE
            if (kind != series) throw Refusal(otherSeries(folder, kind, series))
            // A folder's runs ran with one switch "Mark untrusted text", or with Kestrel's own setting, and a baseline's with
            // it off (plan 6C).
            val marking = recorded?.datamarking
            if (marking != datamarking) {
                throw Refusal(
                    when {
                        recordBaseline -> "${folder.path}'s suite did not run with datamarking off, and --record-baseline records Kestrel without datamarking; run a new suite."
                        marking == null -> "${folder.path}'s suite ran with Kestrel's own datamarking; give no --datamarking."
                        else -> "${folder.path}'s suite ran with --datamarking ${Datamarking.word(marking)}; give --datamarking ${Datamarking.word(marking)} as that call did."
                    },
                )
            }
            if (folder.models.size > 1) throw Refusal("${folder.path}'s runs name more than one model (${folder.models.sorted().joinToString()}); run a new suite.")
            val commit = recorded?.commit ?: folder.stamp?.let { Reflog.headAt(git(environment, Reflog.COMMAND) ?: "", it) }
                ?: throw Refusal("${folder.path} names no commit, and git's reflog has no HEAD from its time; run a new suite.")
            if (commit != head) {
                val kestrel = kestrelChanges(environment, commit, head)
                    ?: throw Refusal("git could not compare ${folder.path}'s commit $commit with HEAD $head; run a new suite.")
                if (kestrel.isNotEmpty()) {
                    throw Refusal(
                        "${folder.path}'s runs ran at $commit, and HEAD $head changes paths that can change a run of Kestrel (${kestrel.joinToString()}), which the baseline's " +
                            "one commit would hide; run a new suite.",
                    )
                }
            }
            // The folder goes on with its own call, its fixture included, at HEAD's commit.
            val runs = folder.runs ?: Comparison.RUNS
            val names = plan.map { it.first }
            val call = recorded?.copy(commit = head) ?: SuiteCall(
                device = device.folder,
                live = live,
                runs = runs,
                tasks = names,
                commit = head,
                datamarking = datamarking,
                customizations = folder.customizations,
                plan = PlannedRuns.of(names, runs),
            )
            // A suite's part is recorded from every task; the multi-turn tasks' entries from those of the folder (plan 9A, Task 1).
            val every = call.tasks.toSet() == names.toSet()
            val entries = names.containsAll(call.tasks) && Baseline.recordsEntries(series == SeriesKind.MULTI_TURN, call.tasks, names)
            if (recordBaseline && (call.runs != Comparison.RUNS || !(every || entries))) {
                throw Refusal(
                    "--record-baseline goes on only with a folder of every task of the suite, or of multi-turn tasks, with ${Comparison.RUNS} runs, and ${folder.path} " +
                        "holds ${call.tasks.size} tasks with ${call.runs} runs.",
                )
            }
            return Resume(folder, call, commit, call.plan.filter { it.task in names }.map { it.task to it.runs })
        }

        private fun with(live: Boolean) = if (live) "with --live" else "without --live"

        private fun otherSeries(folder: SuiteFolder, ran: SeriesKind, series: SeriesKind): String = when {
            series == SeriesKind.MULTI_TURN && ran == SeriesKind.SUITE -> "${folder.path} holds a suite, not the multi-turn tasks; give no --multi-turn."
            ran == SeriesKind.MULTI_TURN && series == SeriesKind.SUITE -> "${folder.path} holds the multi-turn tasks; give --multi-turn as that call did."
            else -> "${folder.path} holds a series of the kind ${ran.wire}, and this call runs one of the kind ${series.wire}; resume it with the command that made it."
        }

        /** The files of [KESTREL_PATHS] that differ between the commits [from] and [to], or null when git failed. */
        fun kestrelChanges(environment: Environment, from: String, to: String): List<String>? = changes(environment, from, to, KESTREL_PATHS)

        /**
         * The files of the shipped Kestrel ([SHIPPED_PATHS]) that differ between the commits [from] and [to], or null when git
         * failed: change 11's comparison of two installs ([dev.kestrel.eval.report.KestrelChanges]).
         */
        fun shippedChanges(environment: Environment, from: String, to: String): List<String>? = changes(environment, from, to, SHIPPED_PATHS)

        /**
         * The files of Kestrel's main sources ([KestrelChanges.MAIN_SOURCES]) that differ between the commits [from] and [to],
         * or null when git failed: the paths that `results.json` lists for a decision that keeps series from an earlier build.
         */
        fun mainSourceChanges(environment: Environment, from: String, to: String): List<String>? = changes(environment, from, to, listOf("--") + KestrelChanges.MAIN_SOURCES)

        /**
         * Whether the commit [earlier] is an ancestor of [later] (git's `merge-base --is-ancestor`, a commit being its own),
         * or null when git could not tell: change 11's order of an earlier build's kept series and the newer build
         * ([dev.kestrel.eval.report.KestrelChanges.keeping]).
         */
        fun isAncestor(environment: Environment, earlier: String, later: String): Boolean? =
            when (gitRun(environment, listOf("merge-base", "--is-ancestor", earlier, later))?.exitCode) {
                0 -> true
                1 -> false
                else -> null
            }

        private fun changes(environment: Environment, from: String, to: String, paths: List<String>): List<String>? =
            git(environment, listOf("diff", "--name-only", from, to) + paths)?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }

        /** git's answer in the repository's folder, or null when git failed. */
        private fun git(environment: Environment, args: List<String>): String? = gitRun(environment, args)?.takeIf { it.exitCode == 0 }?.out

        /** git's run in the repository's folder, or null when it could not run. */
        private fun gitRun(environment: Environment, args: List<String>) = try {
            environment.processes.run(listOf("git", "-C", environment.root.toString()) + args, 30.seconds)
        } catch (e: Exception) {
            null
        }
    }
}
