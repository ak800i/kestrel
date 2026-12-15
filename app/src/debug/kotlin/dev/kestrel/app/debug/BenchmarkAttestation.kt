package dev.kestrel.app.debug

import dev.kestrel.app.debug.TestHooks.HookError
import kotlin.math.abs

/**
 * The device attestations of the benchmark sessions (plan 9B, decision 6 and R2-4), in memory only, so that a restart of
 * Kestrel's process forgets them: `:tools:eval`'s host-side check (`BenchmarkDeviceCheck`) reads the AVD's name, its SIM
 * and its accounts through adb and sends `benchmark-attest` with the boot id and the uptime that it read in the same check.
 * Kestrel keeps one attestation for the session and the operation that it names ([OPEN] with the session [NEW], [REOPEN],
 * or a command's attempt id) only when the boot id equals its own ([bootId]) and its own uptime ([uptimeMillis]) lies at
 * most [FRESH_MILLIS] from the attested one; a benchmark session's open or reopen with test mode off and each command of
 * such a session consume the matching one ([consume]), which must still be of this boot and that fresh. An attempt whose
 * command consumed its attestation is remembered ([consumedBy]), so that its rounds may lift test mode.
 */
internal class BenchmarkAttestation(private val bootId: () -> String?, private val uptimeMillis: () -> Long) {
    private class Held(val bootId: String, val uptimeMillis: Long)

    private val held = mutableMapOf<Pair<String, String>, Held>()
    private val consumed = mutableSetOf<Pair<String, String>>()

    /** Keeps the attestation of [session] for [bound]; throws [HookError] with the reason when it is refused. */
    @Synchronized
    fun attest(session: String, bound: String, bootId: String?, uptimeMillis: Long?, result: String?): String {
        if (result != PASS) throw HookError("the attestation's result is not pass")
        if (session != NEW && !SESSION.matches(session)) throw HookError("add --es session with the session's id, or new for an open")
        if ((session == NEW) != (bound == OPEN) || !(bound == OPEN || bound == REOPEN || ATTEMPT.matches(bound))) {
            throw HookError("add --es bound open with the session new, or reopen or an attempt's id with the session's id")
        }
        val own = this.bootId() ?: throw HookError("Kestrel cannot read this device's boot id")
        if (bootId != own) throw HookError("the attestation is of another boot")
        if (uptimeMillis == null || abs(this.uptimeMillis() - uptimeMillis) > FRESH_MILLIS) throw HookError("the attestation is not fresh")
        held[session to bound] = Held(own, uptimeMillis)
        return "attested session=$session bound=$bound"
    }

    /** Whether a matching, fresh attestation of this boot was there for [session] and [bound]; it is used up either way. */
    @Synchronized
    fun consume(session: String, bound: String): Boolean {
        val attestation = held.remove(session to bound) ?: return false
        if (bootId() != attestation.bootId || abs(uptimeMillis() - attestation.uptimeMillis) > FRESH_MILLIS) return false
        if (ATTEMPT.matches(bound) && bound != REOPEN && bound != OPEN) consumed += session to bound
        return true
    }

    /** Whether the command of [attempt] in [session] consumed its attestation in this process. */
    @Synchronized
    fun consumedBy(session: String, attempt: String?): Boolean = attempt != null && (session to attempt) in consumed

    companion object {
        const val PASS = "pass"
        const val OPEN = "open"
        const val REOPEN = "reopen"

        /** The session of an open's attestation, which has no session yet. */
        const val NEW = "new"

        /** How far apart Kestrel's uptime and the attested one may be. */
        const val FRESH_MILLIS = 120_000L

        /** An attempt's id: 1 to 64 letters, digits, '-' and '_'. */
        val ATTEMPT = Regex("[A-Za-z0-9_-]{1,64}")
        private val SESSION = Regex("[0-9a-f]{32}")

        /** The process's one set of attestations, over this device's boot id and uptime. */
        val current = BenchmarkAttestation(BenchmarkDevice::bootId, android.os.SystemClock::elapsedRealtime)
    }
}
