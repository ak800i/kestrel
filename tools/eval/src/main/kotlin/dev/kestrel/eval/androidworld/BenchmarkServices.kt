package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.Dumps
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.waitUntil
import dev.kestrel.eval.hook.HookError
import dev.kestrel.eval.hook.HookLost
import dev.kestrel.eval.hook.HookSilent
import dev.kestrel.eval.hook.Hooks
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * Kestrel's accessibility service and AndroidWorld's forwarder on kestrel-aw (plan 9B, decisions 9 and 13): [ensure] sets
 * both in the secure setting when Kestrel's is missing ([AccessibilityServices]), reads it back and waits until Kestrel's
 * service is bound; [forwarderHash] reads the installed forwarder's SHA-256, and [checkForwarder] compares it with the
 * app-data lock's `forwarder` section, aborting the run on any difference.
 */
class BenchmarkServices(private val device: Device, private val hooks: Hooks, private val clock: Clock) {
    /** Sets both services when Kestrel's is not in the setting; returns whether it had to. */
    fun ensure(): Boolean {
        val current = device.read("settings get secure $SETTING").joinToString("").trim()
        val change = AccessibilityServices.both(current, forwarderInstalled())
        if (change.setting != current) {
            // A forwarder that Android unbound keeps its process, whose old instance goes on sending empty forests
            // beside the new one's, so a forwarder that the setting adds starts in a process of its own.
            if (AccessibilityServices.adds(current, change.setting, AccessibilityServices.FORWARDER)) {
                device.idempotent("am force-stop $FORWARDER_PACKAGE")
            }
            device.idempotent("settings put secure $SETTING ${change.setting}")
            device.idempotent("settings put secure accessibility_enabled 1")
            val back = device.read("settings get secure $SETTING").joinToString("").trim()
            if (back != change.setting) throw Refusal("The accessibility services did not read back on ${device.serial} as set.")
        }
        val bound = clock.waitUntil(BIND, EVERY) { deadline ->
            try {
                hooks.until(deadline).state()["screen"] == "on"
            } catch (e: HookLost) {
                false
            } catch (e: HookError) {
                false
            } catch (e: HookSilent) {
                false
            }
        }
        if (!bound) throw Refusal("Kestrel's accessibility service on ${device.serial} was not bound within ${BIND.inWholeSeconds} s.")
        return change.restored
    }

    fun forwarderInstalled(): Boolean = Dumps.packageListed(device.read("pm list packages $FORWARDER_PACKAGE"), FORWARDER_PACKAGE)

    /** The installed forwarder's SHA-256, or null when it is not installed. */
    fun forwarderHash(): String? {
        if (!forwarderInstalled()) return null
        val path = device.read("pm path $FORWARDER_PACKAGE").firstOrNull { it.startsWith("package:") }?.removePrefix("package:")?.trim()
            ?: throw BenchmarkAbort("The forwarder's APK could not be found on ${device.serial} (plan 9B, decision 13).")
        return device.read("sha256sum '$path'").firstOrNull()?.substringBefore(' ')?.takeIf { SHA256.matches(it) }
            ?: throw BenchmarkAbort("The forwarder's APK could not be hashed on ${device.serial} (plan 9B, decision 13).")
    }

    /** The installed forwarder's hash, checked against [lock]'s `forwarder` section; an installed forwarder that the lock does not record aborts. */
    fun checkForwarder(lock: Path): String? {
        val installed = forwarderHash() ?: return null
        val recorded = if (Files.isRegularFile(lock)) JSON.decodeFromString(AppDataLock.serializer(), Files.readString(lock)).forwarder?.sha256 else null
        if (recorded == null) throw BenchmarkAbort("The forwarder is installed on ${device.serial}, but $lock records none (plan 9B, decision 27, B4F).")
        if (recorded != installed) throw BenchmarkAbort("The installed forwarder ($installed) is not the one that $lock records ($recorded) (plan 9B, decision 13).")
        return installed
    }

    /** The parts of `tools\androidworld\app-data.lock.json` that the bridge reads (plan 9B, decision 13). */
    @Serializable
    data class AppDataLock(val forwarder: Locked? = null)

    @Serializable
    data class Locked(val sha256: String)

    companion object {
        const val SETTING = "enabled_accessibility_services"
        const val FORWARDER_PACKAGE = "com.google.androidenv.accessibilityforwarder"

        /** The app-data lock, from the repository's root. */
        const val LOCK = "tools/androidworld/app-data.lock.json"
        private val BIND = 30.seconds
        private val EVERY = 1.seconds
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
