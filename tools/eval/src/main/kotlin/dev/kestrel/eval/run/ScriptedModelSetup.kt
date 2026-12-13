package dev.kestrel.eval.run

import dev.kestrel.eval.task.ProcessSetup
import dev.kestrel.eval.task.RunScope
import dev.kestrel.eval.task.SetupResult

/**
 * The scripted model of a run without a model (design D5 of sub-project 6), a step that holds state in Kestrel's process
 * (plan 7G): [script], filled with the run's values, is installed before the run's first command, and its removal is
 * among the run's restores. After each restart of Kestrel ([renew]) the next of [restarts], the dry run's scripts after a
 * restart for the run's fixture ([dev.kestrel.eval.task.DryRun.scriptsFor]), is installed, because the scripted model
 * ended with the process. Each install
 * is a change under the restores' guard ([dev.kestrel.eval.run.Restores.change]), as the self-chat aliases' are: once Ctrl+C
 * began the restores, no install starts, and the restores wait for one under way, so no scripted model outlives the run.
 */
internal class ScriptedModelSetup(
    private val scripts: ScriptInstaller,
    private val name: String,
    private val script: String,
    private val restarts: List<String>,
) : ProcessSetup {
    private var restarted = 0

    override fun apply(scope: RunScope): SetupResult {
        scope.restores.push("the scripted model removed", byHand(scope)) { scripts.remove() }
        install(scope, script)
        return SetupResult.Ready
    }

    override fun renew(scope: RunScope) {
        val next = restarts.getOrNull(restarted++) ?: error("the dry run of $name has no script for its restart")
        install(scope, ScriptInstaller.resource(next))
    }

    private fun install(scope: RunScope, text: String) {
        scope.restores.change("the scripted model installed", byHand(scope)) { scripts.install(scope.values.fill(text, json = true)) }
    }

    private fun byHand(scope: RunScope) = if (scope.hooks.session != null) {
        "None: the evaluation session's close also discards its scripted model."
    } else {
        "Run: scripts\\hook.ps1 -Serial ${scope.device.serial} agent-script -Clear"
    }
}
