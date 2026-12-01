package dev.kestrel.app.debug

import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.app.debug.TestHooks.HookError

/** The rules of `customization-eval`'s arguments (main spec 22.9.1; plan 8C). */
internal object CustomizationHookAnswers {
    private val FIXTURE = Regex("[a-z0-9-]{1,40}")

    /** A fixture's name, a folder of `eval/customizations/`, or null for `none`. */
    fun fixture(raw: String?): String? = when (val name = raw?.trim()) {
        null, "none" -> null
        else -> name.takeIf(FIXTURE::matches) ?: throw HookError("add --es fixture none or a fixture's name of letters, digits and -")
    }

    /** A session's safety overrides from `--es mode` and `--es agentFree` (a list of packages split by commas). */
    fun overrides(mode: String?, agentFree: String?): RoundOverrides {
        val packages = agentFree.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (mode != null && mode !in RoundOverrides.MODES) throw HookError("add --es mode with one of ${RoundOverrides.MODES.keys.joinToString()}")
        return RoundOverrides(mode, packages)
    }

    /** The first 12 hexadecimal characters of SHA-256 over [parts], each followed by a line feed. */
    fun hash(parts: List<String>): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        parts.forEach { digest.update((it + "\n").encodeToByteArray()) }
        return digest.digest().joinToString("") { "%02x".format(it) }.take(12)
    }
}
