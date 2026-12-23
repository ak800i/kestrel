package dev.kestrel.app.debug

import android.content.Context
import android.os.Build
import dev.kestrel.privacy.settings.SettingsStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Whether this device's evaluation sessions close the clock (plan 9C, decision 14), which Kestrel decides by itself, never
 * by what a hook's caller says: a session is [protects] unless the device is positively one of the registered test AVDs
 * (scripts\lib\test-avds.json, which the debug build carries as its asset [ASSET]): an emulator's hardware whose AVD name
 * is a registered one. A phone, an unknown emulator and a device whose AVD name cannot be read are protected. A protected
 * session holds [SessionClockPolicy] from its creation on, and opens with it again after a restart, so that a policy that
 * was lost denies.
 */
internal class EvaluationClockProtection(val protects: Boolean, private val clock: PolicyClock) {
    /** Installs a new session's policy when the device is protected, before any model action. */
    suspend fun created(settings: SettingsStore) {
        if (protects) SessionClockPolicy(settings, clock).install()
    }

    /** The policy of a session over [settings], created or opened again; none on a registered test AVD. */
    fun policy(settings: SettingsStore): SessionClockPolicy? = if (protects) SessionClockPolicy(settings, clock) else null

    companion object {
        /** The debug build's copy of the test AVDs' registry. */
        const val ASSET = "testavds/test-avds.json"

        /** The rule: only an emulator ([VoiceHooks.emulator]) whose AVD [avd] is one of [registered] is not protected. */
        fun of(hardware: String, avd: String?, registered: Set<String>, clock: PolicyClock) =
            EvaluationClockProtection(!(VoiceHooks.emulator(hardware) && !avd.isNullOrEmpty() && avd in registered), clock)

        /** The registered AVDs' names of the registry's [json]; none when it cannot be read, which protects. */
        fun registered(json: String?): Set<String> = runCatching {
            Json.parseToJsonElement(json!!).jsonObject.getValue("avds").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }.toSet()
        }.getOrDefault(emptySet())

        /** This device's protection, by its hardware, its AVD name (`ro.boot.qemu.avd_name`) and the registry's asset. */
        fun ofDevice(context: Context): EvaluationClockProtection {
            val json = runCatching { context.assets.open(ASSET).bufferedReader().use { it.readText() } }.getOrNull()
            return of(Build.HARDWARE, property("ro.boot.qemu.avd_name"), registered(json), PolicyClock.ofDevice(context))
        }

        // Android's system property [name], or null when it cannot be read.
        private fun property(name: String): String? = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as String
        }.getOrNull()
    }
}
