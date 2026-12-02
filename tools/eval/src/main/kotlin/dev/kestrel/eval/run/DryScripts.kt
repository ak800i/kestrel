package dev.kestrel.eval.run

/**
 * The scripted model's scripts of a dry run (plan 8C): the [first] one's text, which the run fills and installs before its
 * first command, and the names of the scripts after each of its restarts ([restarts]). [of] takes them from the names that
 * [dev.kestrel.eval.task.DryRun.scriptsFor] chose for the run's fixture, so that one place chooses a run's scripts.
 */
data class DryScripts(val first: String, val restarts: List<String> = emptyList()) {
    override fun toString(): String = "DryScripts(first=${first.length} chars, restarts=$restarts)"

    companion object {
        /** The scripts named [names], the first and then one for each restart, as resources of `dev/kestrel/eval/scripts`. */
        fun of(names: List<String>): DryScripts = DryScripts(ScriptInstaller.resource(names.first()), names.drop(1))
    }
}
