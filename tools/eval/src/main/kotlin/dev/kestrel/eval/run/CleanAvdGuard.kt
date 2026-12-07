package dev.kestrel.eval.run

import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.Dumps
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.hook.Hooks

/** A clean test AVD held a Google account or a Copilot profile after a command. */
class CleanAvdChanged(message: String) : Exception(message)

/**
 * A clean test AVD, such as kestrel-api37b, never holds a Google account or a Copilot profile of Kestrel's
 * (scripts\lib\TestAvds.ps1; docs/testing.md, the test AVDs). Before a command on it the tool checks that it holds neither
 * ([before]: a [Refusal], before any run), and after the command again ([after]); scripts\lib\DeviceGuard.ps1 checks the
 * same for the scripts (Get-CleanAvdProblems). It reads the type of each account only, never a name, and Kestrel's
 * profiles as [AccountGuard] does. A Kestrel that is not installed holds no profile; one that is installed and does not
 * answer could hold one, so that counts as a problem.
 */
class CleanAvdGuard(private val device: Device, private val hooks: Hooks) {
    fun before() {
        val problems = problems()
        if (problems.isNotEmpty()) throw Refusal(message("before the command", problems))
    }

    fun after() {
        val problems = problems()
        if (problems.isNotEmpty()) throw CleanAvdChanged(message("after the command", problems))
    }

    private fun problems(): List<String> {
        val snapshot = AccountGuard(device, hooks).read()
        val installed = Dumps.packageListed(device.read("pm list packages $KESTREL"), KESTREL)
        return problems(snapshot, installed, device.serial)
    }

    private fun message(time: String, problems: List<String>): String =
        "${device.test.label} on ${device.serial} is a clean AVD, which never holds a Google account or a Copilot profile, but $time: " +
            "${problems.joinToString("; ")}. No step signs anything in there and none removes it: the operator checks how it got there (docs/testing.md, the test AVDs)."

    companion object {
        private const val KESTREL = "dev.kestrel"

        /** Why a clean AVD with [snapshot] is not clean, while Kestrel is [installed] or not; empty when it is. */
        fun problems(snapshot: AccountGuard.Snapshot, installed: Boolean, serial: String): List<String> = buildList {
            if (snapshot.googleAccounts > 0) add("$serial has ${snapshot.googleAccounts} Google accounts")
            val providers = snapshot.providers
            when {
                providers != null && (providers.copilot > 0 || providers.profile == "copilot") ->
                    add("Kestrel on $serial has ${providers.copilot} Copilot profiles, and its default profile is ${providers.profile}")
                providers == null && installed -> add("Kestrel's profiles on $serial could not be read, so it may hold a Copilot profile")
            }
        }
    }
}
