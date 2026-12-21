package dev.kestrel.agent.loop

import dev.kestrel.agent.loop.clock.ClockAlarm
import dev.kestrel.agent.loop.clock.ClockCard
import dev.kestrel.agent.loop.clock.ClockStep
import dev.kestrel.agent.loop.clock.ClockUnread
import dev.kestrel.agent.loop.clock.ClockWords
import dev.kestrel.agent.loop.clock.FiringPlan
import dev.kestrel.agent.loop.clock.SamsungClock
import dev.kestrel.agent.port.Direction
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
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

internal fun ScreenSnapshot.change(id: String, change: (ScreenElement) -> ScreenElement): ScreenSnapshot {
    val updated = elements.map { if (it.viewId?.endsWith(":id/$id") == true) change(it) else it }
    if (id != "alarm_list_alarm_name") return copy(elements = updated)
    val labels = updated.filter { it.viewId?.endsWith(":id/$id") == true }.iterator()
    val rows = updated.map {
        if (it.viewId?.endsWith(":id/alarm_list_item") != true) return@map it
        it.copy(contentDescription = "${labels.next().text}, ${it.contentDescription?.substringAfter(", ")}")
    }
    return copy(elements = rows)
}

class SamsungClockTest {
    @Test fun liveSnapshotsOmitTheNonActionableListAndRepeatContainers() {
        val actual = UiAutomatorDump.snapshot(samsung("weekly"))
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), cards(actual).single()!!.days)
        assertEquals(today.plusDays(1), cards(UiAutomatorDump.snapshot(samsung("bootstrap-on"))).single()!!.rings)
        assertEquals(
            "alarm_list_cardView",
            pressed(
                SamsungClock.step(
                    UiAutomatorDump.snapshot(samsung("launched-today")).change("alarm_list_alarm_name") { it.copy(text = "Probe") }, move,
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
            .change("alarm_list_item") { it.copy(contentDescription = "8, unknown") }
        assertNull(cards(unknown).single()!!.days)
    }

    @Test fun equalTimesKeepTheirIndividualLabelsInScreenOrder() {
        val rows = cards(samsung("same-time")).map { it!! }
        assertEquals(listOf(eight, eight), rows.map { it.time })
        assertEquals(2, rows.map { it.label }.distinct().size)
    }

    @Test fun aSeparateMeridiemOrAContradictoryTimeMakesTheCardUnreadable() {
        val clock = samsung("bootstrap-on")
        for (time in listOf("8 PM", "8 AM", "20:00", "8:31")) {
            val changed = clock.change("alarm_list_item") {
                it.copy(contentDescription = "${it.contentDescription!!.substringBefore(',')}, $time, Tomorrow, On")
            }
            assertNull(time, cards(changed).single())
        }
        assertNull(cards(clock.change("alarm_item_time") { it.copy(text = "8:00 PM") }).single())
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

    // A long list keeps the next row ready below the window, and a row that scrolled out, or that the expanded app bar
    // hides, above it (the A71, 20 December): the live snapshot leaves them out with their places only. A window reads
    // with them, and a card left out between shown cards makes it unreadable.
    @Test fun aCardLeftOutBeyondTheShownCardsIsHiddenAboveOrBelowAndBetweenThemIsUnreadable() {
        val dump = samsung("list-expanded")
        val roots = dump.elements.indices.filter { ScreenTree.idName(dump.elements[it].viewId) == "alarm_list_cardView" }
        assertTrue(roots.size >= 3)
        fun without(card: Int): ScreenSnapshot {
            val root = roots[card]
            val zero = dev.kestrel.screen.model.IntRect(0, 0, 0, 0)
            return UiAutomatorDump.snapshot(
                dump.copy(elements = dump.elements.mapIndexed { index, element -> if (index == root || root in ScreenTree.ancestors(dump, index)) element.copy(bounds = zero) else element }),
            )
        }
        val shown = SamsungClock.window(UiAutomatorDump.snapshot(dump), today)!!
        assertFalse(shown.hiddenAbove || shown.hiddenBelow)
        val below = SamsungClock.window(without(roots.lastIndex), today)!!
        assertEquals(listOf(false, true), listOf(below.hiddenAbove, below.hiddenBelow))
        assertEquals(shown.cards.size - 1, below.cards.size)
        val above = SamsungClock.window(without(0), today)!!
        assertEquals(listOf(true, false), listOf(above.hiddenAbove, above.hiddenBelow))
        assertNotNull(SamsungClock.alarmList(without(0)))
        assertNull(SamsungClock.window(without(1), today))
        // The move looks for its card in a list that it can move by the same rule as the list's read (A71 dry run 9: after
        // the read ended at the list's bottom, the move stopped before its card instead of sliding back to it).
        val absent = move.copy(label = "Absent")
        assertEquals(ClockStep.Lost(ClockWords.NOT_LISTED), SamsungClock.step(UiAutomatorDump.snapshot(dump), absent))
        for (hidden in listOf(without(0), without(roots.lastIndex))) {
            assertEquals(ClockStep.Scroll(SamsungClock.alarmList(hidden)!!, Direction.DOWN), SamsungClock.step(hidden, absent))
        }
    }

    // A card cut at the window's edge can show only its frame, whose item the snapshot leaves out: the window reads it as
    // an unread card there, and a frame without its item between other cards makes the window unreadable.
    @Test fun aFrameWithoutItsItemIsAnUnreadCardOnlyAtTheWindowsEdge() {
        val dump = samsung("list-expanded")
        val roots = dump.elements.indices.filter { ScreenTree.idName(dump.elements[it].viewId) == "alarm_list_cardView" }
        val list = dump.elements.single { ScreenTree.idName(it.viewId) == "alarm_list" }.bounds
        fun frameOnly(card: Int, frame: dev.kestrel.screen.model.IntRect): ScreenSnapshot {
            val root = roots[card]
            val zero = dev.kestrel.screen.model.IntRect(0, 0, 0, 0)
            return UiAutomatorDump.snapshot(
                dump.copy(
                    elements = dump.elements.mapIndexed { index, element ->
                        when {
                            index == root -> element.copy(bounds = frame)
                            root in ScreenTree.ancestors(dump, index) -> element.copy(bounds = zero)
                            else -> element
                        }
                    },
                ),
            )
        }
        val last = dump.elements[roots.last()].bounds
        val edge = SamsungClock.window(frameOnly(roots.lastIndex, last.copy(top = list.bottom - 6, bottom = list.bottom)), today)!!
        assertNull(edge.cards.last().card)
        assertEquals(roots.size, edge.cards.size)
        assertFalse(edge.hiddenAbove || edge.hiddenBelow)
        val middle = dump.elements[roots[1]].bounds
        assertNull(SamsungClock.window(frameOnly(1, middle.copy(bottom = middle.top + 6)), today))
    }

    // A slide leaves the card above the window's first shown one as a sliver that the screen leaves out (the A71, 20
    // December): the window is placed by the cards that both windows show, and the left-out card is the one read before.
    @Test fun aCardLeftOutAsASliverAboveTheWindowDoesNotStopItsPlace() {
        val base = card("bootstrap-on")
        val (a, b, c) = listOf(7, 8, 9).map { base.copy(time = LocalTime.of(it, 0)) }
        val first = ClockWindow(listOf(ShownCard(a, 10, 140), ShownCard(b, 150, 280), ShownCard(null, 290, 300)), 0, 300)
        val second = ClockWindow(listOf(ShownCard(b, 15, 145), ShownCard(c, 155, 285)), 0, 300, hiddenAbove = true)
        val reading = ClockListReading(slides = true)
        assertTrue(reading.add(first, null))
        assertTrue(reading.add(second, Direction.DOWN))
        assertEquals(listOf(a, b, c), (reading.finish(true, true) as ListRead.Complete).cards)
        // A scroll of up to a whole window could also have taken the cut card for the second one, with the first left out.
        val scrolled = ClockListReading()
        assertTrue(scrolled.add(first, null))
        assertFalse(scrolled.add(second, Direction.DOWN))
        // Without the left-out card above, a read card that the window would show and does not still stops it.
        val strict = ClockListReading()
        assertTrue(strict.add(ClockWindow(listOf(ShownCard(a, 10, 140), ShownCard(b, 150, 280), ShownCard(null, 290, 300)), 0, 300), null))
        assertFalse(strict.add(ClockWindow(listOf(ShownCard(b, 15, 145), ShownCard(c, 155, 285)), 0, 300), Direction.DOWN))
    }

    // Each reason why a window gets no place has its own word, which a failed step's path names (A71 dry run 10).
    @Test fun eachReasonWhyAWindowHasNoPlaceHasItsOwnWord() {
        val base = card("bootstrap-on")
        val (a, b, c, d) = listOf(7, 8, 9, 10).map { base.copy(time = LocalTime.of(it, 0)) }
        val (e, f) = listOf(11, 12).map { base.copy(time = LocalTime.of(it, 0)) }
        val four = ClockWindow(listOf(ShownCard(a, 10, 140), ShownCard(b, 150, 280), ShownCard(c, 290, 420), ShownCard(d, 430, 560)), 0, 600)
        fun problem(first: ClockWindow, second: ClockWindow): ClockUnread? {
            val reading = ClockListReading(slides = true)
            assertTrue(reading.add(first, null))
            assertFalse(reading.add(second, Direction.DOWN))
            return reading.problem
        }
        // No card of the first window shows in the second, so the slide's distance cannot be read.
        assertEquals(ClockUnread.UNANCHORED, problem(four, ClockWindow(listOf(ShownCard(e, 10, 140), ShownCard(f, 150, 280)), 0, 600)))
        // The only shared card moved farther than a slide moves it.
        assertEquals(ClockUnread.TOO_FAR, problem(four, ClockWindow(listOf(ShownCard(d, 20, 150), ShownCard(e, 160, 290)), 0, 600)))
        // The shared card's distance shows another card where the first window had d.
        assertEquals(ClockUnread.UNPLACED, problem(four, ClockWindow(listOf(ShownCard(c, 150, 280), ShownCard(e, 290, 420)), 0, 600)))
        // Alike cards one and two places down both fit.
        val alike = ClockWindow(listOf(ShownCard(a, 10, 70), ShownCard(a, 80, 140), ShownCard(a, 150, 210), ShownCard(a, 220, 280)), 0, 300)
        assertEquals(ClockUnread.AMBIGUOUS, problem(alike, ClockWindow(listOf(ShownCard(a, 10, 70), ShownCard(a, 80, 140)), 0, 300, hiddenBelow = true)))
        // A row that the screen hid and no window showed.
        val unseen = ClockListReading(slides = true)
        assertTrue(unseen.add(ClockWindow(listOf(ShownCard(a, 10, 140, "a")), 0, 300, hidden = listOf("x")), null))
        assertEquals(ClockUnread.UNSEEN, (unseen.finish(true, true) as ListRead.Incomplete).reason)
    }

    // A71 dry run 14's trace: sliding up to the list's top, One UI expands its app bar, so the window that the slide shows
    // is shorter (976 to 2361) than the one that it slid (301 to 2361); the cards moved by 804 pixels, half the slid
    // window's height less the touch's slop, more than half of the shorter window's.
    @Test
    fun aSlideIsBoundedByTheHeightOfTheWindowThatItSlid() {
        val base = card("bootstrap-on")
        val (c10, c11, c12, c13) = listOf(10, 11, 12, 13).map { base.copy(time = LocalTime.of(it, 0)) }
        val (c14, c15, c16) = listOf(14, 15, 16).map { base.copy(time = LocalTime.of(it, 0)) }
        val slid = ClockWindow(
            listOf(
                ShownCard(c13, 301, 466), ShownCard(c14, 498, 792), ShownCard(c15, 824, 1118), ShownCard(c16, 1150, 1444),
                ShownCard(c10, 1476, 1770), ShownCard(c11, 1802, 2096), ShownCard(c12, 2128, 2361),
            ),
            301, 2361,
        )
        val top = ClockWindow(
            listOf(ShownCard(c13, 976, 1270), ShownCard(c14, 1302, 1596), ShownCard(c15, 1628, 1922), ShownCard(c16, 1954, 2248), ShownCard(null, 2280, 2361)),
            976, 2361,
        )
        val reading = ClockListReading(slides = true)
        assertTrue(reading.add(slid, null))
        assertTrue(reading.trace(), reading.add(top, Direction.UP))
        assertEquals(listOf(c13, c14, c15, c16, c10, c11, c12), (reading.finish(true, true) as ListRead.Complete).cards)
    }

    // An evaluation's evidence of a failed read (plan 9C, Task 16): each window's edges, flags and cards by their places and
    // by numbers that the reading gives them, never a card's time or label, and the problem's word.
    @Test
    fun aReadingTracesItsWindowsByGeometryAndCardNumbersOnly() {
        val base = card("bootstrap-on")
        val (a, b, c) = listOf(7, 8, 9).map { base.copy(time = LocalTime.of(it, 0)) }
        val reading = ClockListReading(slides = true)
        assertTrue(reading.add(ClockWindow(listOf(ShownCard(a, 10, 140), ShownCard(b, 150, 280), ShownCard(null, 290, 300)), 0, 300, listOf("x"), hiddenBelow = true), null))
        assertFalse(reading.add(ClockWindow(listOf(ShownCard(c, 15, 145), ShownCard(b, 155, 285)), 0, 300, hiddenAbove = true), Direction.DOWN))
        assertEquals("start;0,300;vh1;10-140:1,150-280:2,290-300:?|down;0,300;^;15-145:3,155-285:2!unplaced", reading.trace())
        assertFalse(reading.trace().contains("07") || reading.trace().contains("8:00"))
    }

    // Only the windows at the list's ends must show every card beyond their shown ones; between them the next window does.
    @Test fun aHiddenCardAtTheListsEndMakesTheReadIncomplete() {
        val base = card("bootstrap-on")
        val (a, b, c) = listOf(7, 8, 9).map { base.copy(time = LocalTime.of(it, 0)) }
        val bottomHidden = ClockListReading()
        // The second card is cut at the first window's bottom, and the next row is hidden below it.
        assertTrue(bottomHidden.add(ClockWindow(listOf(ShownCard(a, 10, 150), ShownCard(null, 160, 300)), 0, 300, hiddenBelow = true), null))
        assertTrue(bottomHidden.finish(true, true) is ListRead.Incomplete)
        assertTrue(bottomHidden.add(ClockWindow(listOf(ShownCard(b, 10, 150), ShownCard(c, 160, 300)), 0, 300), Direction.DOWN))
        assertEquals(listOf(a, b, c), (bottomHidden.finish(true, true) as ListRead.Complete).cards)
        val topHidden = ClockListReading()
        assertTrue(topHidden.add(ClockWindow(listOf(ShownCard(a, 10, 110)), 0, 350, hiddenAbove = true), null))
        assertTrue(topHidden.finish(true, true) is ListRead.Incomplete)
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
