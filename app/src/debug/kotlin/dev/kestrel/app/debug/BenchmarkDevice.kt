package dev.kestrel.app.debug

import android.os.Build
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Kestrel's own, independent refusal of every device but the benchmark AVDs, kestrel-aw and its clones (plan 9B, decision
 * 6): the AVD's name, which the emulator gives `ro.boot.qemu.avd_name`, is one of [AVDS] (scripts\lib\test-avds.json's
 * benchmark entries, which a test ties to it), and the device is an emulator. It never reads telephony or accounts, which an ordinary app cannot
 * read fully on API 33: `:tools:eval`'s host-side check attests those ([BenchmarkAttestation]). A read that fails refuses.
 */
internal object BenchmarkDevice {
    /** The benchmark AVDs' names in the registry of the test AVDs. */
    val AVDS = setOf("kestrel-aw", "kestrel-aw2", "kestrel-aw3")

    /** Why a device named [avdName] with the hardware [hardware] (`Build.HARDWARE`) is not the benchmark AVD, or null when it is. */
    fun refusal(avdName: String?, hardware: String): String? = when {
        !VoiceHooks.emulator(hardware) -> "this device is no emulator"
        avdName !in AVDS -> "this device is not a benchmark AVD (${AVDS.joinToString()})"
        else -> null
    }

    /** Why this device is not the benchmark AVD, or null when it is. */
    fun refusal(): String? = refusal(property(AVD_NAME), Build.HARDWARE)

    /** This boot's id, `/proc/sys/kernel/random/boot_id`, or null when it cannot be read. */
    fun bootId(): String? = try {
        File(BOOT_ID).readText().trim().takeIf { it.isNotEmpty() }
    } catch (e: java.io.IOException) {
        null
    }

    // A system property as `getprop` reads it, which every app may run; null when it does not answer within 5 s.
    private fun property(name: String): String? {
        val process = ProcessBuilder("getprop", name).redirectErrorStream(true).start()
        return try {
            if (!process.waitFor(5, TimeUnit.SECONDS)) null else process.inputStream.bufferedReader().readText().trim().takeIf { it.isNotEmpty() }
        } finally {
            process.destroy()
        }
    }

    private const val AVD_NAME = "ro.boot.qemu.avd_name"
    private const val BOOT_ID = "/proc/sys/kernel/random/boot_id"
}
