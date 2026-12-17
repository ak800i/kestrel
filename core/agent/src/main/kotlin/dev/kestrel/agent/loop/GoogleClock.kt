package dev.kestrel.agent.loop

import dev.kestrel.agent.port.Direction
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.MonthDay
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.TextStyle
import java.util.Locale

/**
 * The one-time alarm that `set_alarm` moves to [date] on the clock app's screen, from its next day [next] (plan 9A); [existed]
 * are the one-time alarms of its time that the clock's list showed before the intent, whose cards the move never presses.
 */
internal data class ClockAlarm(
    val time: LocalTime,
    val label: String?,
    val date: LocalDate,
    val next: LocalDate,
    val today: LocalDate,
    val existed: List<ClockCard> = emptyList(),
) {
    override fun toString(): String = "ClockAlarm(time=$time, label=${label?.length ?: 0} chars, date=$date, next=$next, existed=${existed.size})"
}

/**
 * An alarm of the clock's alarm list as its card shows it: its [time], its [label], its weekly [days], none for an alarm
 * that rings once and null for a weekly alarm whose days Kestrel cannot read, its switch, and, for an alarm that rings
 * once, the day on which its card says that it rings, or null when the card names none that Kestrel can read.
 */
internal data class ClockCard(val time: LocalTime, val label: String?, val days: Set<DayOfWeek>?, val on: Boolean, val next: LocalDate? = null) {
    val repeats: Boolean get() = days != emptySet<DayOfWeek>()

    override fun toString(): String = "ClockCard(time=$time, label=${label?.length ?: 0} chars, days=${days?.size ?: "unread"}, on=$on, next=$next)"
}

/** What Kestrel does next on the clock app's screen to move an alarm to its date (plan 9A). */
internal sealed interface ClockStep {
    /** Press [element], which [what] names in the activity log and in a result that stops. */
    data class Press(val element: ScreenElement, val what: String) : ClockStep

    /** The alarm's card is not shown: scroll the alarm [list] in [direction]. */
    data class Scroll(val list: ScreenElement, val direction: Direction) : ClockStep

    /** The alarm list shows the alarm ringing once on its date, with its switch on. */
    data object Moved : ClockStep

    /** The screen is not one that the move knows, for the reason [why], one of Kestrel's fixed sentences. */
    data class Lost(val why: String) : ClockStep
}

/**
 * Google Clock's screens for an alarm's date (plan 9A, the alarm's date), as Google Clock 9.3 draws them in English on
 * kestrel-api37 and kestrel-api37b. Android's alarm intent has no date, but Google Clock's alarm editor has "Schedule
 * alarm", which opens a calendar and makes a one-time alarm ring on the day picked there. [step] reads the screen in front
 * and names the next press: on the alarm list, the card of the alarm that the intent set (its time, its label and its
 * next day), scrolling the list towards its time while it is not shown; in the editor, "Schedule alarm", or "Save" once
 * it says "Scheduled for" the date; in the calendar, the month, then the date, then "OK". The list's card that says that
 * the alarm rings on the date ends the move. Any other screen, or a card that two alarms share, is [ClockStep.Lost]: the
 * move never presses what it cannot tell apart.
 */
internal object GoogleClock {
    const val PACKAGE = "com.google.android.deskclock"

    /**
     * The cards of Google Clock's alarm list in front, from its top to its bottom, with the day on which each one-time alarm
     * rings from [today]; null when the front screen is not that list.
     */
    fun alarms(screen: ScreenSnapshot, today: LocalDate): List<ClockCard>? = window(screen, today)?.cards?.mapNotNull { it.card }

    /**
     * Google Clock's alarm list in front as one window of it: every card where the list shows it, with its alarm when the
     * card shows its time and its switch, between the list's edges (the screen's front window when the list does not
     * scroll); null when the front screen is not that list.
     */
    fun window(screen: ScreenSnapshot, today: LocalDate): ClockWindow? {
        val page = page(screen)?.takeIf { it.isList() } ?: return null
        val edges = page.scrollable()?.bounds ?: ScreenTree.frontWindow(screen)?.bounds ?: return null
        val cards = page.all("alarm_card").map { element -> ShownCard(page.card(element)?.alarm(today), element.bounds.top, element.bounds.bottom) }
        return ClockWindow(cards, edges.top, edges.bottom)
    }

    /** The alarm list of Google Clock's screen in front, which scrolls; null when it does not scroll, as a short list does. */
    fun alarmList(screen: ScreenSnapshot): ScreenElement? = page(screen)?.scrollable()

    /**
     * The alarms of [cards] that Android's alarm intent for [time], [label] and [days] takes as its own, on or off (AOSP
     * DeskClock's `HandleApiCalls.setSelectionFromIntent`): those of that time and of exactly those days, which without days
     * means the one-time alarms, and of that label when the intent has one. A weekly card whose days Kestrel cannot read
     * may be the one that a weekly intent takes.
     */
    fun alike(cards: Collection<ClockCard>, time: LocalTime, label: String?, days: Set<DayOfWeek>): List<ClockCard> =
        cards.filter { card ->
            card.time == time && (label == null || card.label == words(label)) && (card.days == days || (card.days == null && days.isNotEmpty()))
        }

    /**
     * A weekly card's days as it names them for TalkBack, "Monday to Friday" or "Sunday, Saturday": each day's English name,
     * or a range of them from one day to another, apart by commas; null for any other words.
     */
    fun days(spoken: String): Set<DayOfWeek>? {
        val parts = words(spoken).takeIf { it.isNotEmpty() }?.split(",")?.map { it.trim() } ?: return null
        val days = mutableSetOf<DayOfWeek>()
        for (part in parts) {
            val ends = part.split(" to ").map { name -> DayOfWeek.entries.firstOrNull { it.getDisplayName(TextStyle.FULL, Locale.ENGLISH) == name } ?: return null }
            when (ends.size) {
                1 -> days += ends.single()
                2 -> days += (0L..(ends[1].value - ends[0].value + 7L) % 7).map { ends[0].plus(it) }
                else -> return null
            }
        }
        return days
    }

    fun step(screen: ScreenSnapshot, alarm: ClockAlarm): ClockStep {
        val page = page(screen) ?: return ClockStep.Lost(NOT_IN_FRONT)
        return page.calendar(alarm) ?: page.editor(alarm) ?: page.list(alarm) ?: ClockStep.Lost(UNKNOWN)
    }

    // Google Clock's front window, when it is in front.
    private fun page(screen: ScreenSnapshot): Page? {
        val window = ScreenTree.frontWindow(screen)?.takeIf { it.packageName == PACKAGE } ?: return null
        return Page(screen.elements.filter { it.windowId == window.id && it.packageName == PACKAGE }, screen)
    }

    private class Page(val elements: List<ScreenElement>, val screen: ScreenSnapshot) {
        fun all(id: String): List<ScreenElement> = elements.filter { ScreenTree.idName(it.viewId) == id }

        fun one(id: String): ScreenElement? = all(id).singleOrNull()

        // The calendar of "Schedule alarm": its month, then the date's cell, then OK once the header shows the date.
        fun calendar(alarm: ClockAlarm): ClockStep? {
            val confirm = one("confirm_button") ?: return null
            val selection = one("mtrl_picker_header_selection_text") ?: return null
            if (parse(words(selection.text), SELECTION) == alarm.date) return ClockStep.Press(confirm, "OK")
            val shown = one("month_navigation_fragment_toggle")?.let { month(words(it.text)) } ?: return ClockStep.Lost(UNKNOWN)
            val wanted = YearMonth.from(alarm.date)
            if (shown < wanted) return one("month_navigation_next")?.let { ClockStep.Press(it, "the next month") } ?: ClockStep.Lost(NO_DAY)
            if (shown > wanted) return one("month_navigation_previous")?.let { ClockStep.Press(it, "the previous month") } ?: ClockStep.Lost(NO_DAY)
            val cell = DAY_CELL.format(alarm.date)
            val day = elements.filter { words(it.contentDescription).endsWith(cell) }.singleOrNull()?.takeIf { it.enabled && it.clickable }
            return day?.let { ClockStep.Press(it, "the date") } ?: ClockStep.Lost(NO_DAY)
        }

        // The alarm's editor: Save once it is scheduled for the date, Edit for another date, else Schedule alarm.
        fun editor(alarm: ClockAlarm): ClockStep? {
            val save = one("save_button") ?: return null
            val clock = one("clock") ?: return null
            if (time(words(clock.text)) != alarm.time) return ClockStep.Lost(OTHER_ALARM)
            if (alarm.label != null && words(one("alarm_label")?.text) != words(alarm.label)) return ClockStep.Lost(OTHER_ALARM)
            val scheduled = one("schedule_alarm_detail_1")?.let { scheduledFor(words(it.text), alarm.today) }
            return when {
                scheduled == alarm.date -> ClockStep.Press(save, "Save")
                scheduled != null -> one("schedule_alarm_details")?.let { ClockStep.Press(it, "Edit") } ?: ClockStep.Lost(UNKNOWN)
                else -> one("schedule_alarm_action")?.takeIf { words(it.text) == SCHEDULE }?.let { ClockStep.Press(it, SCHEDULE) } ?: ClockStep.Lost(NO_SCHEDULE)
            }
        }

        // The alarm list, which its "Add alarm" button tells, also when it holds no alarm.
        fun isList(): Boolean = elements.any { ScreenTree.idName(it.viewId) == "fab" && words(it.contentDescription) == ADD_ALARM }

        fun cards(): List<Card> = all("alarm_card").mapNotNull(::card)

        fun scrollable(): ScreenElement? = elements.filter { it.scrollable }.maxByOrNull { it.bounds.width.toLong() * it.bounds.height }

        // The alarm list: the card of the alarm, by its time, its label and the day on which it rings.
        fun list(alarm: ClockAlarm): ClockStep? {
            val cards = cards()
            if (cards.isEmpty()) return null
            val mine = cards.filter { it.time == alarm.time && it.enabled && it.label == alarm.label?.let(::words) }
            val toMove = mine.filter { it.rings(alarm.today) == alarm.next }
            return when {
                toMove.size > 1 -> ClockStep.Lost(ALIKE)
                toMove.size == 1 && toMove.single().existed(alarm) -> ClockStep.Lost(EXISTED)
                toMove.size == 1 -> ClockStep.Press(toMove.single().element, "the alarm's card")
                mine.any { it.rings(alarm.today) == alarm.date && it.enabled } -> ClockStep.Moved
                else -> scroll(cards, alarm)
            }
        }

        // The list scrolls towards the alarm's time: Google Clock sorts its cards by their time of day.
        private fun scroll(cards: List<Card>, alarm: ClockAlarm): ClockStep {
            val list = scrollable() ?: return ClockStep.Lost(NOT_LISTED)
            return when {
                alarm.time > cards.maxOf { it.time } -> ClockStep.Scroll(list, Direction.DOWN)
                alarm.time < cards.minOf { it.time } -> ClockStep.Scroll(list, Direction.UP)
                else -> ClockStep.Lost(NOT_LISTED)
            }
        }

        // A card of the list; [upcoming] is what it says of its next ring, and a weekly alarm names its [days] instead, which
        // it [spoken] for TalkBack.
        class Card(val element: ScreenElement, val time: LocalTime, val switch: ScreenElement, val label: String?, val upcoming: String?, val days: String?, val spoken: String?) {
            val enabled: Boolean get() = switch.checked

            val repeats: Boolean get() = !days.isNullOrEmpty()

            // The day on which it rings, from [today]: "Today", "Tomorrow" or "Scheduled for …".
            fun rings(today: LocalDate): LocalDate? = upcoming?.let { scheduledFor(it, today) ?: day(it, today) }

            fun existed(alarm: ClockAlarm): Boolean = alarm.existed.any { !it.repeats && it.time == time && it.label == label }

            // The alarm that the card shows, with the day on which it rings from [today] when it rings once.
            fun alarm(today: LocalDate): ClockCard =
                if (repeats) ClockCard(time, label, spoken?.let(::days), enabled) else ClockCard(time, label, emptySet(), enabled, rings(today))
        }

        // A card's time, switch, label, next ring and days; null for a card cut by the list's edge, which shows no time.
        fun card(card: ScreenElement): Card? {
            val index = screen.elements.indexOf(card)
            val inside = elements.filter { index in ScreenTree.ancestors(screen, screen.elements.indexOf(it)) }
            fun child(id: String) = inside.singleOrNull { ScreenTree.idName(it.viewId) == id }
            val time = child("digital_clock")?.let { time(words(it.text)) } ?: return null
            val switch = child("onoff") ?: return null
            val upcoming = child("upcoming_instance_label")?.let { words(it.text) }
            val days = child("days_of_week")
            return Card(card, time, switch, child("label")?.let { words(it.text) }, upcoming, days?.let { words(it.text) }, days?.contentDescription)
        }
    }

    // "Today" or "Tomorrow" on a card of an alarm that rings at its next time.
    private fun day(text: String, today: LocalDate): LocalDate? = when (text.lowercase(Locale.ROOT)) {
        "today" -> today
        "tomorrow" -> today.plusDays(1)
        else -> null
    }

    /**
     * The date of an editor's or a card's "Scheduled for …": "today", "tomorrow", "Fri, Dec 18" (the editor) or "December 18"
     * (the card), each with ", 2027" when Google Clock names the year; without a year, the first such day from [today].
     */
    fun scheduledFor(text: String, today: LocalDate): LocalDate? {
        val rest = text.takeIf { it.startsWith(SCHEDULED, ignoreCase = true) }?.substring(SCHEDULED.length)?.trim() ?: return null
        when (rest.lowercase(Locale.ROOT)) {
            "today" -> return today
            "tomorrow" -> return today.plusDays(1)
        }
        SCHEDULED_YEARS.firstNotNullOfOrNull { parse(rest, it) }?.let { return it }
        val day = SCHEDULED_DAYS.firstNotNullOfOrNull { format -> monthDay(rest, format) } ?: return null
        return day.atYear(today.year).let { if (it < today) day.atYear(today.year + 1) else it }
    }

    /** A clock's time as Google Clock writes it, "10:45 AM" or "15:55", or null. */
    fun time(text: String): LocalTime? {
        val match = TIME.matchEntire(text) ?: return null
        val hour = match.groupValues[1].toInt()
        val minute = match.groupValues[2].toInt()
        val meridiem = match.groupValues[3]
        if (minute !in 0..59) return null
        if (meridiem.isEmpty()) return if (hour in 0..23) LocalTime.of(hour, minute) else null
        if (hour !in 1..12) return null
        return LocalTime.of(hour % 12 + if (meridiem.equals("p", ignoreCase = true)) 12 else 0, minute)
    }

    private fun words(text: String?): String = text.orEmpty().replace(SPACE, " ").trim()

    private fun parse(text: String, format: DateTimeFormatter): LocalDate? = try {
        LocalDate.parse(text, format)
    } catch (_: DateTimeParseException) {
        null
    }

    private fun monthDay(text: String, format: DateTimeFormatter): MonthDay? = try {
        // A weekday in the text is checked against no year: the day's name is read and left aside.
        MonthDay.from(format.parse(text))
    } catch (_: DateTimeParseException) {
        null
    }

    private fun month(text: String): YearMonth? = try {
        YearMonth.parse(text, MONTH)
    } catch (_: DateTimeParseException) {
        null
    }

    private const val SCHEDULED = "Scheduled for"
    private const val SCHEDULE = "Schedule alarm"
    private const val ADD_ALARM = "Add alarm"
    private val SPACE = Regex("""[\s\p{Z}\p{Cf}]+""")
    private val TIME = Regex("""(\d{1,2}):(\d{2})(?:\s*([AaPp])\.?\s*[Mm]\.?)?""")
    private val SELECTION = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)
    private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)
    private val DAY_CELL = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.ENGLISH)
    private val SCHEDULED_YEARS = listOf("EEE, MMM d, yyyy", "MMMM d, yyyy").map { DateTimeFormatter.ofPattern(it, Locale.ENGLISH) }
    private val SCHEDULED_DAYS = listOf("EEE, MMM d", "MMMM d").map { DateTimeFormatter.ofPattern(it, Locale.ENGLISH) }

    const val NOT_IN_FRONT = "the clock app is not in front"
    const val UNKNOWN = "the clock's screen is not one that Kestrel knows"
    const val OTHER_ALARM = "the clock's editor shows another alarm"
    const val NO_SCHEDULE = "the clock's editor offers no date for this alarm"
    const val NO_DAY = "the clock's calendar does not offer that date"
    const val EXISTED = "the alarm's card was in the clock's list before Kestrel set it"
    const val ALIKE = "two alarms in the clock's list look alike"
    const val NOT_LISTED = "the clock's list does not show the alarm"
}
