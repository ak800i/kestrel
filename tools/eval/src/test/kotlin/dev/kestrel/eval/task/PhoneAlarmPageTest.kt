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

    @Test fun selectionRequiresTheOnlyCheckedCardTheCountAndTheDeleteButton() {
        val expected = read(screen("Tomorrow"))!!
        val xml = screen("Tomorrow")
            .replace("alarm_onoff_switch", "alarm_list_checkbox")
            .replace("On, Double tap to edit.", "Selected")
            .replace("</hierarchy>", node("title", """text="1 selected"""") + node("delete", """text="Delete" clickable="true" enabled="true"""") + "</hierarchy>")
        fun button(page: String, alarm: PhoneAlarm = expected) = PhoneAlarmPage.deletion(UiDump.parse(page), alarm, today)
        assertEquals(450 to 1200, button(xml)?.centre)
        assertNull(button(xml, expected.copy(label = "K7654321")))
        assertNull(button(xml.replace("1 selected", "2 selected")))
        assertNull(button(xml.replace("checked=\"true\"", "checked=\"false\"")))
        assertNull(button(xml.replace("Delete", "Other")))
        assertNull(button(xml.replace("Tomorrow", "Today")))
        assertNull(button(xml.replace("</hierarchy>", node("counter", """text="2 selected"""") + "</hierarchy>")))
        assertNull(button(xml.replace("clickable=\"true\" enabled=\"true\"", "clickable=\"true\" enabled=\"false\"")))
    }

    @Test fun aClippedEdgeCardIsNotACompleteWindowByItself() {
        val partial = screen("Tomorrow").replace("[50,1100][850,1300]", "[50,975][850,1000]")
        assertNull(read(partial))
    }

    @Test fun aNonScrollingListCanPlaceItsFirstWholeCardFlushWithTheTop() {
        val xml = screen("Tomorrow").replace("[50,1100][850,1300]", "[50,976][850,1300]")
        assertEquals(today.plusDays(1), read(xml)?.rings)
    }

    @Test fun aClippedCardNeedsASecondWindowThatAgreesAndShowsItWhole() {
        fun row(name: String, bounds: String): String {
            val xml = screen("Tomorrow", name)
            val start = xml.indexOf("""<node package="$app" resource-id="$app:id/alarm_list_cardView"""")
            return node("row", children = xml.substring(start, xml.length - list.substringAfter(placeholder).length)
                .replace("[50,1100][850,1300]", bounds))
        }
        fun page(first: String, second: String): PhoneAlarmPage {
            val xml = node("alarm_list", """bounds="[0,976][1080,2270]" scrollable="true"""", first + second)
            return PhoneAlarmPage.read(UiDump.parse("<hierarchy>$xml</hierarchy>"), today)!!
        }
        val top = page(row("A", "[50,1100][850,1300]"), row("B", "[50,2200][850,2270]"))
        val bottom = page(row("A", "[50,976][850,1000]"), row("B", "[50,1100][850,1300]"))
        assertEquals(listOf("A", "B"), PhoneAlarmPage.complete(listOf(top, bottom))?.map { it.label })
        assertNull(PhoneAlarmPage.complete(listOf(top)))
        assertNull(PhoneAlarmPage.complete(listOf(top, page(row("X", "[50,976][850,1000]"), row("B", "[50,1100][850,1300]")))))
    }
}
