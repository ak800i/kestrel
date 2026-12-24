package dev.kestrel.agent.loop.clock

import dev.kestrel.agent.loop.ClockWindow
import dev.kestrel.agent.loop.ShownCard
import dev.kestrel.agent.loop.clock.ClockText.words
import dev.kestrel.agent.port.ClockControl
import dev.kestrel.agent.port.Direction
import dev.kestrel.screen.model.ClippedNode
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

internal object SamsungClock : ClockApp {
    override val packageName = "com.sec.android.app.clockpackage"
    override val order = ListOrder.AS_ARRANGED
    override val maxAlarms = 50

    // Ten list windows each way, twelve months, eight presses and room for transitions.
    override val maxSteps = 50

    override val verifyIntent = true

    // Its RecyclerView's accessibility scroll moves its whole height, more than the part below the app bar that shows.
    override val slidesList = true
    override fun storedLabel(label: String?) = label?.let(::words)?.takeIf(String::isNotEmpty)
    override fun takes(cards: Collection<ClockCard>, plan: FiringPlan): List<ClockCard> = cards.filter { card ->
        when {
            card.time != plan.time || card.label != plan.label -> false
            card.days == null -> true
            card.days != plan.days -> false
            plan.days.isNotEmpty() || plan.label == null -> true
            else -> !card.specificDate || card.rings == null || card.rings == plan.next
        }
    }
    override fun step(screen: ScreenSnapshot, alarm: ClockAlarm): ClockStep {
        val page = page(screen) ?: return ClockStep.Lost(ClockWords.NOT_LISTED)
        return page.calendar(alarm.date) ?: page.editor(alarm) ?: page.find(alarm)
    }

    override fun leave(screen: ScreenSnapshot): ClockStep.Press? {
        val page = page(screen) ?: return null
        if (page.one("button1")?.text != "Save" || page.one("button3")?.text != "Cancel") return null
        val discard = page.one("button2")?.takeIf { it.text == "Discard" && it.enabled && it.clickable } ?: return null
        return ClockStep.Press(discard, "Discard", control = ClockControl.DISCARD)
    }

    override fun window(screen: ScreenSnapshot, today: LocalDate): ClockWindow? {
        val page = page(screen) ?: return null
        if (!page.isList) return null
        val hidden = page.hidden() ?: return null
        val edges = page.list?.bounds ?: ScreenTree.frontWindow(screen)?.bounds ?: return null
        if (page.rows.isEmpty() && page.elements.none { words(it.text) in setOf("No alarms", "No alarms set") }) return null
        if (page.elements.count { it.id() == "alarm_list_item" } != page.rows.count { it.item != null }) return null
        val rowsHidden = mutableListOf<String>()
        val cards = mutableListOf<ShownCard>()
        for ((index, row) in page.rows.withIndex()) {
            val summary = row.item?.contentDescription
            val box = row.root.bounds
            when {
                // The expanded app bar can hide a whole row, even on a non-scrollable RecyclerView.
                box.isEmpty -> rowsHidden += summary?.takeIf(String::isNotBlank) ?: return null
                // A card cut at the window's edge can show only its frame, whose item the snapshot left out: an unread card
                // there, which the next window shows; anywhere else the window is unreadable.
                row.item == null -> {
                    val edge = (index == 0 && box.top <= edges.top) || (index == page.rows.lastIndex && box.bottom >= edges.bottom)
                    if (!edge) return null
                    cards += ShownCard(null, box.top, box.bottom)
                }
                else -> cards += ShownCard(row.card(today), box.top, box.bottom, summary)
            }
        }
        return ClockWindow(cards, edges.top, edges.bottom, rowsHidden, hiddenAbove = hidden.above, hiddenBelow = hidden.below)
    }

    override fun alarmList(screen: ScreenSnapshot): ScreenElement? = page(screen)?.movable

    private fun page(screen: ScreenSnapshot): Page? {
        val window = ScreenTree.frontWindow(screen)?.takeIf { it.packageName == packageName } ?: return null
        return Page(
            screen,
            screen.elements.indices.filter {
                screen.elements[it].windowId == window.id && screen.elements[it].packageName == packageName
            },
            window.clipped,
        )
    }

    /** Whether the snapshot left out a card above the window's first shown card, or below its last one. */
    private class Hidden(val above: Boolean, val below: Boolean)

    private fun ScreenElement.id() = ScreenTree.idName(viewId)

    private class Page(screen: ScreenSnapshot, indices: List<Int>, private val clipped: List<ClippedNode>) {
        val elements = indices.map(screen.elements::get)

        /**
         * Where the snapshot left out a whole card ([ClippedNode]): before the first shown card, as a row that the expanded
         * app bar hides or that scrolled out above, or after the last one, as the next row that the list keeps ready below;
         * null for a card left out between shown cards, or for any card left out of a window that shows none. A card whose
         * frame shows keeps its own row (see [window]).
         */
        fun hidden(): Hidden? {
            val cards = clipped.filter { it.viewId == "$packageName:id/alarm_list_cardView" }
            if (cards.isEmpty()) return Hidden(above = false, below = false)
            val first = rows.firstOrNull()?.index ?: return null
            val last = rows.last().lastIndex
            if (cards.any { it.position in (first + 1)..last }) return null
            return Hidden(above = cards.any { it.position <= first }, below = cards.any { it.position > last })
        }
        fun one(id: String) = elements.singleOrNull { it.id() == id }
        val isList = one("menu_alarm_add") != null && one("action_mode_bar") == null
        val list = one("alarm_list")?.takeIf { isList }

        /**
         * The list when moving it shows more cards: its RecyclerView says that it scrolls, or a row or a card is not shown
         * ([hidden]); One UI's list says that it does not scroll even with cards beyond the window. The list's read and the
         * move's search for the alarm's card both move it by this one rule.
         */
        val movable: ScreenElement? by lazy {
            val hidden = hidden()
            list?.takeIf { it.scrollable || rows.any { row -> row.root.bounds.isEmpty } || hidden?.above == true || hidden?.below == true }
        }
        fun find(alarm: ClockAlarm): ClockStep {
            if (!isList) return ClockStep.Lost(ClockWords.NOT_LISTED)
            val matches = rows.mapNotNull { row ->
                val card = row.card(alarm.today) ?: return@mapNotNull null
                if (card.repeats || !card.on || card.time != alarm.time || card.label != alarm.label) return@mapNotNull null
                row to card
            }
            val candidates = matches.filter { it.second.rings == alarm.next }
            if (candidates.size > 1) return ClockStep.Lost(ClockWords.ALIKE)
            val (row, card) = candidates.singleOrNull() ?: return when {
                matches.any { it.second.rings == alarm.date && it.second !in alarm.existed } -> ClockStep.Moved
                else -> movable?.let { ClockStep.Scroll(it, Direction.DOWN) } ?: ClockStep.Lost(ClockWords.NOT_LISTED)
            }
            if (card in alarm.existed) return ClockStep.Lost("the alarm was already in the list")
            return press(row.root, "the alarm's card", ClockControl.CARD)
        }

        private fun press(element: ScreenElement?, what: String, control: ClockControl): ClockStep =
            if (element == null || !element.enabled || !element.clickable || element.bounds.isEmpty) {
                ClockStep.Lost("the clock does not offer $what")
            } else {
                ClockStep.Press(element, what, saves = control == ClockControl.SAVE, control = control)
            }

        fun editor(alarm: ClockAlarm): ClockStep? {
            val save = one("menu_done") ?: return null
            val parts = elements.filter { it.id() == "numberpicker_input" }.map { words(it.text).substringBefore(',').toIntOrNull() }
            val name = one("alarm_name") ?: return ClockStep.Lost("the editor shows another alarm")
            if (parts != listOf(alarm.time.hour, alarm.time.minute) || storedLabel(name.text) != alarm.label) {
                return ClockStep.Lost("the editor shows another alarm")
            }
            val line = one("noti_alarm_time") ?: return ClockStep.Lost("the alarm date is missing")
            return if (ring(line, alarm.today) == alarm.date) {
                press(save, "Save", ClockControl.SAVE)
            } else {
                press(one("alarm_datepicker"), "the date control", ClockControl.EDIT_DATE)
            }
        }

        fun calendar(target: LocalDate): ClockStep? {
            val header = one("sesl_date_picker_calendar_header_text") ?: return null
            val month = runCatching {
                YearMonth.parse(words(header.text).lowercase().replaceFirstChar(Char::uppercase), MONTH)
            }.getOrNull() ?: return ClockStep.Lost(NO_DAY)
            val wanted = YearMonth.from(target)
            if (month < wanted) return press(one("sesl_date_picker_calendar_header_next_button"), "the next month", ClockControl.MONTH)
            if (month > wanted) return press(one("sesl_date_picker_calendar_header_prev_button"), "the previous month", ClockControl.MONTH)
            val grid = one("sesl_date_picker_calendar")?.bounds ?: return ClockStep.Lost(NO_DAY)
            val day = elements.singleOrNull { element ->
                val bounds = element.bounds
                element.enabled && element.className == "android.view.View" && !bounds.isEmpty &&
                    bounds.intersect(grid) == bounds && withYear.any { words(element.contentDescription) == it.format(target) }
            } ?: return ClockStep.Lost(NO_DAY)
            // One UI's unselected virtual cells expose bounds but no click action.
            if (!day.checked) return ClockStep.Press(day, "the date", exactCell = !day.clickable, control = ClockControl.DAY)
            return press(one("button1")?.takeIf { it.text == "Done" }, "Done", ClockControl.CONFIRM)
        }
        val rows by lazy {
            val byRoot = indices.filter { screen.elements[it].id() == "alarm_list_cardView" }
                .associateWith { mutableListOf<ScreenElement>() }
            val lastOf = byRoot.keys.associateWith { it }.toMutableMap()
            for (index in indices) {
                val root = ScreenTree.ancestors(screen, index).firstOrNull(byRoot::containsKey) ?: continue
                byRoot.getValue(root) += screen.elements[index]
                lastOf[root] = maxOf(lastOf.getValue(root), index)
            }
            byRoot.map { (index, children) -> Row(screen.elements[index], children, index, maxOf(index, lastOf.getValue(index))) }
        }
    }

    /** A card's [root], its elements, its root's [index] in the snapshot and the [lastIndex] of its elements. */
    private class Row(val root: ScreenElement, private val children: List<ScreenElement>, val index: Int, val lastIndex: Int) {
        fun one(id: String) = children.singleOrNull { it.id() == id }
        val item = one("alarm_list_item")

        fun card(today: LocalDate): ClockCard? {
            val digits = words(one("alarm_item_time")?.text)
            if (!DIGITS.matches(digits)) return null
            val time = ClockText.time(digits) ?: return null
            val switch = one("alarm_onoff_switch")?.takeIf { it.checkable } ?: return null
            val label = one("alarm_list_alarm_name")?.let { words(it.text).takeIf(String::isNotEmpty) ?: return null }
            val summary = words(item?.contentDescription).removePrefix("${label.orEmpty()}, ")
            if (MERIDIEM.containsMatchIn(summary)) return null
            val spokenTime = (SPOKEN_TIME.find(summary) ?: SUMMARY_TIME.find(summary))?.groupValues ?: return null
            if (spokenTime[1].toInt() != time.hour || spokenTime[2].ifEmpty { "0" }.toInt() != time.minute) return null
            val date = one("alarm_list_alert_date")
            if (date != null) {
                val day = ring(date, today) ?: return null
                return ClockCard(time, label, emptySet(), switch.checked, day, day > today.plusDays(1))
            }
            if (one("alarm_alert_repeat_days") == null && children.none { it.id()?.startsWith("letter_") == true }) return null
            val dots = DayOfWeek.entries.filter { one("dot_${it.name.lowercase()}") != null }.toSet()
            val spoken = when {
                ", Every day," in summary -> DayOfWeek.entries.toSet()
                ", Weekdays," in summary -> DayOfWeek.entries.take(5).toSet()
                ", Weekends," in summary -> DayOfWeek.entries.takeLast(2).toSet()
                else -> DayOfWeek.entries.filter { ", Every ${it.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}," in summary }.toSet()
            }
            return ClockCard(time, label, spoken.takeIf { it.isNotEmpty() && (dots.isEmpty() || it == dots) }, switch.checked)
        }
    }

    private const val NO_DAY = "the calendar does not offer that day"
    private val DIGITS = Regex("""\d{1,2}:\d{2}""")
    private val MERIDIEM = Regex("""\b[ap]\.?\s*m\b""", RegexOption.IGNORE_CASE)
    private val SUMMARY_TIME = Regex("""^(\d{1,2})(?:\s*[.:,]?\s*(\d{2}))?\s*,""")
    private val SPOKEN_TIME = Regex("""^(\d{1,2})\s*(?:hours?|h),?\s*(\d{1,2})\s*(?:minutes?|min|m),""")
    private val MONTH = DateTimeFormatter.ofPattern("MMMM uuuu", Locale.ENGLISH)
    private val dates = listOf("EEE, MMM d", "EEE, d MMM", "EEEE, MMMM d", "EEEE, d MMMM")
        .map { DateTimeFormatter.ofPattern(it, Locale.ENGLISH) }
    private val withYear = listOf("EEE, MMM d, uuuu", "EEE, d MMM, uuuu", "EEEE, MMMM d, uuuu", "EEEE, d MMMM, uuuu")
        .map { DateTimeFormatter.ofPattern(it, Locale.ENGLISH) }

    private fun ring(element: ScreenElement, today: LocalDate): LocalDate? {
        val spoken = words(element.contentDescription).trimEnd(',')
        val relative = when (spoken.takeWhile(Char::isLetter)) {
            "Today" -> today
            "Tomorrow" -> today.plusDays(1)
            else -> null
        }
        if (relative != null) return relative
        for (text in listOf(words(element.text), spoken)) {
            withYear.firstNotNullOfOrNull { ClockText.parse(text, it) }?.let { return it }
            val date = dates.firstNotNullOfOrNull { ClockText.monthDay(text, it) } ?: continue
            return (today.year..today.year + 1).filter(date::isValidYear).map(date::atYear).firstOrNull { it >= today }
        }
        return null
    }
}
