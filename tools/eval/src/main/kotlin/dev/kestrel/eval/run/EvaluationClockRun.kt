package dev.kestrel.eval.run

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.hook.HookError
import dev.kestrel.eval.hook.HookLost
import dev.kestrel.eval.hook.Hooks
import dev.kestrel.eval.task.PhoneAlarmStore
import dev.kestrel.eval.task.RunScope
import dev.kestrel.eval.task.TimerCleanup

internal object EvaluationClockRun {
    fun start(scope: RunScope) {
        if (!OwnerPhoneGuard.required(scope.device)) return
        if (scope.hooks.session == null) throw Refusal("Clock policy requires an evaluation session.")
        armRestore(scope)
        scope.restores.change("clock policy", "Close the evaluation session.") {
            scope.policyActive = true
            val answer = scope.hooks.clockPolicy("start", scope.runId)
            if (answer["clockPolicy"] != "installed" || answer["active"] != scope.runId) throw Refusal("Missing evaluation clock policy.")
        }
    }

    fun check(scope: RunScope) {
        if (!OwnerPhoneGuard.required(scope.device)) return
        if (!scope.policyActive) throw Refusal("Missing active clock policy.")
        val answer = scope.hooks.clockPolicy("state", scope.runId)
        if (answer["clockPolicy"] != "installed" || answer["active"] != scope.runId) throw Refusal("Evaluation clock policy lost.")
        val states = operations(answer["operations"])
        if (states.values.any { it != "none" } && scope.notes.containsKey("clockGrant")) {
            val path = answer["clockPath"]?.takeIf { it.matches(Regex("[A-Z_,]{1,600}")) } ?: "none"
            for (state in states.values.filter { it != "none" }) {
                scope.console.line("clock-operation=${state.takeIf { it in MODEL_STATES } ?: "unknown"} controls=$path")
            }
            // Kestrel's traces of its failed reads of the clock's list (plan 9C, Task 16): geometry and numbers only.
            answer["clockTraces"]?.takeIf { it != "none" && TRACES.matches(it) }?.split('~')?.forEach { scope.console.line("clock-trace=$it") }
            mirror(scope, states)
        }
    }

    // Each recorded operation of the run takes the state of its own grant, as the policy last gave it.
    private fun mirror(scope: RunScope, states: Map<String, String>) {
        val store = checkNotNull(scope.recovery)
        val record = store.read()
        store.write(record.copy(operations = record.operations.map { operation -> states[operation.grant]?.takeIf { it != "none" }?.let { operation.copy(modelState = it) } ?: operation }))
    }

    /** A SET_TIMER that Kestrel's policy recorded for the run instead of sending it (decision 19). */
    data class RecordedTimer(val seconds: Long, val skipUi: Boolean)

    /**
     * The SET_TIMER intents that the active run of [scope] asked for, which Kestrel's policy recorded instead of sending
     * them, in their order, or null when the policy's state does not give them.
     */
    fun recordedTimers(scope: RunScope): List<RecordedTimer>? {
        if (!OwnerPhoneGuard.required(scope.device) || !scope.policyActive) return null
        val answer = scope.hooks.clockPolicy("state", scope.runId)
        if (answer["clockPolicy"] != "installed" || answer["active"] != scope.runId) return null
        val timers = answer["timers"]?.takeIf(TIMERS::matches) ?: return null
        if (timers == "none") return emptyList()
        return timers.split(',').map { it.split(':') }.map { (seconds, skip) -> RecordedTimer(seconds.toLong(), skip == "skip") }
    }

    // The policy's `operations=<id>:<state>,…` (or `none`): each authorization of the run with its state.
    private fun operations(value: String?): Map<String, String> =
        value?.takeIf { it != "none" }?.split(',')?.associate { it.substringBefore(':') to it.substringAfter(':', "unknown") }.orEmpty()

    /**
     * Pushes the restore that removes the run's test alarms by its recovery record ([recover]), and above it the revocation
     * of the run's clock grants, which runs first. The removal runs only once the revocation is confirmed ([requireRevoked]):
     * a grant that is still usable could add an alarm after the reconciliation, which would then delete the record that
     * names it. So a failed revocation keeps the record, and the failure says to end the session first.
     */
    fun armAlarmRecovery(scope: RunScope, recover: () -> Unit) {
        scope.restores.push("the reserved alarms removed", "Close the run's evaluation session, then recover the A71 alarm run ${scope.runId} with clock-alarms recover.") {
            requireRevoked(scope)
            recover()
        }
        armRestore(scope)
    }

    /**
     * Confirms that no grant of [scope]'s run can be used any more, revoking them when that is not confirmed yet; else
     * throws. The revocation's answer is the run's final evidence, read under the policy's lock after any send in flight
     * (the review of plan 9C): its operations go into the recovery record, and the timers that it recorded instead of
     * sending them (decision 19) to the console.
     */
    fun requireRevoked(scope: RunScope) {
        if (!OwnerPhoneGuard.required(scope.device) || !scope.policyActive) return
        val ended = revoke(scope.hooks, scope.runId)
        scope.policyActive = false
        if (scope.notes.containsKey("clockGrant")) mirror(scope, operations(ended["operations"]))
        if (scope.notes.containsKey(TimerCleanup.GRANT)) scope.console.line("clock-timer=${ended["timers"]?.takeIf(TIMERS::matches) ?: "unknown"}")
    }

    /**
     * The standalone recovery of [run]'s alarms: [recover] runs only once [revokeEverywhere] has confirmed that no session
     * can use a grant of the run any more; otherwise the recovery record stays for the controller.
     */
    fun recoverEverywhere(hooks: Hooks, run: String, recover: () -> Unit) {
        revokeEverywhere(hooks, run)
        recover()
    }

    /**
     * After an interrupted evaluation (the standalone recovery): ends the grants of [run] in every open evaluation session,
     * before any reconciliation. A session without an owner phone's policy holds none; a policy that is missing authorizes
     * nothing; any answer that does not establish either stops the recovery, which then keeps the record.
     */
    fun revokeEverywhere(hooks: Hooks, run: String) {
        val list = hooks.customizationList()
        val ids = list["ids"]?.takeIf { it != "none" }?.split(',') ?: emptyList()
        // Every open session once, by a well-formed id, as many as the list counts: a cut or repeated list proves nothing.
        if (list["sessions"]?.toIntOrNull() != ids.size || ids.toSet().size != ids.size || !ids.all(SESSION::matches)) throw Refusal(NOT_REVOKED)
        for (id in ids) {
            val session = hooks.inSession(id)
            val state = try {
                session.clockPolicy("state", run)
            } catch (e: HookError) {
                if (e.message?.contains(NO_POLICY) == true) continue
                throw Refusal(NOT_REVOKED)
            }
            when (state["clockPolicy"]) {
                "missing" -> continue
                "installed" -> if (complete(state)["active"] == run) revoke(session, run)
                else -> throw Refusal(NOT_REVOKED)
            }
        }
    }

    // The policy's state when it is whole: every field of its answer, the active run either a run's id or `none`, and the
    // ended run likewise; a state cut short, such as one without its active run, could hide the run that must be revoked.
    private fun complete(state: HookAnswer): HookAnswer {
        if (STATE_FIELDS.any { state[it] == null }) throw Refusal(NOT_REVOKED)
        if (listOf("active", "ended").any { state[it].let { value -> value != "none" && !PhoneAlarmStore.RUN.matches(value!!) } }) throw Refusal(NOT_REVOKED)
        return state
    }

    // Revokes [run]'s grants in [hooks]' session, confirmed by the whole state read back, also after a lost answer: no run
    // is active, and the ended run is [run]. The answer is the run's final evidence.
    private fun revoke(hooks: Hooks, run: String): HookAnswer {
        val answer = try {
            hooks.clockPolicy("revoke", run)
        } catch (_: HookLost) {
            hooks.clockPolicy("state", run)
        } catch (_: HookError) {
            throw Refusal(NOT_REVOKED)
        }
        if (answer["clockPolicy"] != "installed" || complete(answer)["active"] != "none" || answer["ended"] != run) throw Refusal(NOT_REVOKED)
        return answer
    }

    private const val NOT_REVOKED = "The run's clock grants could not be revoked, so its test alarms were not reconciled and its recovery record is kept."

    // The debug hook's refusal for a session that has no owner phone's clock policy (CustomizationHooks.clock).
    private const val NO_POLICY = "No owner-phone evaluation clock policy"

    private val MODEL_STATES = setOf("launching", "launched", "moving", "saved", "done")
    private val TIMERS = Regex("""none|\d{1,6}:(skip|ui):(labelled|unlabelled)(,\d{1,6}:(skip|ui):(labelled|unlabelled)){0,4}""")
    private val STATE_FIELDS = listOf("clockPolicy", "active", "ended", "operations", "timer", "timers", "clockPath", "clockTraces")
    private val SESSION = Regex("[A-Za-z0-9]{1,64}")
    private val TRACES = Regex("[a-z0-9;,:^?|!~-]{1,40000}")

    fun armRestore(scope: RunScope) {
        if (!OwnerPhoneGuard.required(scope.device)) return
        scope.restores.push("evaluation clock grants revoked", "Close the evaluation session.") {
            if (scope.policyActive) {
                try {
                    if (scope.notes.containsKey("clockGrant") || scope.notes.containsKey(TimerCleanup.GRANT)) check(scope)
                } finally {
                    requireRevoked(scope)
                }
            }
        }
    }
}
