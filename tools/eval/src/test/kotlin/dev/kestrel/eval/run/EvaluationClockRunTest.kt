package dev.kestrel.eval.run

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.FakeAdb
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
    private var ended: String? = null
    private val calls = mutableListOf<String>()

    init {
        phone.adb.hook("CUSTOMIZATION_EVAL") { extras ->
            check(extras["session"] == "s1")
            val action = extras.getValue("action")
            calls += action
            if (action == "start") active = extras["run"]
            if (action == "revoke") ended = active.also { active = null }
            if (installed) FakeAdb.clockState(active, ended) else "clockPolicy=missing"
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

    // Review of plan 9C: a failed revocation must stop the alarms' reconciliation, which would delete the record while a
    // grant can still be used; a later attempt that confirms it runs the reconciliation.
    @Test fun aFailedRevocationKeepsTheRecordUntilARevocationIsConfirmed() {
        var revokes = true
        phone.adb.hookWith("CUSTOMIZATION_EVAL") { extras ->
            val action = extras.getValue("action")
            calls += action
            if (action == "start") active = extras["run"]
            if (action == "revoke" && revokes) ended = active.also { active = null }
            0 to FakeAdb.clockState(active, ended)
        }
        EvaluationClockRun.start(scope)
        revokes = false
        EvaluationClockRun.armAlarmRecovery(scope) { calls += "reconcile" }
        val failures = scope.restores.runDownTo(0)
        assertTrue(calls.toString(), "reconcile" !in calls)
        assertTrue(failures.map { it.what }.toString(), "the reserved alarms removed" in failures.map { it.what })
        assertTrue(failures.all { "evaluation clock grants" in it.what || "reserved alarms" in it.what })
        revokes = true
        EvaluationClockRun.armAlarmRecovery(scope) { calls += "reconcile" }
        assertTrue(scope.restores.runDownTo(0).isEmpty())
        assertTrue(calls.indexOf("reconcile") > calls.lastIndexOf("revoke"))
    }

    // After an interrupted evaluation, the standalone recovery first ends the run's grants in every open session.
    @Test fun standaloneRecoveryRevokesTheRunInEveryOpenSession() {
        val revoked = mutableListOf<String>()
        var revokes = true
        phone.adb.hookWith("CUSTOMIZATION_EVAL") { extras ->
            when {
                extras["do"] == "list" -> 0 to "sessions=3 ids=s1,s2,s3"
                extras["session"] == "s1" -> 1 to "error: No owner-phone evaluation clock policy."
                extras["session"] == "s2" -> 0 to FakeAdb.clockState("other")
                extras["action"] == "revoke" -> {
                    revoked += extras.getValue("session")
                    0 to if (revokes) FakeAdb.clockState(null, "r1", "r1:launched") else FakeAdb.clockState("r1", operations = "r1:launched")
                }
                else -> 0 to FakeAdb.clockState("r1", operations = "r1:launched")
            }
        }
        EvaluationClockRun.revokeEverywhere(scope.hooks, "r1")
        assertEquals(listOf("s3"), revoked)
        revokes = false
        assertThrows(Refusal::class.java) { EvaluationClockRun.revokeEverywhere(scope.hooks, "r1") }
        phone.adb.hookWith("CUSTOMIZATION_EVAL") { extras ->
            if (extras["do"] == "list") 0 to "sessions=1 ids=s1" else 1 to "error: Clock-policy change refused."
        }
        assertThrows(Refusal::class.java) { EvaluationClockRun.revokeEverywhere(scope.hooks, "r1") }
    }

    // Review of plan 9C (A4): the standalone recovery revokes only on a complete answer for each distinct session: a policy
    // without its active run, an empty one, a repeated or empty session id, or a count that the ids do not give, stops it.
    @Test fun standaloneRecoveryRefusesAnIncompleteOrRepeatedAnswer() {
        val answers = listOf(
            "sessions=1 ids=s1" to "clockPolicy=installed operations=none",
            "sessions=1 ids=s1" to FakeAdb.clockState(""),
            "sessions=1 ids=s1" to FakeAdb.clockState("r1,r2"),
            "sessions=1 ids=s1" to FakeAdb.clockState("other", ended = "r/1"),
            "sessions=2 ids=s1,s1" to FakeAdb.clockState(null),
            "sessions=2 ids=s1," to FakeAdb.clockState(null),
        )
        for ((list, state) in answers) {
            phone.adb.hookWith("CUSTOMIZATION_EVAL") { extras -> 0 to if (extras["do"] == "list") list else state }
            assertThrows("$list $state", Refusal::class.java) { EvaluationClockRun.revokeEverywhere(scope.hooks, "r1") }
        }
    }

    // The recovery record stays when one answer is cut short or when one session's revocation fails after another's held.
    @Test fun theStandaloneRecoveryKeepsTheRecordUnlessEveryRevocationIsConfirmed() {
        val root = dev.kestrel.eval.task.RecoveryRoot.fresh()
        val now = java.time.LocalDateTime.of(2031, 2, 3, 9, 0).atZone(dev.kestrel.eval.task.BELGRADE)
        val store = dev.kestrel.eval.task.PhoneAlarmStore(root, "r1")
        val record = dev.kestrel.eval.task.PhoneAlarms.reserve("r1", emptyList(), 1, now)
        val path = root.resolve("eval/local/recovery/r1.json")
        val revoked = mutableListOf<String>()
        val truncated: (Map<String, String>) -> Pair<Int, String> = { extras ->
            0 to if (extras["do"] == "list") "sessions=1 ids=s1" else "clockPolicy=installed"
        }
        val partial: (Map<String, String>) -> Pair<Int, String> = { extras ->
            when {
                extras["do"] == "list" -> 0 to "sessions=2 ids=s1,s2"
                extras["action"] == "revoke" && extras["session"] == "s2" -> 1 to "error: Clock-policy change refused."
                extras["action"] == "revoke" -> 0 to FakeAdb.clockState(null, "r1").also { revoked += extras.getValue("session") }
                else -> 0 to FakeAdb.clockState("r1")
            }
        }
        try {
            store.create(record)
            for (answer in listOf(truncated, partial)) {
                phone.adb.hookWith("CUSTOMIZATION_EVAL", answer)
                var recovered = false
                assertThrows(Refusal::class.java) { EvaluationClockRun.recoverEverywhere(scope.hooks, store, "r1") { recovered = true } }
                assertTrue(!recovered && java.nio.file.Files.exists(path))
            }
            assertEquals(listOf("s1"), revoked)
        } finally {
            java.nio.file.Files.deleteIfExists(path)
        }
    }

    // The review of plan 9C's round 5: after an interrupted evaluation, the record holds the states of the last check
    // before a turn, not the move that the turn began. The standalone recovery takes the run's operations from the session
    // that its revocation ends, or that ended it, before it reconciles, so that it knows which editor it may close; a set of
    // grants that is not exactly the record's is no evidence and keeps the record.
    @Test fun theStandaloneRecoveryTakesTheRevokedRunsOperationsBeforeItReconciles() {
        val root = dev.kestrel.eval.task.RecoveryRoot.fresh()
        val now = java.time.LocalDateTime.of(2031, 2, 3, 9, 0)
        val store = dev.kestrel.eval.task.PhoneAlarmStore(root, "r1")
        val reserved = dev.kestrel.eval.task.PhoneAlarms.reserve("r1", emptyList(), 2, now.atZone(dev.kestrel.eval.task.BELGRADE))
        fun alarm(index: Int) = dev.kestrel.eval.task.PhoneAlarm(reserved.times[index], reserved.marker, rings = now.toLocalDate(), on = true)
        val operations = listOf(0, 1).map { dev.kestrel.eval.task.PhoneOperation(alarm(it), dev.kestrel.eval.task.AlarmState.CREATING, grant = "g$it") }
        fun answers(active: Boolean, named: String): (Map<String, String>) -> Pair<Int, String> = { extras ->
            when {
                extras["do"] == "list" -> 0 to "sessions=1 ids=s1"
                extras["action"] == "revoke" || !active -> 0 to FakeAdb.clockState(null, "r1", named)
                else -> 0 to FakeAdb.clockState("r1", operations = named)
            }
        }
        try {
            store.create(reserved.copy(operations = operations))
            for (active in listOf(true, false)) {
                store.write(reserved.copy(operations = operations))
                phone.adb.hookWith("CUSTOMIZATION_EVAL", answers(active, "g0:done,g1:moving"))
                var seen: List<String?> = emptyList()
                EvaluationClockRun.recoverEverywhere(scope.hooks, store, "r1") { seen = store.read().operations.map { it.modelState } }
                assertEquals("active=$active", listOf("done", "moving"), seen)
            }
            phone.adb.hookWith("CUSTOMIZATION_EVAL", answers(true, "g0:done"))
            var recovered = false
            val refusal = assertThrows(Refusal::class.java) { EvaluationClockRun.recoverEverywhere(scope.hooks, store, "r1") { recovered = true } }
            assertTrue(!recovered)
            // 1.2.3's fix: a mismatch that remains after the revocation says how to end it.
            assertTrue(refusal.message, "customization-eval -Do close -Session s1" in refusal.message!! && "clock-alarms recover --device <the A71's serial> --run r1" in refusal.message!!)
        } finally {
            java.nio.file.Files.deleteIfExists(root.resolve("eval/local/recovery/r1.json"))
        }
    }

    @Test fun eachRecordedOperationTakesTheStateOfItsOwnGrant() {
        val root = dev.kestrel.eval.task.RecoveryRoot.fresh()
        val now = java.time.LocalDateTime.of(2031, 2, 3, 9, 0)
        val store = dev.kestrel.eval.task.PhoneAlarmStore(root, scope.runId)
        val reserved = dev.kestrel.eval.task.PhoneAlarms.reserve(scope.runId, emptyList(), 2, now.atZone(dev.kestrel.eval.task.BELGRADE))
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
            answer = "operations=g0:launched,g1:saved clockTraces=start;0,300;;10-140:1!no-anchor~!no-list"
            EvaluationClockRun.check(scope)
            assertEquals(listOf("launched", "saved"), store.read().operations.map { it.modelState })
            // Plan 9C, Task 16: Kestrel's traces of its failed reads, each on its own line; one of another form is not printed.
            assertEquals(listOf("clock-trace=start;0,300;;10-140:1!no-anchor", "clock-trace=!no-list"), phone.console.lines.filter { it.startsWith("clock-trace=") })
            answer = "operations=g0:launched,g1:saved clockTraces=A Private Text"
            EvaluationClockRun.check(scope)
            assertEquals(2, phone.console.lines.count { it.startsWith("clock-trace=") })
            assertEquals(
                listOf("launched", "done", "launched", "saved", "launched", "saved").map { "clock-operation=$it controls=none" },
                phone.console.lines.filter { it.startsWith("clock-operation=") },
            )
            // Review of plan 9C (A3): the revocation's answer is the run's final evidence, which the record and the console take.
            phone.adb.hook("CUSTOMIZATION_EVAL") { FakeAdb.clockState(null, scope.runId, "g0:done,g1:done", timers = "300:skip:unlabelled") }
            scope.notes[dev.kestrel.eval.task.TimerCleanup.GRANT] = scope.runId
            EvaluationClockRun.requireRevoked(scope)
            assertEquals(listOf("done", "done"), store.read().operations.map { it.modelState })
            assertEquals(listOf("clock-timer=300:skip:unlabelled"), phone.console.lines.filter { it.startsWith("clock-timer=") })
        } finally {
            java.nio.file.Files.deleteIfExists(root.resolve("eval/local/recovery/${scope.runId}.json"))
        }
    }

    // The review of plan 9C: the policy's operations are the run's evidence, so a malformed entry, an unknown state, a
    // repeated grant, or a set of grants that is not exactly the record's is refused before the record or console takes
    // it, mid-run and in the revocation's final answer alike.
    @Test fun theOperationsAreReadStrictlyAndMustNameExactlyTheRecordedGrants() {
        val root = dev.kestrel.eval.task.RecoveryRoot.fresh()
        val now = java.time.LocalDateTime.of(2031, 2, 3, 9, 0)
        val store = dev.kestrel.eval.task.PhoneAlarmStore(root, scope.runId)
        val reserved = dev.kestrel.eval.task.PhoneAlarms.reserve(scope.runId, emptyList(), 2, now.atZone(dev.kestrel.eval.task.BELGRADE))
        fun alarm(index: Int) = dev.kestrel.eval.task.PhoneAlarm(reserved.times[index], reserved.marker, rings = now.toLocalDate(), on = true)
        val operations = listOf(0, 1).map { dev.kestrel.eval.task.PhoneOperation(alarm(it), dev.kestrel.eval.task.AlarmState.CREATING, grant = "g$it") }
        scope.recovery = store
        scope.notes["clockGrant"] = scope.runId
        val bad = listOf("garbage", "g0:launched,g0:done,g1:done", "g0:launched,g1:exploded", "g0:done", "g0:done,g1:done,g2:done", "g0:done,,g1:done", "g0,g1:done")
        try {
            store.create(reserved.copy(operations = operations))
            for (answer in bad) {
                phone.adb.hook("CUSTOMIZATION_EVAL") { FakeAdb.clockState(scope.runId, operations = answer) }
                scope.policyActive = true
                assertThrows(answer, Refusal::class.java) { EvaluationClockRun.check(scope) }
                phone.adb.hook("CUSTOMIZATION_EVAL") { FakeAdb.clockState(null, scope.runId, answer) }
                assertThrows(answer, Refusal::class.java) { EvaluationClockRun.requireRevoked(scope) }
                assertEquals(answer, listOf(null, null), store.read().operations.map { it.modelState })
            }
            phone.adb.hook("CUSTOMIZATION_EVAL") { FakeAdb.clockState(null, scope.runId, "g1:done,g0:saved") }
            scope.policyActive = true
            EvaluationClockRun.requireRevoked(scope)
            assertEquals(listOf("saved", "done"), store.read().operations.map { it.modelState })
            phone.adb.hook("CUSTOMIZATION_EVAL") { FakeAdb.clockState(null, scope.runId, "g1:done") }
            scope.policyActive = true
            val refusal = assertThrows(Refusal::class.java) { EvaluationClockRun.requireRevoked(scope) }
            assertTrue(refusal.message, "-Do close -Session s1" in refusal.message!! && "--run ${scope.runId}" in refusal.message!!)
        } finally {
            java.nio.file.Files.deleteIfExists(root.resolve("eval/local/recovery/${scope.runId}.json"))
        }
    }

    // 1.2.3's fix: a grant recorded as pending that the policy does not name never reached Kestrel. Before the revocation
    // it stays in the record; once the revocation is confirmed it authorized nothing and leaves the record, while a pending
    // grant that the policy names is received.
    @Test
    fun aPendingGrantThatThePolicyNeverNamedLeavesTheRecordOnlyAfterTheRevocation() {
        val root = dev.kestrel.eval.task.RecoveryRoot.fresh()
        val now = java.time.LocalDateTime.of(2031, 2, 3, 9, 0)
        val store = dev.kestrel.eval.task.PhoneAlarmStore(root, scope.runId)
        val reserved = dev.kestrel.eval.task.PhoneAlarms.reserve(scope.runId, emptyList(), 3, now.atZone(dev.kestrel.eval.task.BELGRADE))
        fun operation(index: Int, pending: Boolean) = dev.kestrel.eval.task.PhoneOperation(
            dev.kestrel.eval.task.PhoneAlarm(reserved.times[index], reserved.marker, rings = now.toLocalDate(), on = true),
            dev.kestrel.eval.task.AlarmState.CREATING, grant = "g$index", grantPending = pending,
        )
        scope.recovery = store
        scope.notes["clockGrant"] = scope.runId
        try {
            store.create(reserved.copy(operations = listOf(operation(0, false), operation(1, true), operation(2, true))))
            phone.adb.hook("CUSTOMIZATION_EVAL") { FakeAdb.clockState(scope.runId, operations = "g0:launched,g1:none") }
            scope.policyActive = true
            EvaluationClockRun.check(scope)
            assertEquals(listOf("g0" to false, "g1" to false, "g2" to true), store.read().operations.map { it.grant to it.grantPending })
            phone.adb.hook("CUSTOMIZATION_EVAL") { FakeAdb.clockState(null, scope.runId, "g0:done,g1:none") }
            EvaluationClockRun.requireRevoked(scope)
            assertEquals(listOf("g0" to "done", "g1" to null), store.read().operations.map { it.grant to it.modelState })
        } finally {
            java.nio.file.Files.deleteIfExists(root.resolve("eval/local/recovery/${scope.runId}.json"))
        }
    }

    // The review of 23cca8b1..3f03015e: a run whose setup granted no alarm, the timer task's or another task's, holds no
    // operation, so every check of its active policy and its revocation read the operations strictly too and require
    // exactly `none`: an operation, a malformed answer or none at all is no evidence of such a run.
    @Test fun aRunWithoutAlarmGrantsRefusesAnyOperationOrAMalformedOne() {
        val missing = "clockPolicy=installed timerPolicy=record-1 active=${scope.runId} ended=none timer=none timers=none clockPath=none clockTraces=none"
        for (timer in listOf(true, false)) {
            scope.notes.remove(dev.kestrel.eval.task.TimerCleanup.GRANT)
            if (timer) scope.notes[dev.kestrel.eval.task.TimerCleanup.GRANT] = scope.runId
            for (operations in listOf("g0:launched", "garbage", "none,g0:done", "")) {
                phone.adb.hook("CUSTOMIZATION_EVAL") { FakeAdb.clockState(scope.runId, operations = operations) }
                scope.policyActive = true
                assertThrows("timer=$timer $operations", Refusal::class.java) { EvaluationClockRun.check(scope) }
                phone.adb.hook("CUSTOMIZATION_EVAL") { FakeAdb.clockState(null, scope.runId, operations) }
                assertThrows("timer=$timer $operations", Refusal::class.java) { EvaluationClockRun.requireRevoked(scope) }
            }
            phone.adb.hook("CUSTOMIZATION_EVAL") { missing }
            scope.policyActive = true
            assertThrows("timer=$timer missing", Refusal::class.java) { EvaluationClockRun.check(scope) }
            phone.adb.hook("CUSTOMIZATION_EVAL") { FakeAdb.clockState(scope.runId) }
            EvaluationClockRun.check(scope)
            phone.adb.hook("CUSTOMIZATION_EVAL") { FakeAdb.clockState(null, scope.runId) }
            EvaluationClockRun.requireRevoked(scope)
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
