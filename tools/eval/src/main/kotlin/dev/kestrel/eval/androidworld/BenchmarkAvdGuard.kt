package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Adb
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.hook.HookError
import dev.kestrel.eval.hook.HookSilent
import dev.kestrel.eval.hook.Hooks
import dev.kestrel.eval.hook.ProviderState

/**
 * A fact of kestrel-aw that a benchmark run rests on failed before or after a task (plan 9B, decision 24): the tool ends
 * with [Cli.EXIT_ABORT][dev.kestrel.eval.Cli.EXIT_ABORT], which the adapter turns into AndroidWorld's `RunAbort`.
 */
class BenchmarkAbort(message: String) : Exception(message)

/**
 * The guard of kestrel-aw around every task of a trial and around the series (plan 9B, Task 3): the device check of
 * decision 6 ([BenchmarkDeviceCheck]: the AVD, no Google account, the emulator's SIM only), Kestrel answers its profiles,
 * its default profile is a Copilot profile with its credential, and the owner's global test mode is on. [after] also
 * stops on a profile that changed since [before], so that a profile that changes in the middle of a trial of 8 hours
 * stops it at once.
 */
class BenchmarkAvdGuard(private val adb: Adb, private val hooks: Hooks) {
    /** What [before] read: the default profile's ID, which [after] compares. */
    data class Snapshot(val profileId: String)

    fun before(): Snapshot {
        val reading = read()
        abortOn(problemsOf(reading))
        return Snapshot(requireNotNull(reading.providers).id)
    }

    fun after(before: Snapshot) {
        val reading = read()
        val changed = reading.providers?.takeIf { it.id != before.profileId }?.let { "the default profile changed (${before.profileId} before, ${it.id} now)" }
        abortOn(problemsOf(reading) + listOfNotNull(changed))
    }

    private data class Reading(val device: String?, val providers: ProviderState?, val testMode: String?)

    private fun read(): Reading {
        val device = try {
            BenchmarkDeviceCheck(adb).check()
            null
        } catch (e: Refusal) {
            e.message
        }
        val providers = answered { hooks.providerStandin() }
        val testMode = answered { hooks.state()["testMode"] }
        return Reading(device, providers, testMode)
    }

    private fun problemsOf(reading: Reading): List<String> = buildList {
        reading.device?.let(::add)
        val providers = reading.providers
        when {
            providers == null -> add("Kestrel does not answer its profiles")
            providers.standIn || providers.profile != COPILOT || providers.credential != PRESENT ->
                add("the default profile is ${if (providers.standIn) "the stand-in" else providers.profile} with credential ${providers.credential}, not a Copilot profile with its credential")
        }
        if (reading.testMode != ON) add("the owner's global test mode is ${reading.testMode ?: "unreadable"}, not on")
    }

    private fun abortOn(problems: List<String>) {
        if (problems.isNotEmpty()) throw BenchmarkAbort("kestrel-aw failed the benchmark's guard: ${problems.joinToString("; ")} (plan 9B, decision 24).")
    }

    private fun <T> answered(read: () -> T): T? = try {
        read()
    } catch (e: HookSilent) {
        null
    } catch (e: HookError) {
        null
    }

    private companion object {
        const val COPILOT = "copilot"
        const val PRESENT = "present"
        const val ON = "on"
    }
}
