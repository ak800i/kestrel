package dev.kestrel.eval.task

import dev.kestrel.eval.device.UiBounds
import dev.kestrel.eval.device.UiDump
import dev.kestrel.eval.device.UiNode
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale

internal class PhoneAlarmPage private constructor(
    private val rows: List<Row>,
    val bounds: UiBounds,
    val scrollable: Boolean,
    val targets: List<UiBounds>,
    val switches: List<UiBounds?>,
) {
    private class Row(val signature: String, val card: PhoneAlarm?)
    val cards = rows.mapNotNull { it.card }
    private val keys = rows.map { it.signature }

    fun indexOf(alarm: PhoneAlarm) = rows.indices.singleOrNull { rows[it].card == alarm }
    fun unchanged(other: PhoneAlarmPage) = keys == other.keys && cards == other.cards && targets == other.targets

    companion object {
        fun complete(pages: List<PhoneAlarmPage>): List<PhoneAlarm>? {
            val windows = mutableListOf<List<String>>()
            for (page in pages) if (page.keys != windows.lastOrNull()) windows += page.keys
            val joined = PhoneAlarms.join(windows) ?: return null
            val rows = pages.flatMap { it.rows }.groupBy { it.signature }
            val multiplicity = joined.groupingBy { it }.eachCount()
            return joined.map { key ->
                val matches = rows.getValue(key)
                if (matches.any { it.card == null } && multiplicity[key] != 1) return null
                matches.mapNotNull { it.card }.distinct().singleOrNull() ?: return null
            }
        }

        private fun UiNode.hasId(id: String) = resourceId == "${ClockApp.SAMSUNG}:id/$id"

        fun deletion(screen: UiDump, expected: PhoneAlarm, today: LocalDate): UiBounds? {
            val nodes = screen.nodes
            if (!screen.complete || nodes.firstOrNull()?.packageName != ClockApp.SAMSUNG) return null
            fun ancestors(index: Int) = generateSequence(index) { nodes[it].parent }
            fun root(index: Int) = ancestors(index).firstOrNull { nodes[it].hasId("alarm_list_cardView") }
            val outside = nodes.indices.filter { root(it) == null && nodes[it].packageName == ClockApp.SAMSUNG }
            val counts = outside.flatMap { listOfNotNull(nodes[it].text, nodes[it].description) }
                .filter { Regex("""\d+ selected""").matches(it) }.toSet()
            if (counts != setOf("1 selected")) return null
            val checked = nodes.indices.singleOrNull {
                val node = nodes[it]
                node.checked == true && (node.className == "android.widget.CheckBox" || node.hasId("alarm_list_checkbox")) && root(it) != null
            } ?: return null
            val selected = root(checked) ?: return null
            if (ancestors(selected).none { nodes[it].hasId("alarm_list") }) return null
            val contents = nodes.indices.filter { root(it) == selected }.map(nodes::get)
            if (contents.any { it.packageName != ClockApp.SAMSUNG }) return null
            val summary = contents.singleOrNull { it.hasId("alarm_list_item") }?.description ?: return null
            if (card(summary, contents, today, {}, expected.on) != expected) return null
            val buttons = outside.filter { nodes[it].text == "Delete" || nodes[it].description == "Delete" }.mapNotNull { index ->
                ancestors(index).firstOrNull { it in outside && nodes[it].clickable && nodes[it].enabled }
            }.distinct()
            return buttons.singleOrNull()?.let { nodes[it].bounds }
        }

        fun read(screen: UiDump, today: LocalDate, rejected: (String) -> Unit = {}): PhoneAlarmPage? {
            if (!screen.complete || screen.nodes.firstOrNull()?.packageName != ClockApp.SAMSUNG) return null
            val nodes = screen.nodes
            val list = nodes.indices.singleOrNull { nodes[it].hasId("alarm_list") } ?: return null
            val bounds = nodes[list].bounds ?: return null
            fun ancestors(index: Int) = generateSequence(index) { nodes[it].parent }
            if (nodes.indices.any { nodes[it].packageName != ClockApp.SAMSUNG && list in ancestors(it) }) return null
            val roots = nodes.indices.filter { nodes[it].hasId("alarm_list_cardView") }
            if (roots.isEmpty() || roots.any { list !in ancestors(it) }) return null
            val rows = nodes.indices.filter { nodes[it].parent == list }
            if (rows.any { row -> roots.count { row in ancestors(it) } != 1 }) return null
            val targets = mutableListOf<UiBounds>()
            val switches = mutableListOf<UiBounds?>()
            val cards = roots.mapIndexed { index, root ->
                val contents = nodes.indices.filter { root in ancestors(it) }.map(nodes::get)
                val item = contents.singleOrNull { it.hasId("alarm_list_item") } ?: return null
                val target = item.bounds ?: return null
                targets += target
                switches += contents.singleOrNull { it.hasId("alarm_onoff_switch") && it.clickable && it.enabled }?.bounds
                val summary = item.description?.takeIf(String::isNotBlank) ?: return null
                if (target.top < bounds.top || target.bottom > bounds.bottom || target.bottom <= target.top || target.right <= target.left) return null
                if (nodes[list].scrollable && (target.top == bounds.top || target.bottom == bounds.bottom)) {
                    if (index != 0 && index != roots.lastIndex) return null
                    Row(summary, null)
                } else {
                    Row(summary, card(summary, contents, today, rejected) ?: return null)
                }
            }
            return PhoneAlarmPage(cards, bounds, nodes[list].scrollable, targets, switches)
        }

        private val timePattern = Regex("""([01]?\d|2[0-3]):([0-5]\d)""")
        private val spokenTime = Regex("""^(\d{1,2})\s*(?:hours?|h),?\s*(\d{1,2})\s*(?:minutes?|min|m),\s*""")
        private val numericTime = Regex("""^[\p{Cf}\s]*(\d{1,2})[\p{Cf}\s]*[.,:]?[\p{Cf}\s]*(\d{2})[\p{Cf}\s]*,\s*""")
        private fun parseTime(value: String): LocalTime? {
            val match = timePattern.matchEntire(value.trim().trim('\u200e', '\u200f')) ?: return null
            return LocalTime.of(match.groupValues[1].toInt(), match.groupValues[2].toInt())
        }
        private val week = DayOfWeek.entries.associateBy { "Every " + it.getDisplayName(TextStyle.FULL, Locale.ENGLISH) }

        private fun card(description: String, contents: List<UiNode>, today: LocalDate, rejected: (String) -> Unit, selectedState: Boolean? = null): PhoneAlarm? {
            fun reject(step: String): PhoneAlarm? {
                rejected(step)
                return null
            }
            val time = contents.singleOrNull { it.hasId("alarm_item_time") }?.text?.trim() ?: return reject("time node")
            val at = parseTime(time) ?: return reject("time format")
            val on = contents.singleOrNull { it.hasId("alarm_onoff_switch") }?.checked ?: selectedState ?: return reject("switch node")
            val suffix = if (selectedState != null && description.endsWith(", Selected")) ", Selected"
            else ", ${if (on) "On" else "Off"}, Double tap to edit."
            val labels = contents.filter { it.hasId("alarm_name") || it.hasId("alarm_item_name") || it.hasId("alarm_list_name") }
            if (labels.size > 1) return null
            val label = labels.firstOrNull()?.text.orEmpty()
            val labelled = label.isNotEmpty() && description.startsWith("$label, ")
            val summary = if (labelled) description.removePrefix("$label, ") else description
            if (!summary.trimEnd().endsWith(suffix)) return reject("summary suffix")
            val body = summary.trimEnd().removeSuffix(suffix)
            val spoken = spokenTime.find(body) ?: numericTime.find(body)
            val words = when {
                spoken != null -> {
                    if (spoken.groupValues[1].toInt() != at.hour || spoken.groupValues[2].toInt() != at.minute) return reject("summary mismatch")
                    body.drop(spoken.value.length)
                }
                parseTime(body.substringBefore(',')) == at -> body.substringAfter(',').trim()
                at.minute == 0 && body.substringBefore(',').trim().toIntOrNull() == at.hour -> body.substringAfter(',').trim()
                else -> return reject("summary prefix")
            }
            val schedule = when {
                labelled || label.isEmpty() -> words
                words.endsWith(", $label") -> words.removeSuffix(", $label")
                words.startsWith("$label, ") -> words.removePrefix("$label, ")
                else -> return null
            }
            val rings = when (schedule) {
                "Today", "Once, Today" -> today
                "Tomorrow", "Once, Tomorrow" -> today.plusDays(1)
                else -> null
            }
            if (rings != null) return PhoneAlarm(at, label, rings = rings, on = on)
            val days = when (schedule) {
                "Every day" -> DayOfWeek.entries.toSet()
                "Weekdays" -> DayOfWeek.entries.take(5).toSet()
                "Weekends" -> DayOfWeek.entries.takeLast(2).toSet()
                else -> schedule.split(", ").map { week[it] ?: return reject("schedule format") }.toSet()
            }
            return PhoneAlarm(at, label, days, on = on)
        }
    }
}
