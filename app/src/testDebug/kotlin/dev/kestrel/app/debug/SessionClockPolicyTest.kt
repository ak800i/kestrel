package dev.kestrel.app.debug

import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.AlarmIdentity
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.OperationState
import dev.kestrel.app.agent.MemorySettings
import dev.kestrel.datatools.clock.ClockIntents
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime

class SessionClockPolicyTest {
    private val table = MemorySettings.table()
    private val now = LocalDateTime.of(2031, 2, 2, 9, 0)
    private val alarm = AlarmIdentity("K123abcd", LocalTime.NOON, emptySet(), now.toLocalDate(), now.plusDays(3).toLocalDate())
    private val policy = SessionClockPolicy(table.store)

    @Test fun installationIsClosedUntilTheExactActiveRunGrantsAnAlarm() = runTest {
        assertFalse(policy.installed())
        policy.install()
        assertNull(policy.authorize(alarm, now))
        policy.start("one")
        policy.grant("one", "first", alarm)
        assertNull(policy.authorize(alarm.copy(label = null), now))
        assertNull(policy.authorize(alarm.copy(label = "aK123abcd"), now))
        assertNull(policy.authorize(alarm.copy(time = LocalTime.MIDNIGHT), now))
        assertNull(policy.authorize(alarm.copy(firstRing = now.toLocalDate().plusDays(1)), now))
        assertNull(policy.authorize(alarm.copy(finalDate = null), now))
        assertNull(policy.authorize(alarm.copy(days = setOf(DayOfWeek.SUNDAY)), now))
        assertNull(policy.authorize(alarm, now.plusSeconds(1)))
        assertEquals("first", policy.authorize(alarm, now))
        assertNull(policy.authorize(alarm, now))
    }

    @Test fun theStateNamesEachGrantOfTheRunByItsId() = runTest {
        policy.install()
        policy.start("one")
        assertTrue(policy.status(), policy.status().startsWith("clockPolicy=installed active=one operations=none "))
        val later = alarm.copy(time = LocalTime.of(13, 0))
        policy.grant("one", "first", alarm)
        policy.grant("one", "second", later)
        assertEquals("first", policy.authorize(alarm, now))
        assertTrue(policy.status(), " operations=first:launching,second:none " in policy.status())
        assertEquals("second", policy.authorize(later, now))
        assertTrue(policy.advance("second", OperationState.LAUNCHED))
        assertTrue(policy.status(), " operations=first:launching,second:launched " in policy.status())
    }

    // Plan 9C, Task 16: the traces of the run's failed clock reads, which the evaluation prints as its evidence; a new run
    // starts without them, and a trace of another form is dropped.
    @Test fun theStateNamesTheRunsTracesOfFailedReads() = runTest {
        policy.install()
        policy.start("one")
        assertTrue(policy.status(), policy.status().endsWith(" clockTraces=none"))
        policy.unread("start;0,300;;10-140:1|down;0,300;^;15-145:2!unplaced")
        policy.unread("!no-list")
        policy.unread("a trace with text")
        assertTrue(policy.status(), policy.status().endsWith(" clockTraces=start;0,300;;10-140:1|down;0,300;^;15-145:2!unplaced~!no-list"))
        policy.revoke("one")
        policy.start("two")
        assertTrue(policy.status(), policy.status().endsWith(" clockTraces=none"))
    }

    @Test fun aRestartRetainsLaunchAndSaveAndRevocationRemovesAccess() = runTest {
        policy.install()
        policy.start("one")
        policy.grant("one", "first", alarm)
        assertEquals("first", policy.authorize(alarm, now))
        val restarted = SessionClockPolicy(table.store)
        assertEquals(OperationState.LAUNCHING, restarted.operation("one"))
        assertTrue(restarted.advance("first", OperationState.LAUNCHED))
        assertTrue(restarted.advance("first", OperationState.MOVING))
        assertTrue(restarted.moving("first"))
        assertTrue(restarted.advance("first", OperationState.SAVED))
        assertEquals(OperationState.SAVED, SessionClockPolicy(table.store).operation("one"))
        restarted.revoke("one")
        assertFalse(restarted.moving("first"))
        assertFalse(restarted.advance("first", OperationState.DONE))
    }

    @Test fun revocationWaitsUntilAnInFlightDispatchReturns() = runTest {
        policy.install()
        policy.start("one")
        policy.grant("one", "id", alarm)
        val id = policy.authorize(alarm, now)
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val intent = IntentSpec("android.intent.action.SET_ALARM")
        val launch = async {
            policy.dispatch("one", id, intent) {
                entered.complete(Unit)
                release.await()
                ActionOutcome(true)
            }
        }
        entered.await()
        val revoke = async(start = CoroutineStart.UNDISPATCHED) { policy.revoke("one") }
        try {
            assertFalse(revoke.isCompleted)
        } finally {
            release.complete(Unit)
        }
        assertTrue(launch.await()!!.done)
        revoke.await()
        assertNull(policy.dispatch("one", id, intent) { error("dispatch after revoke") })
    }

    @Test fun theTimerGrantIsExactSingleUseAndCannotFollowAnotherTask() = runTest {
        policy.install()
        policy.start("other")
        val timer = ClockIntents.timer(300, null)
        assertNull(policy.dispatch("other", null, timer) { error("unrelated task") })
        policy.revoke("other")
        policy.start("timer")
        policy.grantTimer("timer")
        assertNull(policy.dispatch("other", null, timer) { error("stale task") })
        assertNull(policy.dispatch("timer", null, ClockIntents.timer(301, null)) { error("wrong length") })
        assertTrue(policy.dispatch("timer", null, timer) { ActionOutcome(true) }?.done == true)
        assertNull(policy.dispatch("timer", null, timer) { error("second timer") })
    }

    // Plan 9C, Task 22: GPT-6 Luna labels the A71's live timer ("5 minute timer"), as it may anywhere; the grant is for
    // the five-minute timer, which a label does not change, and still for one only.
    @Test fun theTimerGrantTakesTheTimerWithItsLabel() = runTest {
        policy.install()
        policy.start("timer")
        policy.grantTimer("timer")
        val labelled = ClockIntents.timer(300, "5 minute timer")
        assertNull(policy.dispatch("timer", null, ClockIntents.timer(301, "5 minute timer")) { error("wrong length") })
        assertTrue(policy.dispatch("timer", null, labelled) { ActionOutcome(true) }?.done == true)
        assertNull(policy.dispatch("timer", null, labelled) { error("second timer") })
    }

    @Test fun unusedGrantsDoNotSurviveTheRun() = runTest {
        policy.install()
        policy.start("one")
        policy.grant("one", "first", alarm)
        policy.revoke("one")
        policy.start("two")
        assertNull(policy.authorize(alarm, now))
        assertNull(policy.operation("one"))
    }

    @Test fun missingOrDamagedPolicyNeverAuthorizesAnything() = runTest {
        policy.install()
        policy.start("one")
        policy.grant("one", "first", alarm)
        table.damage(SessionClockPolicy.KEY.name)
        val restarted = SessionClockPolicy(table.store)
        assertFalse(restarted.installed())
        assertNull(restarted.authorize(alarm, now))
        table.delete(SessionClockPolicy.KEY.name)
        assertFalse(restarted.installed())
        assertNull(restarted.authorize(alarm, now))
    }
}
