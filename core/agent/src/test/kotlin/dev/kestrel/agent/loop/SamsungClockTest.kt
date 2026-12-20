package dev.kestrel.agent.loop

import dev.kestrel.agent.loop.clock.ClockAlarm
import dev.kestrel.agent.loop.clock.ClockCard
import dev.kestrel.agent.loop.clock.ClockStep
import dev.kestrel.agent.loop.clock.FiringPlan
import dev.kestrel.agent.loop.clock.SamsungClock
import dev.kestrel.agent.port.Direction
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.UiAutomatorDump
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

internal fun samsung(name: String): ScreenSnapshot = UiAutomatorDump.read("/dev/kestrel/agent/clock/samsung/$name.xml", omitRedacted = true)

internal fun ScreenSnapshot.change(id: String, change: (ScreenElement) -> ScreenElement) =
    copy(elements = elements.map { if (it.viewId?.endsWith(":id/$id") == true) change(it) else it })

internal fun ScreenSnapshot.visibleControls(): ScreenSnapshot {
    val kept = mutableListOf<ScreenElement>()
    val parent = mutableMapOf<Int, Int?>()
    for ((index, node) in elements.withIndex()) {
        val nearest = node.parent?.let(parent::get)
        if (!node.bounds.isEmpty && (node.clickable || node.checkable || node.longClickable || node.scrollable || node.label != null)) {
            parent[index] = kept.size
            kept += node.copy(parent = nearest)
        } else {
            parent[index] = nearest
        }
    }
    return copy(elements = kept)
}

class SamsungClockTest {
    @Test fun liveSnapshotsOmitTheNonActionableListAndRepeatContainers() {
        val actual = samsung("weekly").visibleControls()
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), cards(actual).single()!!.days)
        assertEquals(today.plusDays(1), cards(samsung("bootstrap-on").visibleControls()).single()!!.rings)
        assertEquals(
            "alarm_list_cardView",
            pressed(
                SamsungClock.step(
                    samsung("launched-today").visibleControls().change("alarm_list_alarm_name") { it.copy(text = "Probe") }, move,
                ),
            ),
        )
    }

    @Test fun theEditorNamesTomorrowBeforeTheWeekdayAndDate() {
        val screen = samsung("editor").change("alarm_name") { it.copy(text = "Probe") }
            .change("noti_alarm_time") { it.copy(text = "Tomorrow Sun, Dec 20", contentDescription = "Tomorrow Sunday, December 20") }
        assertEquals("menu_done", pressed(SamsungClock.step(screen, move.copy(date = move.today.plusDays(1)))))
        val punctuated = screen.change("noti_alarm_time") { it.copy(text = "Tomorrow·Sun, Dec 20", contentDescription = "Tomorrow·Sunday, December 20") }
        assertEquals("menu_done", pressed(SamsungClock.step(punctuated, move.copy(date = move.today.plusDays(1)))))
    }
    private val move by lazy {
        val first = LocalDate.of(2054, 12, 19)
        ClockAlarm(eight, "Probe", LocalDate.of(2055, 1, 5), first, first)
    }

    private fun step(name: String, alarm: ClockAlarm = move): ClockStep = SamsungClock.step(
        samsung(name).change("alarm_list_alarm_name") { it.copy(text = "Probe") }.change("alarm_name") { it.copy(text = "Probe") },
        alarm,
    )

    private fun pressed(step: ClockStep) = (step as ClockStep.Press).element.viewId?.substringAfter(":id/")

    @Test fun theMovePressesTheVerifiedCardAndDateControl() {
        assertEquals("alarm_list_cardView", pressed(step("launched-today")))
        assertEquals("alarm_datepicker", pressed(step("editor")))
    }

    @Test fun thePickerTurnsIntoTheNextYear() {
        assertEquals("sesl_date_picker_calendar_header_next_button", pressed(step("picker")))
        assertEquals("sesl_date_picker_calendar_header_prev_button", pressed(step("picker-next", move.copy(date = move.today))))
    }

    @Test fun aVirtualDayIsChosenByFullDateAndDoneOnlyAfterItsCheckAppears() {
        assertEquals("Tuesday, January 5, 2055", (step("picker-next") as ClockStep.Press).element.contentDescription)
        assertEquals("button1", pressed(step("picker-chosen")))
    }

    @Test fun aDisabledDateCannotBePressed() {
        val picker = samsung("picker-next")
        val disabled = picker.copy(
            elements = picker.elements.map {
                if (it.contentDescription == "Tuesday, January 5, 2055") it.copy(enabled = false) else it
            },
        )
        assertEquals(ClockStep.Lost("the calendar does not offer that day"), SamsungClock.step(disabled, move))
    }

    @Test fun saveRequiresTheEditorToShowTheRequestedDate() {
        assertEquals("menu_done", pressed(step("dated-editor")))
        assertTrue((step("dated-editor") as ClockStep.Press).saves)
        assertEquals("alarm_datepicker", pressed(step("dated-editor", move.copy(date = move.date.plusDays(1)))))
    }

    @Test fun anotherLabelOrTimeInTheEditorStopsTheMove() {
        for (other in listOf(move.copy(label = "another"), move.copy(time = LocalTime.NOON))) {
            assertEquals(ClockStep.Lost("the editor shows another alarm"), step("editor", other))
        }
    }

    @Test fun anExistingCardAndAnAmbiguousCardAreNeverPressed() {
        val existing = ClockCard(eight, "Probe", emptySet(), true, move.next)
        assertEquals(ClockStep.Lost("the alarm was already in the list"), step("launched-today", move.copy(existed = listOf(existing))))
        assertEquals(ClockStep.Lost("two alarms in the clock's list look alike"), step("same-time", move.copy(next = move.today.plusDays(1))))
    }

    @Test fun onlyTheExpectedDatedCardIndicatesSuccess() {
        assertEquals(ClockStep.Moved, step("dated"))
        assertTrue(step("dated", move.copy(label = "Other")) is ClockStep.Lost)
    }

    @Test fun leavingAChangedEditorUsesDiscardNotSaveOrCancel() {
        val discard = samsung("discard")
        assertEquals("button2", pressed(SamsungClock.leave(discard)!!))
        assertNull(SamsungClock.leave(discard.change("button2") { it.copy(text = "Save") }))
    }
    private fun taken(card: ClockCard, label: String? = card.label, days: Set<DayOfWeek> = emptySet(), next: LocalDate = today) =
        SamsungClock.takes(listOf(card), FiringPlan(eight, label, days, next, null)).isNotEmpty()

    @Test fun sameLabelTakesADisabledCardButAnotherLabelDoesNot() {
        val off = card("bootstrap-off")
        assertTrue(taken(off))
        assertFalse(taken(off, "Different"))
    }

    @Test fun aOneTimeIntentDoesNotTakeAWeeklyCard() {
        assertFalse(taken(card("weekly")))
    }

    @Test fun weeklyTakesOnlyItsOwnRecurrenceOrAnUnreadableOne() {
        val weekly = card("weekly")
        assertTrue(taken(weekly, days = weekly.days!!))
        assertFalse(taken(weekly, days = setOf(DayOfWeek.SUNDAY)))
        assertTrue(taken(weekly.copy(days = null), days = setOf(DayOfWeek.SUNDAY)))
    }

    @Test fun aSpecificDateMatchesOnlyTheFiringPlansNextDate() {
        val dated = card("dated")
        assertFalse(taken(dated))
        assertTrue(taken(dated, next = dated.rings!!))
        assertTrue(taken(dated.copy(rings = null)))
    }

    @Test fun anUnlabelledIntentConservativelyTakesUnlabelledDatedCards() {
        assertTrue(taken(card("dated").copy(label = null)))
        assertFalse(taken(card("dated"), label = null))
    }

    @Test fun labelsThatDifferOnlyAfterTwentyCharactersAreDistinct() {
        val long = card("long25")
        assertTrue(taken(long))
        assertFalse(taken(long, long.label!!.take(20) + "other"))
    }

    @Test fun aMissingCardContainerIsNotEvidenceOfAnEmptyList() {
        val damaged = samsung("bootstrap-on").change("alarm_list_cardView") { it.copy(viewId = null) }
        assertNull(SamsungClock.window(damaged, today))
    }

    @Test fun aCutTopMustBeFilledByTheSameAlarmInThePreviousWindow() {
        val full = samsung("same-time")
        val shown = SamsungClock.window(full, today)!!
        val last = shown.cards.last()
        val reading = ClockListReading()
        assertTrue(reading.add(ClockWindow(listOf(ShownCard(null, 0, 100)), 0, 350), null))
        assertTrue(reading.finish(true, true) is ListRead.Incomplete)
        assertTrue(reading.add(ClockWindow(listOf(ShownCard(last.card, 10, 210)), 0, 350), Direction.UP))
        assertEquals(listOf(last.card), (reading.finish(true, true) as ListRead.Complete).cards)
    }
    private val today = LocalDate.of(2031, 2, 2)
    private val eight = LocalTime.of(8, 0)
    private fun cards(screen: ScreenSnapshot) = SamsungClock.window(screen, today)!!.cards.map { it.card }
    private fun card(name: String): ClockCard = cards(samsung(name)).single()!!

    @Test fun scrubbedFixturesContainTheMarkedCardButNoOpaqueOwnerData() {
        val screen = samsung("bootstrap-on")
        assertEquals(1, screen.elements.count { it.viewId?.endsWith(":id/alarm_list_cardView") == true })
    }

    @Test fun onceTomorrowHasItsFullLabelAndSwitch() {
        val on = card("bootstrap-on")
        assertEquals(eight, on.time)
        assertEquals(today.plusDays(1), on.rings)
        assertTrue(on.on)
        assertEquals(9, on.label?.length)
        assertEquals(on.copy(on = false), card("bootstrap-off"))
        assertFalse(on.specificDate)
    }

    @Test fun todayAndTheExplicitYearHaveDifferentDateSemantics() {
        assertEquals(today, card("launched-today").rings)
        assertEquals(LocalDate.of(2055, 1, 5), card("dated").rings)
        assertTrue(card("dated").specificDate)
    }

    @Test fun weeklyUsesTheMarkedDotsAndUnknownDaysAreNotOneTime() {
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), card("weekly").days)
        val unknown = samsung("weekly").change("dot_monday") { it.copy(viewId = "unknown") }
            .change("alarm_list_item") { it.copy(contentDescription = "unknown") }
        assertNull(cards(unknown).single()!!.days)
    }

    @Test fun equalTimesKeepTheirIndividualLabelsInScreenOrder() {
        val rows = cards(samsung("same-time")).map { it!! }
        assertEquals(listOf(eight, eight), rows.map { it.time })
        assertEquals(2, rows.map { it.label }.distinct().size)
    }

    @Test fun bothClockFormatsAndAnUnreadSwitchAreHandled() {
        val clock = samsung("bootstrap-on")
        val twelve = clock.change("alarm_item_time") { it.copy(text = "8:00 PM") }
        assertEquals(LocalTime.of(20, 0), cards(twelve).single()!!.time)
        assertNull(cards(clock.change("alarm_onoff_switch") { it.copy(checkable = false) }).single())
    }

    @Test fun hiddenRowsRequireAnotherWindowAndBothEnds() {
        val first = samsung("list-clipped")
        val reading = ClockListReading()
        assertNotNull(SamsungClock.alarmList(first))
        assertTrue(reading.add(SamsungClock.window(first, today)!!, null))
        assertTrue(reading.finish(true, true) is ListRead.Incomplete)
        assertTrue(reading.add(SamsungClock.window(samsung("list-expanded"), today)!!, Direction.DOWN))
        assertTrue(reading.finish(false, true) is ListRead.Incomplete)
        assertEquals(4, (reading.finish(true, true) as ListRead.Complete).cards.size)
    }

    @Test fun onlyTheAlarmListIsReadable() {
        assertNotNull(SamsungClock.window(samsung("weekly"), today))
        for (name in listOf("bootstrap-selected", "editor", "picker", "discard", "launcher")) {
            assertNull(SamsungClock.window(samsung(name), today))
        }
    }

    @Test fun theDeviceKeptTheWholeLongProbeLabel() {
        val label = card("long25").label!!
        assertEquals(25, label.length)
        assertEquals(label, SamsungClock.storedLabel(label))
    }
}
