package dev.kestrel.eval.task

import dev.kestrel.eval.device.UiDump
import dev.kestrel.eval.device.UiNode
import java.time.LocalTime

/** Only facts needed by the oracle leave a Clock hierarchy. In particular it never stores an alarm label. */
internal data class ListedAlarm(val time: LocalTime, val enabled: Boolean, val factory: Boolean)

internal class AlarmPage(screen: UiDump, clock: String) {
    private val nodes = screen.nodes
    private val own = nodes.indices.filter { nodes[it].packageName == clock }

    val tab: String? = own.firstNotNullOfOrNull { index ->
        nodes[index].let { node ->
            sequenceOf(node.description, node.text).filterNotNull().firstOrNull { TAB.matches(it) && ancestors(index).any { i -> nodes[i].selected } }
        }
    }

    private fun ancestors(index: Int): Sequence<Int> = generateSequence(index) { nodes[it].parent }

    private fun descendants(index: Int): List<UiNode> = own.filter { index in ancestors(it) }.map { nodes[it] }

    fun rows(): List<ListedAlarm>? {
        val rows = mutableListOf<ListedAlarm>()
        val cards = mutableSetOf<Int>()
        for (index in own) {
            val text = nodes[index].text.orEmpty().trim()
            val digits = TIME.matchEntire(text) ?: continue
            val meridiem = digits.groupValues[3].ifEmpty { MERIDIEM.matchEntire(nodes.getOrNull(index + 1)?.text.orEmpty())?.groupValues?.get(1).orEmpty() }
            val time = time(digits, meridiem) ?: return null
            // Older Clock exposes the switch instead of describing the state on the card.
            val card = ancestors(index).takeWhile { !nodes[it].scrollable }.firstOrNull { CARD.containsMatchIn(nodes[it].description.orEmpty()) } ?: return null
            if (!cards.add(card)) return null
            val contents = descendants(card)
            val states = (contents.mapNotNull { it.checked } + listOfNotNull(state(nodes[card]))).distinct()
            val enabled = states.singleOrNull() ?: return null
            rows += ListedAlarm(time, enabled, !enabled && stock(time, nodes[card], contents))
        }
        if (own.any { state(nodes[it]) != null && it !in cards }) return null
        if (rows.isEmpty() && own.none { EMPTY.matches(nodes[it].text.orEmpty()) || EMPTY.matches(nodes[it].description.orEmpty()) }) return null
        return rows
    }

    private fun state(node: UiNode): Boolean? = STATE.find(node.description.orEmpty())?.groupValues?.get(1)?.equals("enabled", true)

    private fun stock(time: LocalTime, card: UiNode, contents: List<UiNode>): Boolean {
        val days = FACTORY[time] ?: return false
        val description = card.description.orEmpty()
        val schedule = description.substringAfter('.', "").substringBefore("Alarm is currently").trim().replace(TRAILING_TIME, "").trim()
        // The label must be absent, not merely different from the run marker. A changed repeat schedule isn't stock either.
        if (!EMPTY_LABEL.containsMatchIn(description)) return false
        return days.matches(schedule) || contents.any { days.matches(it.text.orEmpty().trim()) }
    }

    private fun time(match: MatchResult, meridiem: String): LocalTime? {
        val hour = match.groupValues[1].toInt()
        val minute = match.groupValues[2].toInt()
        if (minute !in 0..59) return null
        if (meridiem.isEmpty()) return if (hour in 0..23) LocalTime.of(hour, minute) else null
        if (hour !in 1..12) return null
        return LocalTime.of(hour % 12 + if (meridiem.equals("p", true)) 12 else 0, minute)
    }

    companion object {
        private val TAB = Regex("Alarms?", RegexOption.IGNORE_CASE)
        private val EMPTY = Regex("No alarms(?: set)?[.!]?", RegexOption.IGNORE_CASE)
        private val TIME = Regex("""(\d{1,2}):(\d{2})(?:[\s\u202F\u00A0]?([AaPp])\.?[Mm]\.?)?""")
        private val MERIDIEM = Regex("""([AaPp])\.?[Mm]\.?""")
        private val STATE = Regex("""\bAlarm is currently (enabled|disabled)[.!]?$""", RegexOption.IGNORE_CASE)
        private val CARD = Regex("""^Alarm\b.*\d{1,2}:\d{2}""", RegexOption.IGNORE_CASE)
        private val EMPTY_LABEL = Regex("""^Alarm\s*\.""")
        private val TRAILING_TIME = Regex("""\s+\d{1,2}:\d{2}(?:[\s\u202f\u00a0]*[ap]\.?m\.?)?[.,]?$""", RegexOption.IGNORE_CASE)
        val FACTORY = mapOf(
            LocalTime.of(8, 30) to Regex("""Weekdays|Mon(?:day)?\s*[–-]\s*Fri(?:day)?|Mon, Tue, Wed, Thu, Fri""", RegexOption.IGNORE_CASE),
            LocalTime.of(9, 0) to Regex("""Weekends|Sat(?:urday)?\s*[/–-]\s*Sun(?:day)?|Sat, Sun""", RegexOption.IGNORE_CASE),
        )
    }
}
