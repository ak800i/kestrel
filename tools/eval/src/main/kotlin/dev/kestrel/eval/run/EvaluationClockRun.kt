package dev.kestrel.eval.run

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.hook.HookClient
import dev.kestrel.eval.hook.HookError
import dev.kestrel.eval.hook.HookLost
import dev.kestrel.eval.hook.Hooks
import dev.kestrel.eval.task.PhoneAlarmRecord
import dev.kestrel.eval.task.PhoneAlarmStore
import dev.kestrel.eval.task.PhoneOperation
import dev.kestrel.eval.task.RunScope
import dev.kestrel.eval.task.SetupFailed
import dev.kestrel.eval.task.TimerCleanup
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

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
        val states = granted(scope, answer)
        if (states.values.any { it != "none" }) {
            val path = answer["clockPath"]?.takeIf { it.matches(Regex("[A-Z_,]{1,600}")) } ?: "none"
            for (state in states.values.filter { it != "none" }) {
                scope.console.line("clock-operation=${state.takeIf { it in MODEL_STATES } ?: "unknown"} controls=$path")
            }
            // Kestrel's traces of its failed reads of the clock's list (plan 9C, Task 16): geometry and numbers only.
            answer["clockTraces"]?.takeIf { it != "none" && TRACES.matches(it) }?.split('~')?.forEach { scope.console.line("clock-trace=$it") }
            mirror(scope, states, revoked = false)
        }
    }

    // Each recorded operation of the run takes the state of its own grant, as the policy last gave it.
    private fun mirror(scope: RunScope, states: Map<String, String>, revoked: Boolean) = mirror(checkNotNull(scope.recovery), states, revoked)

    // A grant that the policy names reached Kestrel, so it is no longer pending. Once the revocation is confirmed, a grant
    // still pending that the policy does not name never reached Kestrel and can no longer reach it while that run is active:
    // it authorized nothing, so its operation leaves the record (1.2.3).
    private fun mirror(store: PhoneAlarmStore, states: Map<String, String>, revoked: Boolean) {
        val record = store.read()
        val operations = record.operations.mapNotNull { operation ->
            val state = operation.grant?.let(states::get)
            when {
                state != null -> operation.copy(modelState = state.takeIf { it != "none" } ?: operation.modelState, grantPending = false)
                revoked && operation.grantPending -> null
                else -> operation
            }
        }
        store.write(record.copy(operations = operations))
    }

    // The policy's operations of the run, which must name the grants that the recovery record holds (the review of plan
    // 9C): a grant that the policy does not name, or one that the record does not, is no evidence of either; only a grant
    // whose receipt the record does not know yet may be missing (1.2.3). A run whose setup granted no alarm, such as the
    // timer task's or any other task's, has no record of grants, so its policy must answer exactly `none` (the review of
    // 23cca8b1..3f03015e).
    private fun granted(scope: RunScope, answer: HookAnswer): Map<String, String> {
        val states = operations(answer["operations"])
        val recorded = if (scope.notes.containsKey("clockGrant")) checkNotNull(scope.recovery).read().operations else emptyList()
        requireNamed(states, recorded, scope.runId, listOfNotNull(scope.hooks.session))
        return states
    }

    private fun requireNamed(states: Map<String, String>, recorded: List<PhoneOperation>, run: String, sessions: List<String>) {
        val grants = recorded.mapNotNull { it.grant }
        val received = recorded.filter { it.grant != null && !it.grantPending }.mapNotNull { it.grant }
        if (grants.toSet().size != grants.size || !grants.containsAll(states.keys) || !states.keys.containsAll(received)) throw Refusal(unmatched(run, sessions))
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

    // The policy's `operations=<id>:<state>,…` (or `none`): each authorization of the run with its state, read strictly:
    // a malformed entry, an unknown state or a repeated id refuses the whole answer (the review of plan 9C).
    private fun operations(value: String?): Map<String, String> {
        if (value == null || !OPERATIONS.matches(value)) throw Refusal(MALFORMED)
        if (value == "none") return emptyMap()
        val entries = value.split(',').map { it.substringBefore(':') to it.substringAfter(':') }
        if (entries.map { it.first }.toSet().size != entries.size) throw Refusal(MALFORMED)
        return entries.toMap()
    }

    /**
     * Refuses a policy whose answer does not name the recording-only timer capability (the review of plan 9C): an older
     * Kestrel build answers as installed and active but really sends SET_TIMER, which on the A71 starts a timer that rings
     * until someone dismisses it (decision 19). [what] says where the answer came from.
     */
    fun requireRecordingTimers(answer: HookAnswer, what: String) {
        if (answer["timerPolicy"] != TIMER_POLICY) {
            throw Refusal("Kestrel's clock policy in $what does not record timers instead of sending them (timerPolicy=$TIMER_POLICY), so its build could start a real timer on the A71; install this build first.")
        }
    }

    /** The end of a grant that its setup gives right before its run: the run's command limit, and the setup's steps after the grant. */
    fun grantUntil(now: Instant): Instant = now.plus(Runner.LIMIT.plus(AFTER_GRANT).toJavaDuration())

    /**
     * The latest instant at which Kestrel accepts a grant whose setup read the device's time [checked], and which it issues
     * to the hook [sinceCheck] later by this computer's clock (the review of plan 9C's round 5): one hook call
     * ([HookClient.TIMEOUT]) after the issue, by the device's time, so that the recovery record's write and a slow
     * device's reads before the issue do not count against it, and a grant that arrives later is still refused. The
     * device's time counts whole seconds, so it gets one more. meetings-alarms gives its setup's bound instead
     * ([dev.kestrel.eval.task.ReservedAlarmTimes]).
     */
    fun grantCutoff(checked: Instant, sinceCheck: Duration): Instant = checked.plus((sinceCheck + HookClient.TIMEOUT + 1.seconds).toJavaDuration())

    /**
     * Grants the alarm of [operation] in Kestrel's policy with [fields], after it is recorded in [record], the run's
     * recovery record in [store] (decision 9), with its grant pending until the hook's answer says that Kestrel received
     * it (1.2.3). The grant's cutoff ([cutoff]) is read right before the hook call, after the record's write. Kestrel's
     * refusal, such as of a grant that reached it after its cutoff, changes nothing in its policy, so the operation leaves
     * the record again and the setup fails; a lost answer, or an evaluation that ends during the call, keeps it pending,
     * and the revocation's evidence settles it.
     */
    fun grantAlarm(scope: RunScope, store: PhoneAlarmStore, record: PhoneAlarmRecord, operation: PhoneOperation, fields: Map<String, String>, cutoff: () -> Instant) {
        require(operation.grant != null)
        store.write(record.copy(operations = record.operations + operation.copy(grantPending = true)))
        scope.notes["clockGrant"] = scope.runId
        val granted = try {
            scope.hooks.clockPolicy("grant", scope.runId, fields + ("cutoff" to "${cutoff()}"))
        } catch (e: HookError) {
            store.write(record)
            throw SetupFailed("Kestrel's clock policy refused the run's alarm grant: ${e.message}")
        }
        check(granted["clockPolicy"] == "installed" && granted["active"] == scope.runId)
        store.write(record.copy(operations = record.operations + operation.copy(grantPending = false)))
    }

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
        val states = granted(scope, ended)
        if (scope.notes.containsKey("clockGrant")) mirror(scope, states, revoked = true)
        if (scope.notes.containsKey(TimerCleanup.GRANT)) scope.console.line("clock-timer=${ended["timers"]?.takeIf(TIMERS::matches) ?: "unknown"}")
    }

    /**
     * The standalone recovery of [run]'s alarms, whose record [store] holds: [recover] runs only once [revokeEverywhere] has
     * confirmed that no session can use a grant of the run any more; otherwise the recovery record stays for the
     * controller. The operations that the revocation names, the run's final evidence, go into the record first, so that the
     * recovery knows which of them an interruption may have left in the clock's editor (the review of plan 9C's round 5),
     * and a grant that never reached Kestrel leaves it (1.2.3).
     */
    fun recoverEverywhere(hooks: Hooks, store: PhoneAlarmStore, run: String, recover: () -> Unit) {
        revokeEverywhere(hooks, run)?.let { revoked ->
            requireNamed(revoked.operations, store.read().operations, run, revoked.sessions)
            mirror(store, revoked.operations, revoked = true)
        }
        recover()
    }

    /** The operations of a revoked run, as the open [sessions] that ran it name them. */
    data class Revoked(val operations: Map<String, String>, val sessions: List<String>)

    /**
     * After an interrupted evaluation (the standalone recovery): ends the grants of [run] in every open evaluation session,
     * before any reconciliation. A session without an owner phone's policy holds none; a policy that is missing authorizes
     * nothing; any answer that does not establish either stops the recovery, which then keeps the record. The operations
     * of the run, as the session that ran it names them after its revocation, or null when no open session names the run.
     */
    fun revokeEverywhere(hooks: Hooks, run: String): Revoked? {
        val list = hooks.customizationList()
        val ids = list["ids"]?.takeIf { it != "none" }?.split(',') ?: emptyList()
        // Every open session once, by a well-formed id, as many as the list counts: a cut or repeated list proves nothing.
        if (list["sessions"]?.toIntOrNull() != ids.size || ids.toSet().size != ids.size || !ids.all(SESSION::matches)) throw Refusal(NOT_REVOKED)
        val evidence = mutableListOf<Map<String, String>>()
        val named = mutableListOf<String>()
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
                "installed" -> {
                    val whole = complete(state)
                    // A session's operations are its active run's, or without one its ended run's.
                    if (whole["active"] == run) {
                        evidence += operations(revoke(session, run)["operations"])
                        named += id
                    } else if (whole["active"] == "none" && whole["ended"] == run) {
                        evidence += operations(whole["operations"])
                        named += id
                    }
                }
                else -> throw Refusal(NOT_REVOKED)
            }
        }
        if (evidence.distinct().size > 1) throw Refusal(unmatched(run, named))
        return evidence.firstOrNull()?.let { Revoked(it, named) }
    }

    // The policy's state when it is whole: every field of its answer, the active run either a run's id or `none`, and the
    // ended run likewise; a state cut short, such as one without its active run, could hide the run that must be revoked.
    private fun complete(state: HookAnswer): HookAnswer {
        if (STATE_FIELDS.any { state[it] == null }) throw Refusal(NOT_REVOKED)
        if (listOf("active", "ended").any { state[it].let { value -> value != "none" && !PhoneAlarmStore.RUN.matches(value!!) } }) throw Refusal(NOT_REVOKED)
        operations(state["operations"])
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

    private const val MALFORMED = "Kestrel's clock policy answered operations that are not well formed, so they are no evidence of the run."

    // The refusal of operations that do not name the run's recorded grants, with the way to end it: once the sessions that
    // name the run are closed, no session holds its grants, and the recovery reconciles by the record alone.
    private fun unmatched(run: String, sessions: List<String>): String {
        val close = sessions.ifEmpty { listOf("<the session's id from customization-eval -Do list>") }
            .joinToString(" and ") { "scripts\\hook.ps1 -Serial <the A71's serial> -Command customization-eval -Do close -Session $it" }
        return "Kestrel's clock policy did not name exactly the run's recorded grants, so its operations are no evidence of the run, " +
            "and its recovery record is kept. Close the evaluation session that holds the run with $close, " +
            "then run scripts\\eval.ps1 clock-alarms recover --device <the A71's serial> --run $run again."
    }

    /** The recording-only timer capability that the evaluation requires of Kestrel's policy on the A71 (SessionClockPolicy.TIMER_POLICY). */
    const val TIMER_POLICY = "record-1"

    // The setup's steps that may follow a grant before its run starts.
    private val AFTER_GRANT = 5.minutes

    private const val NOT_REVOKED = "The run's clock grants could not be revoked, so its test alarms were not reconciled and its recovery record is kept."

    // The debug hook's refusal for a session that has no owner phone's clock policy (CustomizationHooks.clock).
    private const val NO_POLICY = "No owner-phone evaluation clock policy"

    private val MODEL_STATES = setOf("launching", "launched", "moving", "saved", "done")
    private val OPERATIONS = Regex("""none|[A-Za-z0-9_-]{1,80}:(none|launching|launched|moving|saved|done)(,[A-Za-z0-9_-]{1,80}:(none|launching|launched|moving|saved|done)){0,49}""")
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
