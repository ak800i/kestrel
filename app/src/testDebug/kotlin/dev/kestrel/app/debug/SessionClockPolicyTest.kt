package dev.kestrel.app.debug

import dev.kestrel.agent.port.AlarmIdentity
import dev.kestrel.agent.port.OperationState
import dev.kestrel.app.agent.MemorySettings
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
