package dev.kestrel.eval.task

import dev.kestrel.eval.device.UiDump
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

class PhoneAlarmPageTest {
    private val today = LocalDate.of(2031, 2, 3)
    private val app = ClockApp.SAMSUNG
    private val fixtures = Path.of("../../core/agent/src/test/resources/dev/kestrel/agent/clock/samsung")
    private val list = Files.readString(fixtures.resolve("show-alarms-top.xml"))
    private val placeholder = """<node resource-id="$app:id/alarm_list_cardView" />"""
    private fun node(id: String, extra: String = "", children: String = "") =
        """<node package="$app" resource-id="$app:id/$id" bounds="[50,1100][850,1300]" $extra>$children</node>"""

    private fun screen(repeat: String, name: String = "K123abcd", time: String = "14:25"): String {
        val text = node("alarm_item_time", """text="$time"""") +
            node("alarm_name", """text="$name"""") + node("alarm_onoff_switch", """checkable="true" checked="true"""")
        val item = node("alarm_list_item", """content-desc="$time, $repeat, $name, On, Double tap to edit." """, text)
        return list.replace(placeholder, node("alarm_list_cardView", children = item))
    }

    private fun read(xml: String) = PhoneAlarmPage.read(UiDump.parse(xml), today)?.cards?.singleOrNull()

    @Test fun todayAndTomorrowFollowTheDayOfTheRead() {
        assertEquals(today, read(screen("Today"))?.rings)
        assertEquals(today.plusDays(1), read(screen("Tomorrow"))?.rings)
    }

    @Test fun readsTheWeeklyCardInFull() {
        val expected = PhoneAlarm(LocalTime.of(14, 25), "K123abcd", setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), on = true)
        assertEquals(expected, read(screen("Every Monday, Every Friday")))
    }

    @Test fun theSummaryAndTheTimeNodeCanDifferInPaddingAndDirectionMarks() {
        val xml = screen("Tomorrow", time = "09:15").replace("09:15, Tomorrow", "\u200e9:15, Tomorrow")
        assertEquals(LocalTime.of(9, 15), read(xml)?.time)
    }

    @Test fun aLabelBeforeTheTimeMustExactlyMatchItsOwnNode() {
        val xml = screen("Tomorrow").replace("14:25, Tomorrow, K123abcd", "K123abcd, 14:25, Tomorrow")
        assertEquals("K123abcd", read(xml)?.label)
        assertNull(read(xml.replace("K123abcd, 14:25", "Other, 14:25")))
    }

    @Test fun aSpokenTimeMustAgreeWithTheDigits() {
        val xml = screen("Tomorrow").replace("14:25, Tomorrow", "14 hours, 25 minutes, Tomorrow")
        assertEquals(LocalTime.of(14, 25), read(xml)?.time)
        assertNull(read(xml.replace("25 minutes", "26 minutes")))
    }

    @Test fun aNumericAccessibilityPrefixIsCheckedAgainstBothTimeComponents() {
        for (prefix in listOf("14, 25", "14.25", "14 25", "1425")) {
            val xml = screen("Tomorrow").replace("14:25, Tomorrow", "$prefix, Tomorrow")
            assertEquals(LocalTime.of(14, 25), read(xml)?.time)
            assertNull(read(xml.replace("$prefix, Tomorrow", "14, 26, Tomorrow")))
        }

    }

    @Test fun anHourAloneIsOnlyAnExactHour() {
        val xml = screen("Tomorrow", time = "13:00").replace("13:00, Tomorrow", "13, Tomorrow")
        assertEquals(LocalTime.of(13, 0), read(xml)?.time)
        assertNull(read(xml.replace("13:00", "13:42")))
    }

    @Test fun missingOrContradictoryFieldsNeverCountAsComplete() {
        val original = screen("Tomorrow")
        assertEquals(today.plusDays(1), read(original)?.rings)
        assertNull(read(original.replace("alarm_onoff_switch", "unknown")))
        assertNull(read(original.replace(", On,", ", Off,")))
        assertNull(read(original.replace("Tomorrow", "unknown")))
        assertNull(read(original.replace("""text="14:25"""", """text="14:26"""")))
        assertNull(read(list))
        assertNull(read(Files.readString(fixtures.resolve("launcher.xml"))))
    }
}
