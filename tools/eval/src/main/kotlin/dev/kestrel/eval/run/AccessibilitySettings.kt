package dev.kestrel.eval.run

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

/**
 * A device's accessibility settings (plan 8C; review I1 of Task 14's re-check), saved before a run that may change them
 * and put back after it by the one rule that every script follows: Get-AccessibilitySettings and
 * Restore-AccessibilitySettings of scripts\lib\Kestrel.ps1, which put the list of services back first, read again what
 * Android changed while it applied the list, wait for the unbind and bind Kestrel's service again when it was on.
 */
interface AccessibilitySettings {
    /** The settings' names and values now. */
    fun save(): Map<String, String>

    /** Puts [saved] back; false when a setting did not come back, after the script's warning said what to do. */
    fun restore(saved: Map<String, String>): Boolean
}

/**
 * [AccessibilitySettings] of the device [serial] through scripts\accessibility-settings.ps1, with its file in [work]. The
 * script's output, which holds only the settings' names and values and what to do, goes to [console] when a step fails.
 */
class ScriptAccessibilitySettings(
    private val scripts: HostScripts,
    private val serial: String,
    private val work: Path,
    private val console: Console,
) : AccessibilitySettings {
    override fun save(): Map<String, String> {
        val file = file()
        val result = scripts.run(SCRIPT, listOf("-Serial", serial, "-Save", file.toString()), TIMEOUT)
        if (result.exitCode != 0) {
            report(result.out + result.err)
            error("scripts\\$SCRIPT could not read the accessibility settings of $serial (exit code ${result.exitCode})")
        }
        return decode(Files.readString(file))
    }

    override fun restore(saved: Map<String, String>): Boolean {
        val file = file()
        Files.writeString(file, encode(saved))
        val result = scripts.run(SCRIPT, listOf("-Serial", serial, "-Restore", file.toString()), TIMEOUT)
        if (result.exitCode != 0) report(result.out + result.err)
        return result.exitCode == 0
    }

    private fun file(): Path = Files.createDirectories(work).resolve(FILE)

    private fun report(output: String) = output.lines().filter { it.isNotBlank() }.forEach(console::warn)

    override fun toString(): String = "ScriptAccessibilitySettings"

    companion object {
        const val SCRIPT = "accessibility-settings.ps1"
        private const val FILE = "accessibility-settings.json"

        // Connect-AccessibilityService waits up to 30 s for the off and 30 s for the bind; the script starts in a few seconds.
        private val TIMEOUT = 3.minutes

        /** The script's file: a JSON object of the settings' names and values, in their order. */
        fun decode(json: String): Map<String, String> =
            Json.parseToJsonElement(json).jsonObject.entries.associate { (name, value) -> name to value.jsonPrimitive.content }

        fun encode(settings: Map<String, String>): String = JsonObject(settings.mapValues { JsonPrimitive(it.value) }).toString()
    }
}
