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
import org.junit.Assert.assertThrows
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
    private val instant = zoned.toInstant()
    private val until = instant.plusSeconds(1800)

    @Test fun installationIsClosedUntilTheExactActiveRunGrantsAnAlarm() = runTest {
        assertFalse(policy.installed())
        policy.install()
        assertNull(policy.authorize(alarm, zoned))
        policy.start("one")
        policy.grant("one", "first", alarm, until, instant)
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
        assertTrue(policy.status(), policy.status().startsWith("clockPolicy=installed timerPolicy=record-1 active=one ended=none operations=none "))
        val later = alarm.copy(time = LocalTime.of(13, 0))
        policy.grant("one", "first", alarm, until, instant)
        policy.grant("one", "second", later, until, instant)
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
        policy.grant("one", "first", alarm, until, instant)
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
        policy.grant("one", "id", alarm, until, instant)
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

    // Review of plan 9C (A5): the undated intent sets the alarm's next occurrence when it arrives. A change of the zone
    // backwards after the authorization makes that today, an hour away, instead of the authorized tomorrow.
    @Test fun theDispatchRefusesWhenTheNextOccurrenceIsNoLongerTheAuthorizedFirstRing() = runTest {
        val tomorrow = AlarmIdentity("K123abcd", LocalTime.of(8, 0), emptySet(), now.toLocalDate().plusDays(1), null)
        policy.install()
        policy.start("one")
        policy.grant("one", "first", tomorrow, until, instant)
        val id = policy.authorize(tomorrow, zoned)
        assertEquals("first", id)
        val azores = zoned.withZoneSameInstant(ZoneId.of("Atlantic/Azores"))
        assertEquals(LocalTime.of(7, 0), azores.toLocalTime())
        assertNull(policy.dispatch("one", id, IntentSpec("android.intent.action.SET_ALARM"), azores) { error("today's alarm") })
        assertTrue(policy.dispatch("one", id, IntentSpec("android.intent.action.SET_ALARM"), zoned) { ActionOutcome(true) }?.done == true)
    }

    // Decision 19 (the A71's timer of 2026-12-23 rang until someone dismissed it): in an evaluation session on the A71 the
    // policy records the granted run's SET_TIMER instead of sending it, so no real timer ever starts there, and answers as
    // a send that succeeded. It records each such intent as it came, its length, skip-UI and whether it had a label, for
    // the timer task's check to judge; without the run's grant it records and sends nothing.
    @Test fun aGrantedTimerIsRecordedAndNeverSent() = runTest {
        policy.install()
        policy.start("other")
        val timer = ClockIntents.timer(300, null)
        assertNull(policy.dispatch("other", null, timer, zoned) { error("unrelated task") })
        policy.revoke("other")
        policy.start("timer")
        policy.grantTimer("timer", until, instant)
        assertNull(policy.dispatch("other", null, timer, zoned) { error("stale task") })
        assertTrue(policy.dispatch("timer", null, ClockIntents.timer(300, "5 minute timer"), zoned) { error("a real timer started") }?.done == true)
        assertTrue(policy.dispatch("timer", null, ClockIntents.timer(301, null), zoned) { error("a real timer started") }?.done == true)
        assertTrue(policy.status(), " timer=granted timers=300:skip:labelled,301:skip:unlabelled " in policy.status())
        // The revocation keeps them as the ended run's evidence until the next run starts.
        val ended = policy.revoke("timer")
        assertTrue(ended, " ended=timer " in ended && " timers=300:skip:labelled,301:skip:unlabelled " in ended)
        policy.start("next")
        assertTrue(policy.status(), " timer=none timers=none " in policy.status())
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
        for ((index, case) in cases.withIndex()) {
            val at = case.second.atZone(belgrade).toInstant()
            policy.grant("one", "autumn".takeIf { index == 1 } ?: "case$index", case.first, at.plusSeconds(1800), at)
        }
        assertEquals(listOf(null, "autumn", null, null), cases.map { (alarm, at) -> policy.authorize(alarm, at.atZone(belgrade)) })
    }

    @Test fun theDispatchChecksTheLeadAgainRightBeforeTheSend() = runTest {
        policy.install()
        policy.start("one")
        policy.grant("one", "first", alarm, until, instant)
        val id = policy.authorize(alarm, zoned)
        assertEquals("first", id)
        assertNull(policy.dispatch("one", id, IntentSpec("android.intent.action.SET_ALARM"), zoned.plusSeconds(1)) { error("late send") })
    }

    // The review of plan 9C: a grant ends at the instant that the evaluation gives with it, the run's absolute deadline,
    // which the policy itself enforces at the authorization and again right before the send, for alarms and the timer.
    @Test fun aGrantEndsAtItsInstantAtTheAuthorizationAndAtTheSend() = runTest {
        val tomorrow = now.toLocalDate().plusDays(1)
        val late = AlarmIdentity("K123abcd", LocalTime.of(8, 0), emptySet(), tomorrow, tomorrow.plusDays(2))
        val early = late.copy(finalDate = null)
        policy.install()
        policy.start("one")
        policy.grant("one", "late", late, until, instant)
        policy.grant("one", "sent", early, until, instant)
        assertNull(policy.authorize(late, zoned.plusSeconds(1801)))
        assertEquals("late", policy.authorize(late, zoned.plusSeconds(1800)))
        val id = policy.authorize(early, zoned.plusSeconds(1800))
        assertEquals("sent", id)
        val alarmIntent = IntentSpec("android.intent.action.SET_ALARM")
        assertNull(policy.dispatch("one", id, alarmIntent, zoned.plusSeconds(1801)) { error("an alarm after the run's deadline") })
        assertTrue(policy.dispatch("one", id, alarmIntent, zoned.plusSeconds(1800)) { ActionOutcome(true) }?.done == true)
        policy.revoke("one")
        policy.start("timer")
        policy.grantTimer("timer", until, instant)
        assertNull(policy.dispatch("timer", null, ClockIntents.timer(300, null), zoned.plusSeconds(1801)) { error("a timer after the run's deadline") })
        assertTrue(policy.dispatch("timer", null, ClockIntents.timer(300, null), zoned.plusSeconds(1800)) { error("a real timer started") }?.done == true)
    }

    @Test fun aGrantMustEndAfterItsTimeAndWithinTheLongestGrant() = runTest {
        policy.install()
        policy.start("one")
        for (end in listOf(instant, instant.minusSeconds(1), instant.plus(SessionClockPolicy.MAX_GRANT).plusSeconds(1))) {
            assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { policy.grant("one", "first", alarm, end, instant) } }
            assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { policy.grantTimer("one", end, instant) } }
        }
        policy.grant("one", "first", alarm, instant.plus(SessionClockPolicy.MAX_GRANT), instant)
    }

    // The review of plan 9C: the evaluation grants a timer only to a policy that names its recording-only capability.
    @Test fun theStateNamesTheRecordingOnlyTimerCapability() = runTest {
        policy.install()
        assertTrue(policy.status(), policy.status().startsWith("clockPolicy=installed timerPolicy=record-1 "))
    }

    @Test fun unusedGrantsDoNotSurviveTheRun() = runTest {
        policy.install()
        policy.start("one")
        policy.grant("one", "first", alarm, until, instant)
        policy.revoke("one")
        policy.start("two")
        assertNull(policy.authorize(alarm, zoned))
        assertNull(policy.operation("one"))
    }

    @Test fun missingOrDamagedPolicyNeverAuthorizesAnything() = runTest {
        policy.install()
        policy.start("one")
        policy.grant("one", "first", alarm, until, instant)
        table.damage(SessionClockPolicy.KEY.name)
        val restarted = SessionClockPolicy(table.store)
        assertFalse(restarted.installed())
        assertNull(restarted.authorize(alarm, zoned))
        table.delete(SessionClockPolicy.KEY.name)
        assertFalse(restarted.installed())
        assertNull(restarted.authorize(alarm, zoned))
    }
}
