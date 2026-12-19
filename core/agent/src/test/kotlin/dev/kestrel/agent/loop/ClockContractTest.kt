package dev.kestrel.agent.loop

import dev.kestrel.agent.loop.clock.ClockApp
import dev.kestrel.agent.loop.clock.ClockApps
import dev.kestrel.agent.loop.clock.ClockCapability
import dev.kestrel.agent.loop.clock.ClockCard
import dev.kestrel.agent.loop.clock.ClockSearch
import dev.kestrel.agent.loop.clock.FiringPlan
import dev.kestrel.agent.loop.clock.GoogleClock
import dev.kestrel.agent.loop.clock.ListOrder
import dev.kestrel.agent.loop.clock.RegisteredClock
import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.tools.AlarmPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class ClockContractTest {
    private val date = LocalDate.of(2026, 12, 16)
    private val time = LocalTime.of(10, 45)
    private val asked = AlarmPlan.Asked(time, emptySet(), date.plusDays(2))

    @Test
    fun samsungCanCheckAndUnknownClocksAreNotRegistered() {
        assertEquals(ClockCapability.entries.toSet(), ClockApps.of("com.google.android.deskclock")?.capabilities)
        assertEquals(setOf(ClockCapability.READ, ClockCapability.CHECK), ClockApps.of("com.sec.android.app.clockpackage")?.capabilities)
        assertNull(ClockApps.of("com.example.clock"))
    }

    @Test
    fun checkOnlyRefusesMovesButStillAllowsTheNextRing() {
        val clock = RegisteredClock(GoogleClock, setOf(ClockCapability.CHECK, ClockCapability.READ))
        assertFalse(clock.canSet(asked.plan(date.atStartOfDay())))
        assertTrue(clock.canSet(asked.plan(date.plusDays(2).atStartOfDay())))
    }

    @Test
    fun crossingTheAlarmMinuteRecomputesTheIntentDay() {
        val at = date.atTime(10, 45, 10)
        assertEquals(date, FiringPlan.of(asked, null, date.atTime(10, 44, 50)).next)
        assertEquals(date.plusDays(1), FiringPlan.of(asked, null, at).next)
    }

    @Test
    fun crossingMidnightDoesNotAdvanceTheNextRingTwice() {
        val nextDay = date.plusDays(1)
        assertEquals(nextDay, FiringPlan.of(asked, null, date.atTime(23, 59, 50)).next)
        assertEquals(nextDay, FiringPlan.of(asked, null, nextDay.atTime(0, 0, 10)).next)
    }

    @Test
    fun anArrangedListTurnsAtTheBottomAndStopsOnlyAfterTheTop() {
        val app = object : ClockApp by GoogleClock { override val order = ListOrder.AS_ARRANGED }
        val search = ClockSearch(app)
        assertEquals(Direction.DOWN, search.direction(Direction.UP))
        search.reachedEnd(Direction.DOWN)
        assertEquals(Direction.UP, search.direction(Direction.DOWN))
        search.reachedEnd(Direction.UP)
        assertNull(search.direction(Direction.DOWN))
    }

    @Test
    fun anUnplacedWindowInvalidatesTheReadEvenIfEarlierCardsWereWhole() {
        val card = ClockCard(time, null, emptySet(), true, date)
        val reading = ClockListReading()
        assertTrue(reading.add(ClockWindow(listOf(ShownCard(card, 5, 100)), 0, 100), null))
        assertFalse(reading.add(ClockWindow(listOf(ShownCard(card.copy(on = false), 0, 90)), 0, 100), Direction.DOWN))
        assertTrue(reading.finish(top = true, bottom = true) is ListRead.Incomplete)
    }

    @Test
    fun readingOnlyOneEndCannotProveAnEmptyInventory() {
        val reading = ClockListReading()
        reading.add(ClockWindow(emptyList(), 0, 100), null)
        assertTrue(reading.finish(top = true, bottom = false) is ListRead.Incomplete)
        assertTrue(reading.finish(top = true, bottom = true) is ListRead.Complete)
    }
}
