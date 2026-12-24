package dev.kestrel.eval.task

import dev.kestrel.eval.device.UiDump
import dev.kestrel.eval.device.UiNode
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * Only facts needed by the oracle leave a Clock hierarchy. In particular it never stores an alarm label. [rings] is when
 * the alarm rings as its card says it, or null when the card does not say it in a form that the read knows.
 */
internal data class ListedAlarm(val time: LocalTime, val enabled: Boolean, val factory: Boolean, val rings: AlarmDays?, val matchesDatedAlarm: Boolean = false)

/**
 * When an alarm rings, as Clock's card says it (live-fix of plan 9A): once today, once tomorrow, or every week on [Weekly.days].
 * A one-time alarm rings at the next time of its day, so one whose time is still ahead today rings today, not tomorrow.
 */
internal sealed interface AlarmDays {
    data object Today : AlarmDays

    data object Tomorrow : AlarmDays

    data class Weekly(val days: Set<DayOfWeek>) : AlarmDays

    /** Whether the alarm rings tomorrow, when tomorrow is [tomorrow]. */
    fun ringsTomorrow(tomorrow: DayOfWeek): Boolean = when (this) {
        Today -> false
        Tomorrow -> true
        is Weekly -> tomorrow in days
    }

    companion object {
        private val WEEK = DayOfWeek.entries.toSet()
        private val RANGE = Regex("""^(\p{L}+)\s*(?:to|[\u2013-])\s*(\p{L}+)$""", RegexOption.IGNORE_CASE)
        private val SCHEDULED = Regex("""^Scheduled for (.+)$""", RegexOption.IGNORE_CASE)

        /**
         * The schedule of a card, as Google Clock writes it between the label and the time: "Today", "Tomorrow", "Every
         * day", "Weekdays", "Weekends", a range ("Monday to Friday", "Mon-Fri") or a list of days ("Sunday, Saturday",
         * "Mon, Tue, Wed"), or the one-time date that its editor sets, "Scheduled for today" or "Scheduled for tomorrow".
         * Null for any other text, also for a scheduled date further away.
         */
        fun parse(text: String): AlarmDays? {
            val words = text.trim()
            SCHEDULED.matchEntire(words)?.let { scheduled ->
                return when (scheduled.groupValues[1].lowercase(Locale.ROOT)) {
                    "today" -> Today
                    "tomorrow" -> Tomorrow
                    else -> null
                }
            }
            when (words.lowercase(Locale.ROOT)) {
                "today" -> return Today
                "tomorrow" -> return Tomorrow
                "every day" -> return Weekly(WEEK)
                "weekdays" -> return Weekly(WEEK - setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY))
                "weekends" -> return Weekly(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY))
            }
            RANGE.matchEntire(words)?.let { match ->
                val from = day(match.groupValues[1]) ?: return null
                val to = day(match.groupValues[2]) ?: return null
                return Weekly(generateSequence(from) { it.plus(1) }.takeWhile { it != to }.toSet() + to)
            }
            val days = words.split(Regex("""[,\s]+""")).filter(String::isNotEmpty).map { day(it) ?: return null }
            return if (days.isEmpty()) null else Weekly(days.toSet())
        }

        private fun day(word: String): DayOfWeek? = DayOfWeek.entries.firstOrNull { day ->
            listOf(TextStyle.FULL, TextStyle.SHORT).any { word.equals(day.getDisplayName(it, Locale.ENGLISH), ignoreCase = true) }
        }
    }
}

internal class AlarmPage(screen: UiDump, private val clock: String, private val expected: PhoneAlarm? = null) {
    private val nodes = screen.nodes
    private val own = nodes.indices.filter { nodes[it].packageName == clock }

    private fun UiNode.hasId(id: String): Boolean = resourceId == "$clock:id/$id"

    private fun ancestors(index: Int): Sequence<Int> = generateSequence(index) { nodes[it].parent }

    private fun descendants(index: Int): List<UiNode> = own.filter { index in ancestors(it) }.map { nodes[it] }

    val tab: String?
        get() {
            val menu = own.filter { nodes[it].hasId("tab_menu_alarm") }
            if (menu.isNotEmpty()) {
                val items = menu.singleOrNull()?.let(::descendants) ?: return null
                if (items.none { it.selected }) return null
                return items.firstNotNullOfOrNull { it.description?.takeIf(String::isNotBlank) ?: it.text?.takeIf(String::isNotBlank) }
            }
            return own.firstNotNullOfOrNull { index ->
                sequenceOf(nodes[index].description, nodes[index].text).filterNotNull().firstOrNull { TAB.matches(it) && ancestors(index).any { i -> nodes[i].selected } }
            }
        }

    private val cards by lazy {
        own.filter { nodes[it].hasId("alarm_card") }.ifEmpty {
            own.filter { CARD.containsMatchIn(words(nodes[it].description)) }
        }
    }

    private val empty by lazy { own.any { EMPTY.matches(words(nodes[it].text)) || EMPTY.matches(words(nodes[it].description)) } }
    private val orphanedTime by lazy {
        own.any { i ->
            val node = nodes[i]
            (node.hasId("digital_clock") || node.hasId("onoff") || TIME.matches(words(node.text))) && ancestors(i).none(cards::contains)
        }
    }

    /** A selected tab can be drawn before the data. A partial card or stray time is unreadable, not permission to wait past it. */
    val waitingForList: Boolean get() = cards.isEmpty() && !orphanedTime && !empty

    fun rows(): List<ListedAlarm>? {
        if (orphanedTime) return null
        if (cards.isEmpty()) return if (empty) emptyList() else null
        return cards.map { row(it) ?: return null }
    }

    private fun row(index: Int): ListedAlarm? {
        val contents = descendants(index)
        val description = words(nodes[index].description)
        // A clipped card can still report its full accessibility summary even when its time or switch is off-screen.
        val summary = SUMMARY.find(description)
        val timeNodes = contents.filter { it.hasId("digital_clock") }.ifEmpty { contents }
        val times = timeNodes.mapNotNull { node ->
            val digits = TIME.matchEntire(words(node.text)) ?: return@mapNotNull null
            val next = contents.getOrNull(contents.indexOf(node) + 1)
            time(digits, MERIDIEM.matchEntire(words(next?.text))?.groupValues?.get(1).orEmpty())
        } + listOfNotNull(summary?.let { time(it) })
        val time = times.distinct().singleOrNull() ?: return null
        val switches = contents.filter { it.hasId("onoff") }.ifEmpty { contents }
        val enabled = (switches.mapNotNull { it.checked } + listOfNotNull(summary?.groupValues?.get(4)?.equals("enabled", true))).distinct().singleOrNull() ?: return null
        val prefix = summary?.let { description.take(it.range.first).trim() }
        val schedule = prefix?.takeIf { it.startsWith("Alarm", true) }?.drop("Alarm".length)?.trim()?.removePrefix(".")?.trim()
        val days = FACTORY[time]
        // In the stock cards the schedule immediately follows "Alarm", with no intervening label.
        val repeat = contents.singleOrNull { it.hasId("days_of_week") }
        val factory = !enabled && days != null && schedule != null && days.matches(schedule) &&
            (repeat == null || listOf(repeat.description, repeat.text).any { days.matches(words(it)) })
        // A label ends with ". " before the schedule, so the schedule is what follows the last one; a label may name a day.
        val rings = schedule?.let { AlarmDays.parse(it.substringAfterLast(". ")) }
        val dated = expected?.rings?.let { date ->
            enabled && time == expected.time && DATES.any { schedule == "${expected.label}. Scheduled for ${it.format(date)}" }
        } ?: false
        return ListedAlarm(time, enabled, factory, rings, dated)
    }

    private fun time(match: MatchResult, followingMeridiem: String = ""): LocalTime? {
        val hour = match.groupValues[1].toInt()
        val minute = match.groupValues[2].toInt()
        val meridiem = match.groupValues[3].ifEmpty { followingMeridiem }
        if (minute !in 0..59) return null
        if (meridiem.isEmpty()) return if (hour in 0..23) LocalTime.of(hour, minute) else null
        if (hour !in 1..12) return null
        return LocalTime.of(hour % 12 + if (meridiem.equals("p", true)) 12 else 0, minute)
    }

    private fun words(text: String?): String = text.orEmpty().replace(SPACE, " ").trim()

    companion object {
        private val SPACE = Regex("""[\s\p{Z}\p{Cf}]+""")
        private val DATES = listOf("MMMM d", "MMMM d, uuuu", "EEE, MMM d", "EEE, MMM d, uuuu").map { DateTimeFormatter.ofPattern(it, Locale.ENGLISH) }
        private const val CLOCK_TIME = """(\d{1,2}):(\d{2})(?:\s*([ap])\.?m\.?)?"""
        private val TIME = Regex(CLOCK_TIME, RegexOption.IGNORE_CASE)
        private val SUMMARY = Regex("""\b$CLOCK_TIME\s+Alarm is currently (enabled|disabled)[.!]?$""", RegexOption.IGNORE_CASE)
        private val MERIDIEM = Regex("""([ap])\.?m\.?""", RegexOption.IGNORE_CASE)
        private val CARD = Regex("""^Alarm\b.*\d{1,2}:\d{2}""", RegexOption.IGNORE_CASE)
        private val TAB = Regex("Alarms?", RegexOption.IGNORE_CASE)
        private val EMPTY = Regex("No alarms(?: set)?[.!]?", RegexOption.IGNORE_CASE)
        val FACTORY = mapOf(
            LocalTime.of(8, 30) to Regex("""Weekdays|Mon(?:day)?\s*(?:to|[\u2013-])\s*Fri(?:day)?|Mon, Tue, Wed, Thu, Fri""", RegexOption.IGNORE_CASE),
            LocalTime.of(9, 0) to Regex("""Weekends|Sat(?:urday)?\s*[/\u2013-]\s*Sun(?:day)?|Sat, Sun|Sun Sat|Sunday, Saturday""", RegexOption.IGNORE_CASE),
        )
    }
}
