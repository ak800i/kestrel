package dev.kestrel.agent

import dev.kestrel.agent.port.CalendarFilter
import dev.kestrel.agent.port.CalendarInfo
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `list_events`' `calendar` and `page` through the loop (plan 9A, Task 8): the name as the calendars' line showed it. */
class CalendarStepsTest {
    private val work = CalendarInfo(1, "Work", "work@example.com", 3)
    private val home = CalendarInfo(2, "Home", "home@example.com", 2)
    private val event = DataResult.Ok(listOf(DataLine("event · 2026-11-20 09:00 to 10:00 · no reminder", listOf(DataField("title", "Standup")))))

    private fun listEvents(vararg more: Pair<String, Any>) = call("list_events", null, null, null, "from" to "2026-11-20", "to" to "2026-11-20", *more)

    private fun finish(step: Int) = call("finish", null, null, null, "summary" to "Done.", "evidence" to listOf(mapOf("step" to step)))

    private suspend fun read(calendars: List<CalendarInfo>, vararg more: Pair<String, Any>): Harness {
        val harness = Harness(Screens.chats(), listOf(listEvents(*more), finish(1)))
        harness.data.calendarsFound = calendars
        harness.data.answer("list_events", event)
        assertEquals(EndReason.FINISHED, harness.run("what is in my work calendar today").end)
        return harness
    }

    @Test
    fun aCalendarByItsNameOrItsAccountNarrowsTheEventsToEveryCalendarThatItNames() = runTest {
        assertEquals(listOf(setOf(1L) to 2), read(listOf(home, work), "calendar" to "work", "page" to 2).data.eventReads)
        assertEquals(listOf(setOf(2L) to 1), read(listOf(home, work), "calendar" to "Home@Example.com").data.eventReads)
        // Two calendars with the same name are both meant; without a calendar, Kestrel reads every calendar's events.
        val other = CalendarInfo(3, "Work", "team@example.com", 1)
        assertEquals(listOf(setOf(1L, 3L) to 1), read(listOf(home, work, other), "calendar" to "Work").data.eventReads)
        // A name that is near one calendar's name only, as the launcher's matcher judges it, names that calendar.
        val family = CalendarInfo(4, "Family", "home@example.com", 2)
        assertEquals(listOf(setOf(4L) to 1), read(listOf(work, family), "calendar" to "Famly").data.eventReads)
        val all = read(listOf(home, work))
        assertEquals(listOf(null to 1), all.data.eventReads)
    }

    // A listing by a calendar is one read of the port, which reads the provider's instances once and picks the calendar from
    // the calendars of that same read, so the pick and the events can't come from two reads that differ.
    @Test
    fun aListingByACalendarIsOneReadOfThePort() = runTest {
        assertEquals(listOf("list_events"), read(listOf(home, work), "calendar" to "work").data.calls)
    }

    @Test
    fun anAccountThatTheRedactionReplacedIsNamedByThePlaceholderThatTheRequestCarried() = runTest {
        val projects = CalendarInfo(5, "Projects", "ghp_AbCdEfGhIjKlMnOpQrStUvWxYz0123456789", 4)
        val harness = Harness(Screens.chats(), listOf(listEvents(), listEvents("calendar" to "[TOKEN_1]"), finish(2)))
        harness.data.calendarsFound = listOf(home, projects)
        harness.data.answer("list_events", DataResult.Ok(listOf(CalendarInfo.line(listOf(home, projects))!!)), event)

        assertEquals(EndReason.FINISHED, harness.run("what is in my projects calendar today").end)

        assertTrue(harness.requestText(1), harness.requestText(1).contains("account: \"[TOKEN_1]\""))
        assertEquals(listOf(null to 1, setOf(5L) to 1), harness.data.eventReads)
        assertFalse(harness.model.requests.indices.any { harness.requestText(it).contains("ghp_") })
    }

    @Test
    fun aCalendarThatFitsNoneFailsWithTheCalendarsLine() = runTest {
        val harness = Harness(Screens.chats(), listOf(listEvents("calendar" to "Gym"), call("fail", null, null, null, "reason" to "Stop.")))
        harness.data.calendarsFound = listOf(home, work)

        harness.run("what is in my gym calendar today")

        val text = harness.lastRequestText()
        assertTrue(text, text.contains("failed: ${CalendarFilter.NO_CALENDAR.removeSuffix(".")}"))
        assertTrue(text, text.contains("2 calendars with events · calendar (2 events): \"Home\" · account: \"home@example.com\" · calendar (3 events): \"Work\""))
        assertTrue(harness.data.eventReads.isEmpty())
    }
}
