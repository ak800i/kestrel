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
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** The policy's clock in the tests: the device's time and its elapsed time, which run together unless a test parts them. */
internal class TestPolicyClock(start: ZonedDateTime) : PolicyClock {
    private val origin = start.toInstant()
    var wall: ZonedDateTime = start
    var elapsed: Long = ORIGIN
    var boot: String? = "7"

    override fun now() = PolicyTime(wall, boot, elapsed)

    /** Both clocks at [time], as they run when nobody changes the device's clock. */
    fun set(time: ZonedDateTime) {
        wall = time
        elapsed = ORIGIN + Duration.between(origin, time.toInstant()).toMillis()
    }

    private companion object {
        const val ORIGIN = 3_600_000L
    }
}

class SessionClockPolicyTest {
    // A read of the stored policy that a test holds until it releases [held]; [reading] says that the read has begun.
    private var held: CompletableDeferred<Unit>? = null
    private var reading = CompletableDeferred<Unit>()
    private val table = MemorySettings.table(beforeGet = {
        held?.let {
            held = null
            reading.complete(Unit)
            it.await()
        }
    })
    private val now = LocalDateTime.of(2031, 2, 2, 9, 0)
    private val zoned = now.atZone(ZoneId.of("Europe/Belgrade"))
    private val alarm = AlarmIdentity("K123abcd", LocalTime.NOON, emptySet(), now.toLocalDate(), now.plusDays(3).toLocalDate())
    private val clock = TestPolicyClock(zoned)
    private val policy = SessionClockPolicy(table.store, clock)
    private val instant = zoned.toInstant()
    private val until = instant.plusSeconds(1800)
    private val alarmIntent = IntentSpec("android.intent.action.SET_ALARM")

    private suspend fun grant(run: String, id: String, alarm: AlarmIdentity, until: Instant = this.until, at: ZonedDateTime = zoned) {
        clock.set(at)
        policy.grant(run, id, alarm, until, cutoff = until)
    }

    private suspend fun authorize(plan: AlarmIdentity, at: ZonedDateTime = zoned): String? {
        clock.set(at)
        return policy.authorize(plan)
    }

    private suspend fun dispatch(run: String, operation: String?, intent: IntentSpec, at: ZonedDateTime = zoned, send: suspend () -> ActionOutcome): ActionOutcome? {
        clock.set(at)
        return policy.dispatch(run, operation, intent, send)
    }

    @Test fun installationIsClosedUntilTheExactActiveRunGrantsAnAlarm() = runTest {
        assertFalse(policy.installed())
        policy.install()
        assertNull(authorize(alarm))
        policy.start("one")
        grant("one", "first", alarm)
        assertNull(authorize(alarm.copy(label = null)))
        assertNull(authorize(alarm.copy(label = "aK123abcd")))
        assertNull(authorize(alarm.copy(time = LocalTime.MIDNIGHT)))
        assertNull(authorize(alarm.copy(firstRing = now.toLocalDate().plusDays(1))))
        assertNull(authorize(alarm.copy(finalDate = null)))
        assertNull(authorize(alarm.copy(days = setOf(DayOfWeek.SUNDAY))))
        assertNull(authorize(alarm, zoned.plusSeconds(1)))
        assertEquals("first", authorize(alarm))
        assertNull(authorize(alarm))
    }

    @Test fun theStateNamesEachGrantOfTheRunByItsId() = runTest {
        policy.install()
        policy.start("one")
        assertTrue(policy.status(), policy.status().startsWith("clockPolicy=installed timerPolicy=record-1 active=one ended=none operations=none "))
        val later = alarm.copy(time = LocalTime.of(13, 0))
        grant("one", "first", alarm)
        grant("one", "second", later)
        assertEquals("first", authorize(alarm))
        assertTrue(policy.status(), " operations=first:launching,second:none " in policy.status())
        assertEquals("second", authorize(later))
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
        grant("one", "first", alarm)
        assertEquals("first", authorize(alarm))
        val restarted = SessionClockPolicy(table.store, clock)
        assertEquals(OperationState.LAUNCHING, restarted.operation("one"))
        assertTrue(restarted.advance("first", OperationState.LAUNCHED))
        assertTrue(restarted.advance("first", OperationState.MOVING))
        assertTrue(restarted.moving("first"))
        assertTrue(restarted.advance("first", OperationState.SAVED))
        assertEquals(OperationState.SAVED, SessionClockPolicy(table.store, clock).operation("one"))
        restarted.revoke("one")
        assertFalse(restarted.moving("first"))
        assertFalse(restarted.advance("first", OperationState.DONE))
    }

    @Test fun revocationWaitsUntilAnInFlightDispatchReturns() = runTest {
        policy.install()
        policy.start("one")
        grant("one", "id", alarm)
        val id = authorize(alarm)
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val launch = async {
            dispatch("one", id, alarmIntent) {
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
        assertNull(dispatch("one", id, alarmIntent) { error("dispatch after revoke") })
        // Review of plan 9C (A3): the revocation keeps the final state of the run's operations as its evidence.
        assertTrue(policy.status(), " ended=one operations=id:launched " in policy.status())
    }

    // Review of plan 9C (A5): the undated intent sets the alarm's next occurrence when it arrives. A change of the zone
    // backwards after the authorization makes that today, an hour away, instead of the authorized tomorrow.
    @Test fun theDispatchRefusesWhenTheNextOccurrenceIsNoLongerTheAuthorizedFirstRing() = runTest {
        val tomorrow = AlarmIdentity("K123abcd", LocalTime.of(8, 0), emptySet(), now.toLocalDate().plusDays(1), null)
        policy.install()
        policy.start("one")
        grant("one", "first", tomorrow)
        val id = authorize(tomorrow)
        assertEquals("first", id)
        val azores = zoned.withZoneSameInstant(ZoneId.of("Atlantic/Azores"))
        assertEquals(LocalTime.of(7, 0), azores.toLocalTime())
        assertNull(dispatch("one", id, alarmIntent, azores) { error("today's alarm") })
        assertTrue(dispatch("one", id, alarmIntent) { ActionOutcome(true) }?.done == true)
    }

    // Decision 19 (the A71's timer of 2026-12-23 rang until someone dismissed it): in an evaluation session on the A71 the
    // policy records the granted run's SET_TIMER instead of sending it, so no real timer ever starts there, and answers as
    // a send that succeeded. It records each such intent as it came, its length, skip-UI and whether it had a label, for
    // the timer task's check to judge; without the run's grant it records and sends nothing.
    @Test fun aGrantedTimerIsRecordedAndNeverSent() = runTest {
        policy.install()
        policy.start("other")
        val timer = ClockIntents.timer(300, null)
        assertNull(dispatch("other", null, timer) { error("unrelated task") })
        policy.revoke("other")
        policy.start("timer")
        policy.grantTimer("timer", until)
        assertNull(dispatch("other", null, timer) { error("stale task") })
        assertTrue(dispatch("timer", null, ClockIntents.timer(300, "5 minute timer")) { error("a real timer started") }?.done == true)
        assertTrue(dispatch("timer", null, ClockIntents.timer(301, null)) { error("a real timer started") }?.done == true)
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
            val at = case.second.atZone(belgrade)
            grant("one", "autumn".takeIf { index == 1 } ?: "case$index", case.first, at.toInstant().plusSeconds(1800), at)
        }
        assertEquals(listOf(null, "autumn", null, null), cases.map { (alarm, at) -> authorize(alarm, at.atZone(belgrade)) })
    }

    @Test fun theDispatchChecksTheLeadAgainRightBeforeTheSend() = runTest {
        policy.install()
        policy.start("one")
        grant("one", "first", alarm)
        val id = authorize(alarm)
        assertEquals("first", id)
        assertNull(dispatch("one", id, alarmIntent, zoned.plusSeconds(1)) { error("late send") })
    }

    // The review of plan 9C: a grant ends at the instant that the evaluation gives with it, the run's absolute deadline,
    // which the policy itself enforces at the authorization and again right before the send, for alarms and the timer.
    @Test fun aGrantEndsAtItsInstantAtTheAuthorizationAndAtTheSend() = runTest {
        val tomorrow = now.toLocalDate().plusDays(1)
        val late = AlarmIdentity("K123abcd", LocalTime.of(8, 0), emptySet(), tomorrow, tomorrow.plusDays(2))
        val early = late.copy(finalDate = null)
        policy.install()
        policy.start("one")
        grant("one", "late", late)
        grant("one", "sent", early)
        assertNull(authorize(late, zoned.plusSeconds(1801)))
        assertEquals("late", authorize(late, zoned.plusSeconds(1800)))
        val id = authorize(early, zoned.plusSeconds(1800))
        assertEquals("sent", id)
        assertNull(dispatch("one", id, alarmIntent, zoned.plusSeconds(1801)) { error("an alarm after the run's deadline") })
        assertTrue(dispatch("one", id, alarmIntent, zoned.plusSeconds(1800)) { ActionOutcome(true) }?.done == true)
        policy.revoke("one")
        policy.start("timer")
        clock.set(zoned)
        policy.grantTimer("timer", until)
        assertNull(dispatch("timer", null, ClockIntents.timer(300, null), zoned.plusSeconds(1801)) { error("a timer after the run's deadline") })
        assertTrue(dispatch("timer", null, ClockIntents.timer(300, null), zoned.plusSeconds(1800)) { error("a real timer started") }?.done == true)
    }

    // The review of 23cca8b1..3f03015e: moving the device's clock back cannot reopen a grant. Its end is also elapsed time
    // since the boot, which no change of the clock moves: at 1,801 s of elapsed time the grant has ended, also while the
    // device's clock says that no time has passed; at 1,800 s it still holds.
    @Test fun aGrantEndsByItsElapsedTimeAlsoWhenTheDevicesClockGoesBack() = runTest {
        val tomorrow = now.toLocalDate().plusDays(1)
        val late = AlarmIdentity("K123abcd", LocalTime.of(8, 0), emptySet(), tomorrow, tomorrow.plusDays(2))
        val early = late.copy(finalDate = null)
        policy.install()
        policy.start("one")
        grant("one", "late", late)
        grant("one", "sent", early)
        assertEquals("sent", authorize(early))
        fun rolledBack(elapsed: Long) {
            clock.set(zoned.plusSeconds(elapsed))
            clock.wall = zoned
        }
        rolledBack(1801)
        assertNull(policy.authorize(late))
        rolledBack(1801)
        assertNull(policy.dispatch("one", "sent", alarmIntent) { error("an alarm after the run's elapsed deadline") })
        rolledBack(1800)
        assertEquals("late", policy.authorize(late))
        policy.revoke("one")
        policy.start("timer")
        clock.set(zoned)
        policy.grantTimer("timer", until)
        rolledBack(1801)
        assertNull(policy.dispatch("timer", null, ClockIntents.timer(300, null)) { error("a timer after the run's elapsed deadline") })
    }

    // The review of 23cca8b1..3f03015e: elapsed time counts from the boot, so a grant of another boot, after a restart of
    // the device, has ended; and a grant needs its boot named, without which no elapsed deadline can be set.
    @Test fun aRebootEndsEveryGrantAndAnUnnamedBootGrantsNothing() = runTest {
        policy.install()
        policy.start("one")
        grant("one", "first", alarm)
        clock.boot = "8"
        assertNull(policy.authorize(alarm))
        clock.boot = null
        assertNull(policy.authorize(alarm))
        val other = alarm.copy(time = LocalTime.of(13, 0))
        assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { policy.grant("one", "second", other, until, until) } }
        policy.revoke("one")
        policy.start("timer")
        assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { policy.grantTimer("timer", until) } }
        assertTrue(policy.status(), " operations=none timer=none " in policy.status())
    }

    // The review of 23cca8b1..3f03015e: the policy reads its own time after the stored state and right before the send. A
    // read of the state that is held until the grant has ended, or until the first ring is within the lead, sends nothing.
    @Test fun aSlowReadOfThePolicyCannotCarryASendPastItsEnd() = runTest {
        val tomorrow = now.toLocalDate().plusDays(1)
        val dated = AlarmIdentity("K123abcd", LocalTime.of(8, 0), emptySet(), tomorrow, tomorrow.plusDays(2))
        policy.install()
        policy.start("one")
        grant("one", "past-end", dated)
        grant("one", "past-lead", alarm)
        assertEquals("past-end", authorize(dated, zoned.plusSeconds(1799)))
        assertEquals("past-lead", authorize(alarm))
        for ((id, after) in listOf("past-end" to zoned.plusSeconds(1801), "past-lead" to zoned.plusSeconds(1))) {
            clock.set(if (id == "past-end") zoned.plusSeconds(1799) else zoned)
            val release = CompletableDeferred<Unit>()
            reading = CompletableDeferred()
            held = release
            val send = async { policy.dispatch("one", id, alarmIntent) { error("sent after a held read: $id") } }
            reading.await()
            clock.set(after)
            release.complete(Unit)
            assertNull(id, send.await())
        }
    }

    // The review of 23cca8b1..3f03015e: the move's start and each of the editor's presses, Save among them, need a grant
    // that has not ended; an operation that the end cuts short keeps its state as the recovery's evidence, never done.
    @Test fun aGrantThatEndsBeforeTheEditorStartsNoMoveAndKeepsItsState() = runTest {
        policy.install()
        policy.start("one")
        grant("one", "first", alarm)
        assertEquals("first", authorize(alarm))
        assertTrue(dispatch("one", "first", alarmIntent) { ActionOutcome(true) }?.done == true)
        clock.set(zoned.plusSeconds(1801))
        assertFalse(policy.advance("first", OperationState.MOVING))
        assertFalse(policy.moving("first"))
        assertFalse(policy.advance("first", OperationState.DONE))
        assertTrue(policy.status(), " operations=first:launched " in policy.status())
    }

    @Test fun aGrantThatEndsRightBeforeSaveRefusesSaveAndKeepsTheMove() = runTest {
        policy.install()
        policy.start("one")
        grant("one", "first", alarm)
        assertEquals("first", authorize(alarm))
        assertTrue(dispatch("one", "first", alarmIntent) { ActionOutcome(true) }?.done == true)
        clock.set(zoned.plusSeconds(1800))
        assertTrue(policy.advance("first", OperationState.MOVING))
        assertTrue(policy.moving("first"))
        clock.set(zoned.plusSeconds(1801))
        assertFalse(policy.moving("first"))
        assertFalse(policy.advance("first", OperationState.DONE))
        assertTrue(policy.status(), " operations=first:moving " in policy.status())
    }

    // The review of plan 9C's round 5: the policy decides each press of the editor at the press, after the screen's waits,
    // and holds its lock until the press returns. A revocation while a press is suspended inside it waits for it; the end of
    // the grant while it is suspended there stops it at its hand-over; and either one while the press waits before the
    // policy's decision, as for the confirmation card to close, refuses it without pressing.
    private suspend fun moving(): String {
        policy.install()
        policy.start("one")
        grant("one", "first", alarm)
        assertEquals("first", authorize(alarm))
        assertTrue(dispatch("one", "first", alarmIntent) { ActionOutcome(true) }?.done == true)
        assertTrue(policy.advance("first", OperationState.MOVING))
        return "first"
    }

    @Test fun revocationWaitsUntilAPressInFlightReturns() = runTest {
        val id = moving()
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val press = async {
            policy.press(id) { allows ->
                entered.complete(Unit)
                release.await()
                ActionOutcome(allows())
            }
        }
        entered.await()
        val revoke = async(start = CoroutineStart.UNDISPATCHED) { policy.revoke("one") }
        try {
            assertFalse(revoke.isCompleted)
        } finally {
            release.complete(Unit)
        }
        assertTrue(press.await()!!.done)
        assertTrue(revoke.await(), " ended=one operations=first:moving " in revoke.await())
        assertNull(policy.press(id) { error("a press after the revocation") })
    }

    @Test fun aGrantThatEndsWhileAPressIsSuspendedStopsItAtItsHandOver() = runTest {
        val id = moving()
        val outcome = policy.press(id) { allows ->
            clock.set(zoned.plusSeconds(1801))
            ActionOutcome(allows())
        }
        assertFalse(outcome!!.done)
    }

    @Test fun anEndOrARevocationWhileThePressWaitsBeforeTheDecisionRefusesIt() = runTest {
        val id = moving()
        assertTrue(policy.moving(id))
        clock.set(zoned.plusSeconds(1801))
        assertNull(policy.press(id) { error("a press after the grant's end") })
        clock.set(zoned.plusSeconds(1800))
        assertTrue(policy.press(id) { allows -> ActionOutcome(allows()) }!!.done)
        policy.revoke("one")
        assertNull(policy.press(id) { error("a press after the revocation") })
    }

    // The review of 23cca8b1..3f03015e: a grant that reaches Kestrel after the cutoff that its setup gave it is refused, so
    // that a delay between the setup's check of its bound and Kestrel cannot carry a grant past that bound.
    @Test fun aGrantThatArrivesAfterItsCutoffIsRefused() = runTest {
        policy.install()
        policy.start("one")
        val cutoff = instant.plusSeconds(60)
        clock.set(zoned.plusSeconds(61))
        assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { policy.grant("one", "first", alarm, until, cutoff) } }
        assertTrue(policy.status(), " operations=none " in policy.status())
        clock.set(zoned.plusSeconds(60))
        policy.grant("one", "first", alarm, until, cutoff)
        assertTrue(policy.status(), " operations=first:none " in policy.status())
    }

    @Test fun aGrantMustEndAfterItsTimeAndWithinTheLongestGrant() = runTest {
        policy.install()
        policy.start("one")
        clock.set(zoned)
        for (end in listOf(instant, instant.minusSeconds(1), instant.plus(SessionClockPolicy.MAX_GRANT).plusSeconds(1))) {
            assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { policy.grant("one", "first", alarm, end, end) } }
            assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { policy.grantTimer("one", end) } }
        }
        val longest = instant.plus(SessionClockPolicy.MAX_GRANT)
        policy.grant("one", "first", alarm, longest, longest)
    }

    // The review of plan 9C: the evaluation grants a timer only to a policy that names its recording-only capability.
    @Test fun theStateNamesTheRecordingOnlyTimerCapability() = runTest {
        policy.install()
        assertTrue(policy.status(), policy.status().startsWith("clockPolicy=installed timerPolicy=record-1 "))
    }

    @Test fun unusedGrantsDoNotSurviveTheRun() = runTest {
        policy.install()
        policy.start("one")
        grant("one", "first", alarm)
        policy.revoke("one")
        policy.start("two")
        assertNull(authorize(alarm))
        assertNull(policy.operation("one"))
    }

    @Test fun missingOrDamagedPolicyNeverAuthorizesAnything() = runTest {
        policy.install()
        policy.start("one")
        grant("one", "first", alarm)
        table.damage(SessionClockPolicy.KEY.name)
        val restarted = SessionClockPolicy(table.store, clock)
        assertFalse(restarted.installed())
        assertNull(restarted.authorize(alarm))
        table.delete(SessionClockPolicy.KEY.name)
        assertFalse(restarted.installed())
        assertNull(restarted.authorize(alarm))
    }
}
