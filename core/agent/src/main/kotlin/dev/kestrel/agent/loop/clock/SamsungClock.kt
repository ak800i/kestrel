package dev.kestrel.agent.loop.clock

import dev.kestrel.agent.loop.ClockWindow
import dev.kestrel.agent.loop.ShownCard
import dev.kestrel.agent.loop.clock.ClockText.words
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import java.time.DayOfWeek
import java.time.LocalDate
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
    override fun step(screen: ScreenSnapshot, alarm: ClockAlarm): ClockStep = ClockStep.Lost(ClockWords.NOT_LISTED)
    override fun leave(screen: ScreenSnapshot): ClockStep.Press? = null

    override fun window(screen: ScreenSnapshot, today: LocalDate): ClockWindow? {
        val page = page(screen) ?: return null
        val list = page.list ?: return null
        if (page.rows.isEmpty() && page.elements.none { words(it.text) in setOf("No alarms", "No alarms set") }) return null
        if (page.elements.count { it.id() == "alarm_list_item" } != page.rows.size) return null
        val hidden = mutableListOf<String>()
        val cards = mutableListOf<ShownCard>()
        for (row in page.rows) {
            val summary = row.item?.contentDescription
            val box = row.root.bounds
            if (box.isEmpty) {
                // The expanded app bar can hide a whole row, even on a non-scrollable RecyclerView.
                hidden += summary?.takeIf(String::isNotBlank) ?: return null
            } else {
                cards += ShownCard(row.card(today), box.top, box.bottom, summary)
            }
        }
        return ClockWindow(cards, list.bounds.top, list.bounds.bottom, hidden)
    }

    override fun alarmList(screen: ScreenSnapshot): ScreenElement? {
        val page = page(screen) ?: return null
        return page.list?.takeIf { it.scrollable || page.rows.any { row -> row.root.bounds.isEmpty } }
    }

    private fun page(screen: ScreenSnapshot): Page? {
        val window = ScreenTree.frontWindow(screen)?.takeIf { it.packageName == packageName } ?: return null
        return Page(screen, screen.elements.indices.filter {
            screen.elements[it].windowId == window.id && screen.elements[it].packageName == packageName
        })
    }

    private fun ScreenElement.id() = ScreenTree.idName(viewId)

    private class Page(screen: ScreenSnapshot, indices: List<Int>) {
        val elements = indices.map(screen.elements::get)
        fun one(id: String) = elements.singleOrNull { it.id() == id }
        val list = one("alarm_list")?.takeIf { one("menu_alarm_add") != null && one("action_mode_bar") == null }
        val rows by lazy {
            val byRoot = indices.filter { screen.elements[it].id() == "alarm_list_cardView" }
                .associateWith { mutableListOf<ScreenElement>() }
            for (index in indices) {
                val root = ScreenTree.ancestors(screen, index).firstOrNull(byRoot::containsKey) ?: continue
                byRoot.getValue(root) += screen.elements[index]
            }
            byRoot.map { (index, children) -> Row(screen.elements[index], children) }
        }
    }

    private class Row(val root: ScreenElement, private val children: List<ScreenElement>) {
        fun one(id: String) = children.singleOrNull { it.id() == id }
        val item = one("alarm_list_item")

        fun card(today: LocalDate): ClockCard? {
            val time = ClockText.time(words(one("alarm_item_time")?.text)) ?: return null
            val switch = one("alarm_onoff_switch")?.takeIf { it.checkable } ?: return null
            val label = one("alarm_list_alarm_name")?.let { words(it.text).takeIf(String::isNotEmpty) ?: return null }
            val date = one("alarm_list_alert_date")
            if (date != null) {
                val day = ring(date, today) ?: return null
                return ClockCard(time, label, emptySet(), switch.checked, day, day > today.plusDays(1))
            }
            if (one("alarm_alert_repeat_days") == null) return null
            val dots = DayOfWeek.entries.filter { one("dot_${it.name.lowercase()}") != null }.toSet()
            val summary = words(item?.contentDescription).removePrefix("${label.orEmpty()}, ")
            val spoken = DayOfWeek.entries.filter { "Every ${it.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}" in summary }.toSet()
            return ClockCard(time, label, dots.takeIf { it.isNotEmpty() && it == spoken }, switch.checked)
        }
    }

    private val dates = listOf("EEE, MMM d", "EEE, d MMM", "EEEE, MMMM d", "EEEE, d MMMM")
        .map { DateTimeFormatter.ofPattern(it, Locale.ENGLISH) }
    private val withYear = listOf("EEE, MMM d, uuuu", "EEE, d MMM, uuuu", "EEEE, MMMM d, uuuu", "EEEE, d MMMM, uuuu")
        .map { DateTimeFormatter.ofPattern(it, Locale.ENGLISH) }

    private fun ring(element: ScreenElement, today: LocalDate): LocalDate? {
        val spoken = words(element.contentDescription).trimEnd(',')
        val relative = when (spoken.substringBefore(',')) {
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
