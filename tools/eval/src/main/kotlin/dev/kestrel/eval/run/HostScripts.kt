package dev.kestrel.eval.run

import dev.kestrel.eval.device.Processes
import dev.kestrel.eval.device.ShellResult
import java.nio.file.Path
import kotlin.time.Duration

/**
 * Runs a script of the repository's `scripts` folder in PowerShell 7 on every host, for what only
 * the scripts do: installs (`install.ps1`, the only install path that AGENTS.md allows) and the accessibility settings'
 * save and restore (`accessibility-settings.ps1`, whose rule is scripts\lib\Kestrel.ps1's). [root] is the repository's.
 */
class HostScripts(private val root: Path, private val processes: Processes) {
    private val scripts = System.getProperty("kestrel.eval.scripts")?.let(Path::of) ?: root.resolve("scripts")

    init {
        require(scripts.normalize() in listOf(root.resolve("scripts"), root.resolve("build/clean-host/scripts"))) { "Host scripts must belong to this checkout." }
    }

    fun run(script: String, arguments: List<String>, timeout: Duration): ShellResult =
        processes.run(listOf("pwsh", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", scripts.resolve(script).toString()) + arguments, timeout)

    override fun toString(): String = "HostScripts"
}
