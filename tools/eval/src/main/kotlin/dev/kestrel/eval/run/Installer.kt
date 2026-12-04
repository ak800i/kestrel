package dev.kestrel.eval.run

import dev.kestrel.eval.device.Processes
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.egress.ReleaseDownload
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

/**
 * Installs a build through `scripts\install.ps1`, the only install path that AGENTS.md allows (design D7 of
 * sub-project 6): Kestrel's debug build, or `:testapp` with `-TestApp`. [testAppFingerprint] builds `:testapp` from the
 * worktree's files as they are, so that the preflight can tell an installed fixture app that is not this build's (plan 8E's
 * final fix round). Both run Gradle, so the daemon is stopped afterwards with `scripts\gradle.ps1 --stop`, as AGENTS.md
 * asks.
 */
class Installer(private val root: Path, processes: Processes) {
    private val scripts = HostScripts(root, processes)

    fun install(serial: String, testApp: Boolean) {
        val arguments = listOf("-Serial", serial) + if (testApp) listOf("-TestApp") else emptyList()
        val result = scripts.run("install.ps1", arguments, 30.minutes)
        scripts.run("gradle.ps1", listOf("--stop"), 5.minutes)
        if (result.exitCode != 0) throw Refusal("scripts\\install.ps1 ${arguments.joinToString(" ")} failed with exit code ${result.exitCode}.")
    }

    /** The SHA-256 of `:testapp`'s debug APK, built from the worktree's files as they are, as `install.ps1 -TestApp` installs it. */
    fun testAppFingerprint(): String {
        val result = scripts.run("gradle.ps1", listOf(":testapp:assembleDebug"), 30.minutes)
        scripts.run("gradle.ps1", listOf("--stop"), 5.minutes)
        if (result.exitCode != 0) throw Refusal("scripts\\gradle.ps1 :testapp:assembleDebug failed with exit code ${result.exitCode}.")
        val apk = root.resolve(TEST_APP_APK)
        if (!Files.isRegularFile(apk)) throw Refusal("The build of :testapp made no $TEST_APP_APK.")
        return ReleaseDownload.sha256(apk)
    }

    override fun toString(): String = "Installer"

    companion object {
        /** Where `:testapp:assembleDebug` writes the fixture app, below the repository's root; install.ps1 installs it from there. */
        const val TEST_APP_APK = "testapp/build/outputs/apk/debug/testapp-debug.apk"
    }
}
