package dev.kestrel.eval.run

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.task.RunScope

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
            val store = checkNotNull(scope.recovery)
            val record = store.read()
            store.write(record.copy(operations = record.operations.map { operation -> states[operation.grant]?.takeIf { it != "none" }?.let { operation.copy(modelState = it) } ?: operation }))
        }
    }

    // The policy's `operations=<id>:<state>,…` (or `none`): each authorization of the run with its state.
    private fun operations(value: String?): Map<String, String> =
        value?.takeIf { it != "none" }?.split(',')?.associate { it.substringBefore(':') to it.substringAfter(':', "unknown") }.orEmpty()

    private val MODEL_STATES = setOf("launching", "launched", "moving", "saved", "done")
    private val TRACES = Regex("[a-z0-9;,:^?|!~-]{1,40000}")

    fun armRestore(scope: RunScope) {
        if (!OwnerPhoneGuard.required(scope.device)) return
        scope.restores.push("evaluation clock grants revoked", "Close the evaluation session.") {
            if (scope.policyActive) {
                try {
                    if (scope.notes.containsKey("clockGrant")) check(scope)
                } finally {
                    val answer = scope.hooks.clockPolicy("revoke", scope.runId)
                    if (answer["clockPolicy"] != "installed" || answer["active"] != "none") throw Refusal("Could not revoke clock grants.")
                    scope.policyActive = false
                }
            }
        }
    }
}
