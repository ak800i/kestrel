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
            "clockPolicy=${if (installed) "installed" else "missing"} active=${active ?: "none"} operation=none"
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

    @Test fun ownerHooksAreNotASessionAndAvdsRemainUnrestricted() {
        val avd = FakeRun()
        EvaluationClockRun.start(avd.scope)
        EvaluationClockRun.check(avd.scope)
        assertEquals(0, avd.adb.hookCalls("CUSTOMIZATION_EVAL").size)
        assertThrows(Refusal::class.java) { EvaluationClockRun.start(phone.scope) }
    }
}
