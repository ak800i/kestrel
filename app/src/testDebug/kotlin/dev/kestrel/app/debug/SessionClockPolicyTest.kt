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
import java.time.ZoneId

class SessionClockPolicyTest {
    private val table = MemorySettings.table()
    private val now = LocalDateTime.of(2031, 2, 2, 9, 0)
    private val zoned = now.atZone(ZoneId.of("Europe/Belgrade"))
    private val alarm = AlarmIdentity("K123abcd", LocalTime.NOON, emptySet(), now.toLocalDate(), now.plusDays(3).toLocalDate())
    private val policy = SessionClockPolicy(table.store)

    @Test fun installationIsClosedUntilTheExactActiveRunGrantsAnAlarm() = runTest {
        assertFalse(policy.installed())
        policy.install()
        assertNull(policy.authorize(alarm, zoned))
        policy.start("one")
        policy.grant("one", "first", alarm)
        assertNull(policy.authorize(alarm.copy(label = null), zoned))
        assertNull(policy.authorize(alarm.copy(label = "aK123abcd"), zoned))
        assertNull(policy.authorize(alarm.copy(time = LocalTime.MIDNIGHT), zoned))
        assertNull(policy.authorize(alarm.copy(firstRing = now.toLocalDate().plusDays(1)), zoned))
        assertNull(policy.authorize(alarm.copy(finalDate = null), zoned))
        assertNull(policy.authorize(alarm.copy(days = setOf(DayOfWeek.SUNDAY)), zoned))
        assertNull(policy.authorize(alarm, zoned.plusSeconds(1)))
        assertEquals("first", policy.authorize(alarm, zoned))
        assertNull(policy.authorize(alarm, zoned))
    }

    @Test fun theStateNamesEachGrantOfTheRunByItsId() = runTest {
        policy.install()
        policy.start("one")
        assertTrue(policy.status(), policy.status().startsWith("clockPolicy=installed active=one ended=none operations=none "))
        val later = alarm.copy(time = LocalTime.of(13, 0))
        policy.grant("one", "first", alarm)
        policy.grant("one", "second", later)
        assertEquals("first", policy.authorize(alarm, zoned))
        assertTrue(policy.status(), " operations=first:launching,second:none " in policy.status())
        assertEquals("second", policy.authorize(later, zoned))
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
        assertEquals("first", policy.authorize(alarm, zoned))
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
        val id = policy.authorize(alarm, zoned)
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val intent = IntentSpec("android.intent.action.SET_ALARM")
        val launch = async {
            policy.dispatch("one", id, intent, zoned) {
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
        assertNull(policy.dispatch("one", id, intent, zoned) { error("dispatch after revoke") })
        // Review of plan 9C (A3): the revocation keeps the final state of the run's operations as its evidence.
        assertTrue(policy.status(), " ended=one operations=id:launched " in policy.status())
    }

    // Review of plan 9C (A3): a send that a process death interrupts leaves the evidence that Kestrel may have started the
    // timer; the revocation keeps it until the next run starts.
    @Test fun anInterruptedTimerSendLeavesItsEvidenceAfterTheRevocation() = runTest {
        policy.install()
        policy.start("timer")
        policy.grantTimer("timer")
        val died = runCatching { policy.dispatch("timer", null, ClockIntents.timer(300, null), zoned) { error("process died") } }
        assertTrue(died.isFailure)
        val restarted = SessionClockPolicy(table.store)
        restarted.revoke("timer")
        assertTrue(restarted.status(), " active=none ended=timer " in restarted.status() && " timer=pending " in restarted.status())
        restarted.start("next")
        assertTrue(restarted.status(), " ended=none " in restarted.status() && " timer=none " in restarted.status())
    }

    // Review of plan 9C (A3): the state and the revocation wait for a timer's send in flight, so neither reads it half done.
    @Test fun theStateAndTheRevocationWaitForATimerSendInFlight() = runTest {
        policy.install()
        policy.start("timer")
        policy.grantTimer("timer")
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val send = async {
            policy.dispatch("timer", null, ClockIntents.timer(300, null), zoned) {
                entered.complete(Unit)
                release.await()
                ActionOutcome(true)
            }
        }
        entered.await()
        val state = async(start = CoroutineStart.UNDISPATCHED) { policy.status() }
        val revoke = async(start = CoroutineStart.UNDISPATCHED) { policy.revoke("timer") }
        try {
            assertFalse(state.isCompleted)
        } finally {
            release.complete(Unit)
        }
        send.await()
        assertTrue(state.await(), " active=timer ended=none " in state.await() && " timer=sent " in state.await())
        revoke.await()
        assertTrue(policy.status(), " ended=timer " in policy.status() && " timer=sent " in policy.status())
    }

    // Review of plan 9C (A5): the undated intent sets the alarm's next occurrence when it arrives. A change of the zone
    // backwards after the authorization makes that today, an hour away, instead of the authorized tomorrow.
    @Test fun theDispatchRefusesWhenTheNextOccurrenceIsNoLongerTheAuthorizedFirstRing() = runTest {
        val tomorrow = AlarmIdentity("K123abcd", LocalTime.of(8, 0), emptySet(), now.toLocalDate().plusDays(1), null)
        policy.install()
        policy.start("one")
        policy.grant("one", "first", tomorrow)
        val id = policy.authorize(tomorrow, zoned)
        assertEquals("first", id)
        val azores = zoned.withZoneSameInstant(ZoneId.of("Atlantic/Azores"))
        assertEquals(LocalTime.of(7, 0), azores.toLocalTime())
        assertNull(policy.dispatch("one", id, IntentSpec("android.intent.action.SET_ALARM"), azores) { error("today's alarm") })
        assertTrue(policy.dispatch("one", id, IntentSpec("android.intent.action.SET_ALARM"), zoned) { ActionOutcome(true) }?.done == true)
    }

    @Test fun theTimerGrantIsExactSingleUseAndCannotFollowAnotherTask() = runTest {
        policy.install()
        policy.start("other")
        val timer = ClockIntents.timer(300, null)
        assertNull(policy.dispatch("other", null, timer, zoned) { error("unrelated task") })
        policy.revoke("other")
        policy.start("timer")
        policy.grantTimer("timer")
        assertTrue(policy.status(), " timer=ready" in policy.status())
        assertNull(policy.dispatch("other", null, timer, zoned) { error("stale task") })
        assertNull(policy.dispatch("timer", null, ClockIntents.timer(301, null), zoned) { error("wrong length") })
        assertTrue(policy.dispatch("timer", null, timer, zoned) { ActionOutcome(true) }?.done == true)
        assertNull(policy.dispatch("timer", null, timer, zoned) { error("second timer") })
    }

    // Review of plan 9C: the state says that Kestrel sent the run's timer, also when the send's outcome is not confirmed,
    // because the clock may have started the timer all the same.
    @Test fun theStateSaysThatKestrelSentTheTimerWhateverTheOutcome() = runTest {
        for (done in listOf(true, false)) {
            val table = MemorySettings.table()
            val policy = SessionClockPolicy(table.store)
            policy.install()
            policy.start("timer")
            policy.grantTimer("timer")
            policy.dispatch("timer", null, ClockIntents.timer(300, null), zoned) { ActionOutcome(done) }
            assertTrue(policy.status(), " timer=sent " in policy.status())
        }
    }

    // Plan 9C, Task 22: GPT-6 Luna labels the A71's live timer ("5 minute timer"), as it may anywhere; the grant is for
    // the five-minute timer, which a label does not change, and still for one only.
    @Test fun theTimerGrantTakesTheTimerWithItsLabel() = runTest {
        policy.install()
        policy.start("timer")
        policy.grantTimer("timer")
        val labelled = ClockIntents.timer(300, "5 minute timer")
        assertNull(policy.dispatch("timer", null, ClockIntents.timer(301, "5 minute timer"), zoned) { error("wrong length") })
        assertTrue(policy.dispatch("timer", null, labelled, zoned) { ActionOutcome(true) }?.done == true)
        assertNull(policy.dispatch("timer", null, labelled, zoned) { error("second timer") })
    }

    // Review of plan 9C: the lead is three hours of elapsed time in the device's zone. Belgrade's spring change makes 00:30
    // to 03:30 two hours, its autumn change makes 00:30 to 03:00 three and a half, and a time that the change skips or
    // repeats has no single instant.
    @Test fun theLeadCountsElapsedTimeAcrossTheChangesOfTime() = runTest {
        val belgrade = ZoneId.of("Europe/Belgrade")
        policy.install()
        policy.start("one")
        fun alarm(day: LocalDateTime, hour: Int, minute: Int) = AlarmIdentity("K123abcd", LocalTime.of(hour, minute), emptySet(), day.toLocalDate(), null)
        val spring = LocalDateTime.of(2031, 3, 30, 0, 30)
        val autumn = LocalDateTime.of(2031, 10, 26, 0, 30)
        val cases = listOf(
            Triple(alarm(spring, 3, 30), spring, null),
            Triple(alarm(autumn, 3, 0), autumn, "autumn"),
            Triple(alarm(spring, 2, 30), spring.minusHours(6), null),
            Triple(alarm(autumn, 2, 30), autumn.minusHours(6), null),
        )
        for ((index, case) in cases.withIndex()) policy.grant("one", "autumn".takeIf { index == 1 } ?: "case$index", case.first)
        assertEquals(listOf(null, "autumn", null, null), cases.map { (alarm, at) -> policy.authorize(alarm, at.atZone(belgrade)) })
    }

    @Test fun theDispatchChecksTheLeadAgainRightBeforeTheSend() = runTest {
        policy.install()
        policy.start("one")
        policy.grant("one", "first", alarm)
        val id = policy.authorize(alarm, zoned)
        assertEquals("first", id)
        assertNull(policy.dispatch("one", id, IntentSpec("android.intent.action.SET_ALARM"), zoned.plusSeconds(1)) { error("late send") })
    }

    @Test fun unusedGrantsDoNotSurviveTheRun() = runTest {
        policy.install()
        policy.start("one")
        policy.grant("one", "first", alarm)
        policy.revoke("one")
        policy.start("two")
        assertNull(policy.authorize(alarm, zoned))
        assertNull(policy.operation("one"))
    }

    @Test fun missingOrDamagedPolicyNeverAuthorizesAnything() = runTest {
        policy.install()
        policy.start("one")
        policy.grant("one", "first", alarm)
        table.damage(SessionClockPolicy.KEY.name)
        val restarted = SessionClockPolicy(table.store)
        assertFalse(restarted.installed())
        assertNull(restarted.authorize(alarm, zoned))
        table.delete(SessionClockPolicy.KEY.name)
        assertFalse(restarted.installed())
        assertNull(restarted.authorize(alarm, zoned))
    }
}
