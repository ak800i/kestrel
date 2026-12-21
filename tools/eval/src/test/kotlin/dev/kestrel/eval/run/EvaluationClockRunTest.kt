package dev.kestrel.eval.run

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.task.FakeRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EvaluationClockRunTest {
    private val phone = FakeRun(DeviceKind.A71)
    private val scope = phone.sessionScope()
    private var installed = true
    private var active: String? = null
    private val calls = mutableListOf<String>()

    init {
        phone.adb.hook("CUSTOMIZATION_EVAL") { extras ->
            check(extras["session"] == "s1")
            val action = extras.getValue("action")
            calls += action
            if (action == "start") active = extras["run"]
            if (action == "revoke") active = null
            "clockPolicy=${if (installed) "installed" else "missing"} active=${active ?: "none"} operations=none"
        }
    }

    @Test fun aMissingPolicyRefusesTheFirstRun() {
        installed = false
        assertThrows(Refusal::class.java) { EvaluationClockRun.start(scope) }
    }

    @Test fun eachTurnRequiresThePolicyAndSameActiveRun() {
        EvaluationClockRun.start(scope)
        EvaluationClockRun.check(scope)
        val saved = active
        active = "different"
        assertThrows(Refusal::class.java) { EvaluationClockRun.check(scope) }
        active = saved
        installed = false
        assertThrows(Refusal::class.java) { EvaluationClockRun.check(scope) }
    }

    @Test fun revocationRunsBeforeReconciliation() {
        EvaluationClockRun.start(scope)
        scope.restores.push("comparison", "") { calls += "comparison" }
        EvaluationClockRun.armRestore(scope)
        scope.restores.runDownTo(0)
        assertTrue(calls.contains("revoke"))
        assertTrue(calls.indexOf("revoke") < calls.indexOf("comparison"))
    }

    @Test fun eachRecordedOperationTakesTheStateOfItsOwnGrant() {
        val root = java.nio.file.Path.of("").toAbsolutePath().parent.parent
        val now = java.time.LocalDateTime.of(2031, 2, 3, 9, 0)
        val store = dev.kestrel.eval.task.PhoneAlarmStore(root, scope.runId)
        val reserved = dev.kestrel.eval.task.PhoneAlarms.reserve(scope.runId, emptyList(), 2, now)
        fun alarm(index: Int) = dev.kestrel.eval.task.PhoneAlarm(reserved.times[index], reserved.marker, rings = now.toLocalDate(), on = true)
        val operations = listOf(0, 1).map { dev.kestrel.eval.task.PhoneOperation(alarm(it), dev.kestrel.eval.task.AlarmState.CREATING, grant = "g$it") }
        var answer = "operations=g0:launched,g1:done"
        phone.adb.hook("CUSTOMIZATION_EVAL") { "clockPolicy=installed active=${scope.runId} $answer" }
        scope.recovery = store
        scope.policyActive = true
        scope.notes["clockGrant"] = scope.runId
        try {
            store.create(reserved.copy(operations = operations))
            EvaluationClockRun.check(scope)
            assertEquals(listOf("launched", "done"), store.read().operations.map { it.modelState })
            answer = "operations=g1:saved clockTraces=start;0,300;;10-140:1!no-anchor~!no-list"
            EvaluationClockRun.check(scope)
            assertEquals(listOf("launched", "saved"), store.read().operations.map { it.modelState })
            // Plan 9C, Task 16: Kestrel's traces of its failed reads, each on its own line; one of another form is not printed.
            assertEquals(listOf("clock-trace=start;0,300;;10-140:1!no-anchor", "clock-trace=!no-list"), phone.console.lines.filter { it.startsWith("clock-trace=") })
            answer = "operations=g1:saved clockTraces=A Private Text"
            EvaluationClockRun.check(scope)
            assertEquals(2, phone.console.lines.count { it.startsWith("clock-trace=") })
            assertEquals(
                listOf("launched", "done", "saved", "saved").map { "clock-operation=$it controls=none" },
                phone.console.lines.filter { it.startsWith("clock-operation=") },
            )
        } finally {
            java.nio.file.Files.deleteIfExists(root.resolve("eval/local/recovery/${scope.runId}.json"))
        }
    }

    @Test fun ownerHooksAreNotASessionAndAvdsRemainUnrestricted() {
        val avd = FakeRun()
        EvaluationClockRun.start(avd.scope)
        EvaluationClockRun.check(avd.scope)
        assertEquals(0, avd.adb.hookCalls("CUSTOMIZATION_EVAL").size)
        assertThrows(Refusal::class.java) { EvaluationClockRun.start(phone.scope) }
    }
}
