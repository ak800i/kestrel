package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.hook.HookError
import dev.kestrel.eval.hook.HookLost
import dev.kestrel.eval.hook.HookSilent
import dev.kestrel.eval.hook.Hooks

/**
 * Recovery's question about one attempt (plan 9B, decision 24 and R2-1): did Kestrel commit it? It reopens the trial's
 * session when Kestrel no longer has it open (with the device check's attestation of the reopen), and answers from the
 * session's own record: [ACCEPTED] for an attempt that Kestrel committed; [NOT_ACCEPTED] only when the session is open,
 * its record was read, the attempt is absent and no command ran since the newest acceptance; [UNKNOWN] otherwise, when
 * the session cannot be reopened, the record cannot be read, or a command ran since. An unknown attempt is never retried.
 */
class BenchmarkAttemptState(private val hooks: Hooks, private val attest: (session: String, bound: String) -> Unit) {
    fun of(session: String, attempt: String): String = try {
        if (session !in openSessions()) {
            attest(session, BOUND_REOPEN)
            if (hooks.benchmarkReopen(session)["reopened"] != "yes") throw HookError("the session $session did not reopen")
        }
        val answer = hooks.benchmarkAttempt(session, attempt)
        when {
            answer.text.startsWith("accepted ") -> ACCEPTED
            answer.text.startsWith("not-accepted ") && answer["commands-since"] == "0" -> NOT_ACCEPTED
            else -> UNKNOWN
        }
    } catch (e: HookError) {
        UNKNOWN
    } catch (e: HookLost) {
        UNKNOWN
    } catch (e: HookSilent) {
        UNKNOWN
    } catch (e: Refusal) {
        UNKNOWN
    }

    private fun openSessions(): Set<String> = hooks.customizationList()["ids"].orEmpty().split(',').filter { it.isNotEmpty() && it != "none" }.toSet()

    companion object {
        const val ACCEPTED = "accepted"
        const val NOT_ACCEPTED = "not-accepted"
        const val UNKNOWN = "unknown"
        const val BOUND_REOPEN = "reopen"
    }
}
