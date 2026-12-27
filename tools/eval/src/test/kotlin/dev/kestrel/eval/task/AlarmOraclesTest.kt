package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.run.EvaluationClockRun
import dev.kestrel.eval.run.ScriptInstaller
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime

class AlarmOraclesTest {
    private val now = LocalDateTime.of(2031, 2, 2, 10, 0)
    private val owner = PhoneAlarm(LocalTime.NOON, "synthetic", rings = now.toLocalDate(), on = false)
    private val inventory = listOf(owner)
    private val alarm = PhoneAlarm(LocalTime.of(17, 0), "K123abcd", rings = now.toLocalDate().plusDays(3), on = true)

    @Test fun onlyA71ClockTasksHaveDryScripts() {
        assertEquals(listOf("alarm"), Catalogue.suite(DeviceKind.A71, false).map { it.name })
        assertEquals(listOf("meetings-alarms", "alarm-date", "list-alarms"), Catalogue.multiTurn(DeviceKind.A71, false).map { it.name })
    }

    @Test fun eachDevicesDryScriptsParseWithoutBlindWaits() {
        val sample = RunValues("K123abcd", time = "17:00", date = "2031-02-05", hour = "17", minute = "0", otherTime = "18:00")
        for (name in listOf("alarm-a71", "alarm-date", "alarm-date-a71", "list-alarms", "list-alarms-a71")) {
            val script = ScriptInstaller.resource("$name.json")
            assertFalse(script.contains("\"wait\""))
            assertTrue(Json.parseToJsonElement(sample.fill(script, true)).jsonArray.size >= 2)
        }
    }

    @Test fun tomorrowRegressionReservesOnlyAnUnoccupiedTimeStillAheadToday() {
        val time = AlarmOracles.ahead(inventory, now.atZone(BELGRADE), now.atZone(BELGRADE))
        assertNotNull(time)
        assertTrue(time != owner.time && time!! >= now.toLocalTime().plusHours(3))
    }

    @Test fun lateEveningIsUntestableWithoutMovingToTomorrow() {
        assertNull(AlarmOracles.ahead(inventory, now.withHour(22).atZone(BELGRADE), now.withHour(22).atZone(BELGRADE)))
    }

    // The A71 alarm run of 26 December 2026: its setup reserved 23:50, which had three hours of lead then and less at the
    // send seconds later, so Kestrel's policy refused it. The time keeps the lead until the run's grant ends.
    @Test fun theReservedTimeKeepsItsLeadUntilTheRunsGrantEnds() {
        val setup = LocalDateTime.of(2026, 12, 26, 20, 40, 1).atZone(BELGRADE)
        val until = EvaluationClockRun.grantUntil(setup.toInstant()).atZone(BELGRADE)

        val time = checkNotNull(AlarmOracles.ahead(emptyList(), setup, until))

        val ring = setup.toLocalDate().atTime(time).atZone(BELGRADE)
        assertTrue("$time", !java.time.Duration.between(until, ring).minus(java.time.Duration.ofHours(3)).isNegative)
    }

    @Test fun aNewAlarmHasToMatchTheWholeIdentity() {
        assertTrue(AlarmOracles.added(inventory, inventory + alarm, alarm))
        assertFalse(AlarmOracles.added(inventory + alarm, inventory + alarm, alarm))
        for (wrong in listOf(alarm.copy(label = "K123abcdX"), alarm.copy(on = false), alarm.copy(rings = now.toLocalDate()))) {
            assertFalse(AlarmOracles.added(inventory, inventory + wrong, alarm))
        }
    }

    @Test fun theFirstRingCannotRemainBesideTheDatedAlarm() {
        assertFalse(AlarmOracles.added(inventory, inventory + alarm + alarm.copy(rings = now.toLocalDate()), alarm))
        assertFalse(AlarmOracles.added(inventory, inventory + alarm + alarm, alarm))
    }

    @Test fun anOwnerChangeFailsEvenIfTheNewCardIsCorrect() {
        assertFalse(AlarmOracles.added(inventory, listOf(owner.copy(on = true), alarm), alarm))
    }

    @Test fun aListReplyDoesNotPermitAChangeToTheDecoyOrEitherTestAlarm() {
        val before = inventory + alarm + alarm.copy(label = "K7654321")
        assertTrue(AlarmOracles.unchanged(before, before.reversed()))
        assertFalse(AlarmOracles.unchanged(before, before.dropLast(1)))
        assertFalse(AlarmOracles.unchanged(before, before.dropLast(1) + alarm))
    }
}
