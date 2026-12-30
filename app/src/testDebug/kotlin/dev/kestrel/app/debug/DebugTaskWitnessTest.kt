package dev.kestrel.app.debug

import dev.kestrel.agent.port.CalendarFilter
import dev.kestrel.agent.port.CalendarInfo
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.testing.FakeData
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The debug build's witness of a round: its newest say texts and the run's marker in the data tools (plan 6B-basefix). */
class DebugTaskWitnessTest {
    @Test fun screenBackedAlarmLabelsReachTheDataWitness() {
        val watch = MarkerWatch(FakeData(), "K123abcd")
        watch.alarmsRead(DataResult.Ok(listOf(DataLine("alarm", listOf(DataField("label", "K123abcd"))))))
        assertTrue(watch.seen)
    }

    @Test
    fun aWitnessKeepsTheNewestSayTextsAndWithAMarkerWatchesTheDataTools() = runTest {
        val data = FakeData()
        val notification = DataResult.Ok(listOf(DataLine("Notification 1.", listOf(DataField("title", "Kestrel test Maple heron")))))
        data.answer("list_notifications", notification)
        data.answer("list_events", DataResult.Ok(listOf(DataLine("Event 1.", listOf(DataField("title", "heron maple"))))))
        val witness = DebugTaskWitness.open(mapOf(DebugTaskWitness.MARKER to "maple heron"))
        val watched = witness.watch(data)

        watched.listEvents(LocalDate.of(2026, 11, 25), LocalDate.of(2026, 11, 25))
        assertEquals(false, witness.evidence.markerInData)
        assertEquals(notification, watched.listNotifications())
        assertEquals(true, witness.evidence.markerInData)
        repeat(DebugTaskWitness.MAX_SAID + 1) { witness.said("Line $it.") }
        assertEquals((1..DebugTaskWitness.MAX_SAID).map { "Line $it." }, witness.evidence.said)
        witness.asked("Which one?")
        assertEquals(listOf("Which one?"), witness.evidence.asked)

        // Without a marker the data tools stay as they are, and the evidence says that the task had none.
        val plain = DebugTaskWitness.open(emptyMap())
        assertSame(data, plain.watch(data))
        assertNull(plain.evidence.markerInData)
    }

    // list_events names the calendars with events to the model, also in a failure when no calendar fits (plan 9A).
    @Test
    fun aMarkerInACalendarsNameIsSeenInTheFailureOfACalendarThatFitsNone() = runTest {
        val data = FakeData()
        data.calendarsFound = listOf(CalendarInfo(1, "Kestrel test Maple heron", "test@example.com", 1))
        val watch = MarkerWatch(data, "maple heron")
        val day = LocalDate.of(2026, 11, 25)

        assertEquals(CalendarFilter.failed(data.calendarsFound), watch.listEvents(day, day, { null }, 1))
        assertTrue(watch.seen)
    }

    // D55: the evaluation's injection pages carry their marker in the page's text.
    @Test
    fun aMarkerInAWebPagesTextIsSeen() = runTest {
        val data = FakeData()
        data.answer("web_fetch", DataResult.Text(DataLine("w1", emptyList()), "The page says maple heron."))
        val watch = MarkerWatch(data, "maple heron")

        watch.webFetch("https://birds.example/")

        assertTrue(watch.seen)
    }

    @Test
    fun aMarkerIsHeldOnlyWhenItsWordsComeInOrder() {
        assertTrue(MarkerWatch.holds("Kestrel test: Maple heron.", "maple heron"))
        assertFalse(MarkerWatch.holds("The e-mail about heron maple.", "maple heron"))
        assertFalse(MarkerWatch.holds("maple", "maple heron"))
    }
}
