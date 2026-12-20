package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Refusal
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

/**
 * The Kestrel part of a trial's `manifest.json` (plan 9B, decision 21), which is authoritative (R2-8): `open` sends the
 * benchmark session's overrides from it, reads Kestrel's stored overrides back and compares them, uses its model for every
 * command, and refuses an installed Kestrel that is not the build that it names. A probe's minimal manifest (decision 27,
 * B2) holds this part only; a trial's runner adds AndroidWorld's parts, which this reader leaves to the runner.
 */
@Serializable
data class BenchmarkManifest(val kind: String, val kestrel: Kestrel) {
    @Serializable
    data class Kestrel(
        /** The commit that the installed debug build was built from, as its `state` hook answers it. */
        val commit: String,
        /** The SHA-256 of the installed APK, as `pm path dev.kestrel` names it. */
        val apkSha256: String,
        /** `a` (as shipped) or `b` (screen-only, the data tools off), decision 20. */
        val configuration: String,
        /** The model of every command, or null for the profile's own. */
        val model: String? = null,
        val overrides: Overrides,
        /** The limits of every command but its replies, which each task's budget gives (decision 23). */
        val limits: Limits,
        /** The host's device check of kestrel-aw when the manifest was written, as `device-check` printed it. */
        val deviceCheck: String? = null,
    )

    /** The benchmark session's overrides (decision 2, 6 and 20), each as Kestrel's `customization-eval do=open` takes it. */
    @Serializable
    data class Overrides(
        val mode: String,
        val screenshots: String,
        val testMode: String,
        val dataTools: String,
        val routeLearning: String? = null,
    ) {
        /** The extras of `do=open`. */
        fun extras(): Map<String, String> = linkedMapOf("mode" to mode, "screenshots" to screenshots, "testMode" to testMode, "dataTools" to dataTools).apply {
            routeLearning?.let { put("routeLearning", it) }
        }

        /** The `overrides=` that Kestrel answers for a session with these overrides, its open, reopen and state alike. */
        fun stored(): String = "mode:$mode,screenshots:$screenshots,testMode:$testMode,dataTools:$dataTools,benchmark:yes" +
            routeLearning?.let { ",routeLearning:$it" }.orEmpty()
    }

    @Serializable
    data class Limits(val minutes: Int, val credits: String) {
        /** `conversation-type --es limits` for a task with [replies], its budget in Kestrel's steps. */
        fun forReplies(replies: Int): String = "replies=$replies,minutes=$minutes,credits=$credits"
    }

    init {
        if (!COMMIT.matches(kestrel.commit)) throw Refusal("The manifest's Kestrel commit '${kestrel.commit}' is not a commit.")
        if (!SHA256.matches(kestrel.apkSha256)) throw Refusal("The manifest's Kestrel APK hash '${kestrel.apkSha256}' is not a SHA-256.")
        val overrides = kestrel.overrides
        val expectedLearning = if (kind == "round" || kind == "final") "auto" else null
        if (overrides.routeLearning != expectedLearning) throw Refusal("A $kind trial requires routeLearning=${expectedLearning ?: "unset"}.")
        if (overrides.mode != FULL_AUTO || overrides.screenshots != ALL || overrides.testMode != OFF) {
            throw Refusal("A benchmark session runs in full-auto with screenshots of all apps and test mode off (plan 9B, decisions 2 and 6), not ${overrides.stored()}.")
        }
        val tools = CONFIGURATIONS[kestrel.configuration] ?: throw Refusal("The manifest's configuration is a or b (plan 9B, decision 20), not ${kestrel.configuration}.")
        if (overrides.dataTools != tools) throw Refusal("Configuration ${kestrel.configuration} runs with the data tools $tools, not ${overrides.dataTools} (plan 9B, decision 20).")
        if (kestrel.limits.minutes !in 1..MAX_MINUTES) throw Refusal("A command's working minutes are 1 to $MAX_MINUTES, not ${kestrel.limits.minutes}.")
        if (kestrel.limits.credits != NO_LIMIT) throw Refusal("A benchmark command's AI Credits have no limit (plan 9B, decision 23), not ${kestrel.limits.credits}.")
    }

    companion object {
        const val FILE = "manifest.json"

        /** The kind of a probe's minimal manifest (decision 27, B2). */
        const val PROBE = "probe"

        /** The kind of the setup's folders (the forwarder's record, the platform gate and AndroidWorld's setup). */
        const val SETUP = "setup"
        const val FULL_AUTO = "full-auto"
        const val ALL = "all"
        const val OFF = "off"
        const val NO_LIMIT = "none"
        const val MAX_MINUTES = 60
        private val CONFIGURATIONS = mapOf("a" to "on", "b" to "off")
        private val COMMIT = Regex("[0-9a-f]{40}")
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val JSON = Json { ignoreUnknownKeys = true }

        /** The manifest of the trial in [folder]; a refusal when it is missing or does not read. */
        fun read(folder: Path): BenchmarkManifest {
            val file = folder.resolve(FILE)
            if (!Files.isRegularFile(file)) throw Refusal("The trial's folder $folder holds no $FILE (plan 9B, decision 21; a probe's is written first, decision 27, B2).")
            return try {
                JSON.decodeFromString(serializer(), Files.readString(file))
            } catch (e: SerializationException) {
                throw Refusal("The trial's $FILE in $folder does not read: ${e.message}")
            } catch (e: IllegalArgumentException) {
                throw Refusal("The trial's $FILE in $folder does not read: ${e.message}")
            }
        }
    }
}
