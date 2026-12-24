package dev.kestrel.eval.task

import dev.kestrel.eval.device.UiDump
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

class PhoneAlarmPageTest {
    private val today = LocalDate.of(2031, 2, 3)
    private val app = SamsungListXml.APP
    private val fixtures = Path.of("../../core/agent/src/test/resources/dev/kestrel/agent/clock/samsung")
    private val list = SamsungListXml.list
    private val placeholder = SamsungListXml.placeholder
    private fun node(id: String, extra: String = "", children: String = "", bounds: String = "[50,1100][850,1300]") =
        SamsungListXml.node(id, extra, children, bounds)

    private fun card(repeat: String, name: String = "K123abcd", time: String = "14:25", bounds: String = "[50,1100][850,1300]") =
        SamsungListXml.card(repeat, name, time, bounds)

    // [after] are rows of the list after the card's own row.
    private fun screen(repeat: String, name: String = "K123abcd", time: String = "14:25", after: String = ""): String =
        SamsungListXml.screen(repeat, name, time, after)

    private fun row(card: String) = """<node package="$app" class="android.widget.LinearLayout">$card</node>"""

    private fun read(xml: String) = PhoneAlarmPage.read(UiDump.parse(xml), today)?.cards?.singleOrNull()

    @Test fun aRecordedMoveCanDiscardTheVerifiedThreeButtonDialogButCannotSaveIt() {
        val dialog = Files.readString(fixtures.resolve("discard.xml")).replace("""<node resource-id="android:id/contentPanel" />""", "")
        val nodes = UiDump.parse(dialog).nodes
        val moved = listOf(PhoneAlarm(LocalTime.of(8, 0), "K123abcd", rings = today, on = true))
        assertEquals(EditorExit.Press(nodes.single { it.text == "Discard" }.bounds!!, true), PhoneAlarmPage.exit(UiDump.parse(dialog), moved, editorVerified = true))
        assertEquals(EditorExit.Press(nodes.single { it.text == "Cancel" }.bounds!!, false), PhoneAlarmPage.exit(UiDump.parse(dialog), moved, editorVerified = false))
        assertNull(PhoneAlarmPage.exit(UiDump.parse(dialog.replace("Discard", "Save")), moved, editorVerified = true))
    }

    @Test fun zeroBoundsRequireASwipeEvenWhenTheRecyclerViewReportsNoScroll() {
        val full = screen("Tomorrow")
        val hidden = full.replace("[50,1100][850,1300]", "[0,0][0,0]").replace("alarm_item_time", "hidden")
        val first = PhoneAlarmPage.read(UiDump.parse(hidden), today)!!
        assertEquals(true, first.scrollable)
        assertNull(PhoneAlarmPage.complete(listOf(first)))
        val other = PhoneAlarmPage.read(UiDump.parse(full), today)!!
        assertEquals(listOf(read(full)), PhoneAlarmPage.complete(listOf(first, other)))
    }

    // A read that is not a window of the list names why, by a fixed word, and is never read as a shorter list.
    @Test fun aWindowThatTheReaderDoesNotKnowNamesItsReason() {
        fun reason(xml: String): String? {
            var why: String? = null
            assertNull(PhoneAlarmPage.read(UiDump.parse(xml), today) { why = it })
            return why
        }
        val footer = """<node package="$app" class="android.view.View" bounds="[0,1300][1080,1500]" />"""
        assertNotNull(PhoneAlarmPage.read(UiDump.parse(screen("Tomorrow")), today))
        assertEquals("row without one card: row 2 of 2, 0 cards, android.view.View, bounds shown, ids none", reason(screen("Tomorrow", after = footer)))
        assertEquals("no card", reason(list.replace(placeholder, "")))
    }

    // The RecyclerView keeps a row beyond the window attached without bounds (the A71, 20 December), so the last visible
    // card, cut at the window's edge, is an edge row although a hidden row follows it.
    @Test fun aCutCardBeforeAHiddenRowIsTheWindowsLastVisibleRow() {
        val window = screen("Tomorrow", after = row(card("Tomorrow", time = "15:25", bounds = "[50,2000][850,2270]")) + row(card("Tomorrow", time = "16:25", bounds = "[0,0][0,0]")))
            .replace("""scrollable="false"""", """scrollable="true"""")
        val page = PhoneAlarmPage.read(UiDump.parse(window), today) { error("rejected: $it") }!!
        assertEquals(listOf(LocalTime.of(14, 25), LocalTime.of(15, 25)), page.cards.map { it.time })
        assertEquals(true, page.scrollable)
    }

    // A row whose card scrolled almost out of the window keeps only its empty wrapper at the list's edge (the A71, 20
    // December); anywhere else an empty row is unknown.
    @Test fun anEmptySliverAtTheListsEdgeIsAnEdgeOnlyThere() {
        val sliver = """<node package="$app" class="android.widget.LinearLayout" bounds="[26,976][1054,990]" />"""
        fun before(xml: String): String {
            val wrapper = xml.lastIndexOf("<node", xml.indexOf("bounds=\"[26,976][1054,1302]\""))
            return xml.substring(0, wrapper) + sliver + xml.substring(wrapper)
        }
        val shown = screen("Tomorrow", after = row(card("Tomorrow", time = "15:25", bounds = "[50,1400][850,1700]")))
        val top = PhoneAlarmPage.read(UiDump.parse(before(shown)), today) { error("rejected: $it") }!!
        assertEquals(true, top.cutTop)
        assertEquals(true, top.scrollable)
        assertEquals(2, top.cards.size)
        var why: String? = null
        val middle = screen("Tomorrow", after = sliver.replace("[26,976][1054,990]", "[26,1310][1054,1320]") + row(card("Tomorrow", time = "15:25", bounds = "[50,1400][850,1700]")))
        assertNull(PhoneAlarmPage.read(UiDump.parse(middle), today) { why = it })
        assertEquals("row without one card: row 2 of 3, 0 cards, android.widget.LinearLayout, bounds shown, ids none", why)
    }

    @Test fun aScrollableFirstRowWithEveryFieldVisibleIsStillReadableAtTheTop() {
        val xml = screen("Tomorrow").replace("""scrollable="false"""", """scrollable="true"""")
            .replace("[50,1100][850,1300]", "[50,976][850,1300]")
        assertNotNull(read(xml))
        assertNull(read(xml.replace("alarm_item_time", "hidden")))
    }

    @Test fun theNewYearInTheEditorMustMatchBothTheVisibleAndSpokenDate() {
        val whenDue = LocalDate.of(2032, 1, 5)
        val xml = node("noti_alarm_time", """text="Mon, Jan 5, 2032" content-desc="Monday, January 5, 2032"""") +
            node("menu_done", """enabled="true" clickable="true" content-desc="Save"""")
        fun save(page: String) = PhoneAlarmPage.save(UiDump.parse("<hierarchy>$page</hierarchy>"), whenDue)
        assertNotNull(save(xml))
        assertNull(save(xml.replace("Jan 5", "Jan 6")))
        assertNull(save(xml.replace("January 5", "January 6")))
        assertNull(save(xml.replace("2032", "2031")))
    }

    @Test fun aFutureCardCanIncludeTheYearAndNeverSilentlyWrapsIt() {
        val date = node("alarm_list_alert_date", """text="Mon, Jan 5, 2032" content-desc="Monday, January 5, 2032, """")
        val xml = screen("Monday, January 5, 2032").replace("""<node package="$app" resource-id="$app:id/alarm_onoff_switch"""", date + """<node package="$app" resource-id="$app:id/alarm_onoff_switch"""")
        assertEquals(LocalDate.of(2032, 1, 5), read(xml)?.rings)
        assertNull(read(xml.replace("2032", "2031")))
    }

    @Test fun weeklySelectionRequiresTheExactMarkedDayDots() {
        val expected = PhoneAlarm(LocalTime.NOON, "K123abcdA", setOf(DayOfWeek.MONDAY), on = false)
        val controls = node("alarm_app_bar_title", """text="1 selected"""") + node("action_mode_bar") +
            node("turn_on", """enabled="true" content-desc="Turn on"""") + node("delete", """enabled="true" clickable="true" content-desc="Delete"""")
        val item = node("alarm_list_alarm_name", """text="K123abcdA"""") + node("alarm_item_time", """text="12:00"""") +
            node("alarm_list_alert_day", children = node("dot_monday")) +
            node("alarmListCheckBox", """class="android.widget.CheckBox" checkable="true" checked="true" content-desc="K123abcdA, 12 , Every Monday Off"""")
        val xml = list.replace(placeholder, node("alarm_list_cardView", children = node("alarm_list_item", children = item)))
            .replace("</hierarchy>", "$controls</hierarchy>")
        fun button(page: String) = PhoneAlarmPage.deletion(UiDump.parse(page), expected, today)
        assertNotNull(button(xml))
        assertNull(button(xml.replace("dot_monday", "dot_tuesday")))
        assertNull(button(xml.replace("12:00", "13:00")))
    }

    @Test fun confirmationRequiresTheOnlyCheckedDayAndThePickerDoneControl() {
        fun page(name: String) = UiDump.parse(
            Files.readString(fixtures.resolve("$name.xml"))
                .replace("""<node resource-id="$app:id/sesl_date_picker_day_of_the_week" />""", ""),
        )
        val day = LocalDate.of(2055, 1, 5)
        assertNotNull(PhoneAlarmPage.confirm(page("picker-chosen"), day))
        assertNull(PhoneAlarmPage.confirm(page("picker-next"), day))
        assertNull(PhoneAlarmPage.confirm(page("picker-chosen"), day.plusDays(1)))
    }

    @Test fun theReadAndDeletionChecksDistinguishASpecificFutureDate() {
        val date = node("alarm_list_alert_date", """text="Fri, 14 Feb" content-desc="Friday, 14 February, """")
        val xml = screen("Friday, 14 February").replace("""<node package="$app" resource-id="$app:id/alarm_onoff_switch"""", date + """<node package="$app" resource-id="$app:id/alarm_onoff_switch"""")
        assertEquals(today.plusDays(11), read(xml)?.rings)
    }

    // Review of plan 9C: an owner's card on a later date reads as the same alarm after midnight, when it says "Tomorrow".
    @Test fun aDatedCardIsTheSameAlarmWhenTheReadMovesToTheNextDay() {
        val onTheDay = PhoneAlarmPage.read(UiDump.parse(SamsungListXml.dated("Wednesday, 5 February", "Wed, 5 Feb")), today)!!.cards.single()
        val nextDay = PhoneAlarmPage.read(UiDump.parse(SamsungListXml.dated("Tomorrow, 5 February", "Wed, 5 Feb")), today.plusDays(1))!!.cards.single()
        assertEquals(today.plusDays(2), onTheDay.rings)
        assertEquals(true, onTheDay == nextDay)
        assertEquals(0, PhoneAlarms.compare(listOf(onTheDay), listOf(nextDay), today.atTime(9, 0).atZone(BELGRADE), today.plusDays(1).atTime(9, 0).atZone(BELGRADE)))
    }

    // The review of plan 9C's round 5: the editor is closed only when it is the editor of an interrupted operation, by its
    // label and its time, so that one of two marked alarms is never taken for the other; any other editor, or a picker
    // without its Cancel, is left for a person.
    @Test fun recoveryCancelsOnlyThePickerOrTheInterruptedEditorNotAnotherAlarm() {
        val alarm = PhoneAlarm(LocalTime.of(13, 35), "K123abcdA", rings = today, on = true)
        val picker = node("sesl_datePicker") +
            """<node package="$app" resource-id="android:id/button2" enabled="true" clickable="true" text="Cancel" bounds="[10,10][110,110]"/>"""
        val editor = node("alarm_name", """text="K123abcdA"""") + node("numberpicker_input", """text="13, hour"""") +
            node("numberpicker_input", """text="35, minute"""") + node("menu_cancel", """enabled="true" clickable="true" content-desc="Cancel"""")
        fun exit(content: String, interrupted: List<PhoneAlarm> = listOf(alarm)) =
            PhoneAlarmPage.exit(UiDump.parse("<hierarchy>$content</hierarchy>"), interrupted, editorVerified = false)
        assertEquals(60 to 60, (exit(picker) as EditorExit.Press).button.centre)
        assertEquals(EditorExit.Press(dev.kestrel.eval.device.UiBounds(50, 1100, 850, 1300), true), exit(editor))
        assertEquals(EditorExit.Foreign, exit(editor.replace("K123abcdA", "another")))
        assertEquals(EditorExit.Foreign, exit(editor.replace("13, hour", "14, hour")))
        assertEquals(EditorExit.Foreign, exit(editor, interrupted = listOf(alarm.copy(time = LocalTime.of(14, 35)))))
        assertEquals(EditorExit.Foreign, exit(editor, interrupted = emptyList()))
        assertEquals(EditorExit.Foreign, exit(picker.replace("Cancel", "Done")))
        val list = screen("Tomorrow", name = "K123abcdA").replace(Regex("""<node resource-id="[^"]*" />"""), "")
        assertNull(PhoneAlarmPage.exit(UiDump.parse(list), listOf(alarm), editorVerified = false))
    }

    @Test fun virtualDaysAreNotClickableButHaveUniqueVisibleBoundsInsideTheCalendar() {
        val picker = Files.readString(fixtures.resolve("picker-next.xml"))
            .replace("""<node resource-id="$app:id/sesl_date_picker_day_of_the_week" />""", "")
        assertNotNull(PhoneAlarmPage.pick(UiDump.parse(picker), LocalDate.of(2055, 1, 5)))
    }

    @Test fun thePickerUsesTheRequestedMonthAndFullDateNeverJustADayNumber() {
        val xml = "<hierarchy>" + node("sesl_date_picker_calendar_header_text", """text="February 2031"""") +
            node("sesl_date_picker_calendar_header_next_button", """content-desc="Next month" enabled="true" clickable="true"""") +
            node("sesl_date_picker_calendar", children = node("day", """content-desc="Monday, February 3, 2031" enabled="true" clickable="true"""")) + "</hierarchy>"
        val page = UiDump.parse(xml)
        assertEquals(450 to 1200, PhoneAlarmPage.pick(page, today)?.centre)
        assertEquals(450 to 1200, PhoneAlarmPage.pick(page, today.plusMonths(1))?.centre)
        assertNull(PhoneAlarmPage.pick(page, today.plusDays(1)))
        assertNull(PhoneAlarmPage.pick(UiDump.parse(xml.replace("Monday", "Sunday")), today))
        assertNull(PhoneAlarmPage.pick(UiDump.parse(xml.replace("true", "false")), today))
    }

    @Test fun onlyTheMarkedEditorWithTheExpectedTimeCanOpenTheDatePicker() {
        val alarm = PhoneAlarm(LocalTime.of(13, 35), "K123abcdA", rings = today, on = true)
        val xml = "<hierarchy>" + node("alarm_name", """text="K123abcdA"""") +
            node("numberpicker_input", """text="13, hour"""") + node("numberpicker_input", """text="35, minute"""") +
            node("alarm_datepicker", """enabled="true" clickable="true"""") + "</hierarchy>"
        fun date(text: String) = PhoneAlarmPage.dateButton(UiDump.parse(text), alarm)
        assertEquals(450 to 1200, date(xml)?.centre)
        assertNull(date(xml.replace("13, hour", "17, hour")))
        assertNull(date(xml.replace("K123abcdA", "K123abcdB")))
        assertNull(date(xml.replace("clickable=\"true\"", "clickable=\"false\"")))
    }

    @Test fun theRecordedProbeIsTheOnlyCardWithContentAndTheOnlyDeletionTarget() {
        val day = LocalDate.of(2031, 2, 2)
        fun probe(state: String): UiDump {
            val xml = Files.readString(fixtures.resolve("bootstrap-$state.xml"))
            assertEquals(2, xml.split(placeholder).size)
            assertNull(PhoneAlarmPage.read(UiDump.parse(xml), day))
            val masked = xml.indexOf(placeholder)
            val row = xml.lastIndexOf("<node ", masked)
            val end = xml.indexOf("</node>", masked)
            val probeOnly = xml.removeRange(row, end + "</node>".length)
            // The scrubber reduces the reorder handle to an ID too. Neither placeholder is a real device node.
            return UiDump.parse(probeOnly.replace("""<node resource-id="$app:id/list_reorder_layout" />""", ""))
        }
        val on = PhoneAlarmPage.read(probe("on"), day)!!.cards.single()
        val off = PhoneAlarmPage.read(probe("off"), day)!!.cards.single()
        assertEquals(on.copy(on = false), off)
        assertEquals(day.plusDays(1), on.rings)
        val selected = probe("selected")
        assertNotNull(PhoneAlarmPage.deletion(selected, off, day))
        assertNull(PhoneAlarmPage.deletion(selected, on, day))
    }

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

    @Test fun aNamedOneTimeAlarmUsesItsDateNodeAndSpokenDateWithAnIndependentSwitch() {
        val date = node("alarm_list_alert_date", """text="Tue, 4 Feb" content-desc="Tomorrow, 4 February, """")
        val xml = screen("Tomorrow", time = "13:00").replace("alarm_name", "alarm_list_alarm_name")
            .replace("13:00, Tomorrow, K123abcd, On,", "K123abcd, 13 , Tomorrow, 4 February, on,")
            .replace("""<node package="$app" resource-id="$app:id/alarm_onoff_switch"""", date + """<node package="$app" resource-id="$app:id/alarm_onoff_switch"""")
        assertEquals(PhoneAlarm(LocalTime.of(13, 0), "K123abcd", rings = today.plusDays(1), on = true), read(xml))
        assertNull(read(xml.replace("4 February", "5 February")))
        assertNull(read(xml.replace("Tue, 4 Feb", "Wed, 5 Feb")))
    }

    @Test fun oneUiSelectionMovesTheSummaryToTheCheckBoxButStillRequiresAllVisibleFields() {
        val expected = PhoneAlarm(LocalTime.of(13, 0), "K123abcd", rings = today.plusDays(1), on = true)
        val controls = node("alarm_app_bar_title", """text="1 selected"""") + node("action_mode_bar") +
            node("turn_off", """enabled="true" content-desc="Turn off"""") + node("delete", """enabled="true" clickable="true" content-desc="Delete"""")
        val item = node("alarm_list_alarm_name", """text="K123abcd"""") + node("alarm_item_time", """text="13:00"""") +
            node("alarm_list_alert_date", """text="Tue, 4 Feb" content-desc="Tomorrow, 4 February, """") +
            node("alarmListCheckBox", """class="android.widget.CheckBox" checkable="true" checked="true" content-desc="K123abcd, 13 , Tomorrow, 4 February, """")
        val xml = list.replace(placeholder, node("alarm_list_cardView", children = node("alarm_list_item", children = item)))
            .replace("</hierarchy>", "$controls</hierarchy>")
        fun button(page: String) = PhoneAlarmPage.deletion(UiDump.parse(page), expected, today)
        assertEquals(450 to 1200, button(xml)?.centre)
        assertNull(button(xml.replace("K123abcd", "K123abc1")))
        assertNull(button(xml.replace("13:00", "12:00")))
        assertNull(button(xml.replace("4 February", "5 February")))
        assertNull(button(xml.replace("turn_off", "turn_on")))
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
            val card = xml.substring(start, xml.length - list.substringAfter(placeholder).length).replace("[50,1100][850,1300]", bounds)
            return node("row", children = if (bounds.contains("976") || bounds.contains("2270")) card.replace("alarm_item_time", "hidden") else card)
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
