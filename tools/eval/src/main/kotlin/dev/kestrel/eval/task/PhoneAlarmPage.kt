package dev.kestrel.eval.task

import dev.kestrel.eval.device.UiBounds
import dev.kestrel.eval.device.UiDump
import dev.kestrel.eval.device.UiNode
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.MonthDay
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

internal class PhoneAlarmPage private constructor(
    private val rows: List<Row>,
    val bounds: UiBounds,
    val scrollable: Boolean,
    val targets: List<UiBounds>,
    val switches: List<UiBounds?>,
    /** Whether the window's first row, or its last, is an empty sliver at the list's edge, whose card the next window shows. */
    val cutTop: Boolean = false,
    val cutBottom: Boolean = false,
) {
    private class Row(val signature: String, val card: PhoneAlarm?)
    val cards = rows.mapNotNull { it.card }
    private val keys = rows.map { it.signature }

    fun indexOf(alarm: PhoneAlarm) = rows.indices.singleOrNull { rows[it].card == alarm }
    fun unchanged(other: PhoneAlarmPage) = keys == other.keys && cards == other.cards && targets == other.targets
    fun rowsChanged(other: PhoneAlarmPage) = keys != other.keys

    companion object {
        private fun matchesDate(date: UiNode, target: LocalDate, year: Boolean): Boolean {
            val suffix = if (year) ", uuuu" else ""
            fun matches(value: String?, vararg patterns: String) = patterns.any {
                value == target.format(DateTimeFormatter.ofPattern(it + suffix, Locale.ENGLISH))
            }
            return matches(date.text, "EEE, MMM d", "EEE, d MMM") &&
                matches(date.description?.trimEnd(' ', ','), "EEEE, MMMM d", "EEEE, d MMMM")
        }

        fun save(screen: UiDump, target: LocalDate): UiBounds? {
            if (!screen.complete || screen.nodes.any { it.packageName != ClockApp.SAMSUNG }) return null
            val date = screen.nodes.singleOrNull { it.hasId("noti_alarm_time") } ?: return null
            if (!matchesDate(date, target, true) && !matchesDate(date, target, false)) return null
            return screen.nodes.singleOrNull { it.hasId("menu_done") && it.clickable && it.enabled && it.description == "Save" }?.bounds
        }
        fun confirm(screen: UiDump, target: LocalDate): UiBounds? {
            val day = pick(screen, target) ?: return null
            if (screen.nodes.singleOrNull { it.checked == true }?.bounds != day) return null
            return screen.nodes.singleOrNull { it.resourceId == "android:id/button1" && it.text == "Done" && it.enabled && it.clickable }?.bounds
        }

        /**
         * The step by which recovery leaves [screen] toward the list without saving, when it is Samsung Clock's alarm editor,
         * its date picker or its dialog of unsaved changes; null for any other screen. The picker's Cancel changes nothing.
         * The editor's Cancel is pressed only on the editor of one of [interrupted], the alarms whose recorded state says
         * that their editor may be open, by its label and its time ([showsEditorOf]); another alarm's editor is
         * [EditorExit.Foreign]. The dialog's Discard needs [editorVerified], the editor checked first; otherwise its Cancel
         * goes back to the editor to check it (the review of plan 9C's round 5).
         */
        fun exit(screen: UiDump, interrupted: List<PhoneAlarm>, editorVerified: Boolean): EditorExit? {
            if (!screen.complete || screen.nodes.any { it.packageName != ClockApp.SAMSUNG }) return null
            fun button(number: Int, text: String) = screen.nodes.singleOrNull {
                it.resourceId == "android:id/button$number" && it.text == text && it.enabled && it.clickable
            }?.bounds
            if (button(1, "Save") != null && button(2, "Discard") != null && button(3, "Cancel") != null) {
                return if (editorVerified) EditorExit.Press(button(2, "Discard")!!, true) else EditorExit.Press(button(3, "Cancel")!!, false)
            }
            if (screen.nodes.any { it.hasId("sesl_datePicker") }) return button(2, "Cancel")?.let { EditorExit.Press(it, editorVerified) } ?: EditorExit.Foreign
            if (screen.nodes.none { it.hasId("numberpicker_input") } || screen.nodes.none { it.hasId("alarm_name") }) return null
            val cancel = screen.nodes.singleOrNull { it.hasId("menu_cancel") && it.description == "Cancel" && it.enabled && it.clickable }?.bounds
            if (cancel == null || interrupted.count { showsEditorOf(screen, it) } != 1) return EditorExit.Foreign
            return EditorExit.Press(cancel, true)
        }

        // Whether [screen] is the editor of [alarm]: its label and its time.
        private fun showsEditorOf(screen: UiDump, alarm: PhoneAlarm): Boolean {
            val nodes = screen.nodes
            if (nodes.singleOrNull { it.hasId("alarm_name") }?.text != alarm.label) return false
            val values = nodes.filter { it.hasId("numberpicker_input") }.map { it.text?.substringBefore(',')?.trim()?.toIntOrNull() }
            return values == listOf(alarm.time.hour, alarm.time.minute)
        }
        fun pick(screen: UiDump, target: LocalDate): UiBounds? {
            val nodes = screen.nodes
            if (!screen.complete || nodes.any { it.packageName != ClockApp.SAMSUNG }) return null
            val text = nodes.singleOrNull { it.hasId("sesl_date_picker_calendar_header_text") }?.text ?: return null
            val month = runCatching {
                YearMonth.parse(text.lowercase().replaceFirstChar(Char::uppercase), DateTimeFormatter.ofPattern("MMMM uuuu", Locale.ENGLISH))
            }.getOrNull() ?: return null
            val requested = YearMonth.from(target)
            if (requested > month) {
                return nodes.singleOrNull { it.hasId("sesl_date_picker_calendar_header_next_button") && it.enabled && it.clickable }?.bounds
            }
            if (requested != month) return null
            val calendar = nodes.indices.singleOrNull { nodes[it].hasId("sesl_date_picker_calendar") } ?: return null
            val grid = nodes[calendar].bounds ?: return null
            val dates = listOf("EEEE, MMMM d, uuuu", "EEEE, d MMMM, uuuu").map { target.format(DateTimeFormatter.ofPattern(it, Locale.ENGLISH)) }
            return nodes.indices.singleOrNull { index ->
                val node = nodes[index]
                val box = node.bounds ?: return@singleOrNull false
                node.enabled && (node.clickable || node.className == "android.view.View") && node.description in dates &&
                    box.left >= grid.left && box.right <= grid.right && box.top >= grid.top && box.bottom <= grid.bottom &&
                    box.bottom > box.top && box.right > box.left && calendar in generateSequence(index) { nodes[it].parent }
            }?.let { nodes[it].bounds }
        }
        fun dateButton(screen: UiDump, alarm: PhoneAlarm): UiBounds? {
            if (!screen.complete || screen.nodes.any { it.packageName != ClockApp.SAMSUNG }) return null
            if (!showsEditorOf(screen, alarm)) return null
            return screen.nodes.singleOrNull { it.hasId("alarm_datepicker") && it.enabled && it.clickable }?.bounds
        }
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
            val item = contents.singleOrNull { it.hasId("alarm_list_item") } ?: return null
            if (nodes[checked].hasId("alarmListCheckBox")) {
                val toggle = if (expected.on) "turn_off" else "turn_on"
                if (outside.none { nodes[it].hasId(toggle) && nodes[it].enabled }) return null
                val label = contents.singleOrNull { it.hasId("alarm_list_alarm_name") }?.text
                if (label != expected.label || nodes[checked].description?.startsWith("$label, ") != true) return null
                val time = contents.singleOrNull { it.hasId("alarm_item_time") }?.text ?: return null
                if (parseTime(time) != expected.time) return null
                val date = contents.singleOrNull { it.hasId("alarm_list_alert_date") }
                if (expected.days.isNotEmpty()) {
                    val dots = contents.filter { it.resourceId?.startsWith("${ClockApp.SAMSUNG}:id/dot_") == true }
                    if (date != null || dots.size != expected.days.size || expected.days.any { day -> dots.none { it.hasId("dot_${day.name.lowercase()}") } }) return null
                } else if (date == null || expected.rings == null || ringDate(date, today) != expected.rings) {
                    return null
                }
            } else if (card(item.description ?: return null, contents, today, {}, expected.on) != expected) {
                return null
            }
            val buttons = outside.filter { nodes[it].text == "Delete" || nodes[it].description == "Delete" }.mapNotNull { index ->
                ancestors(index).firstOrNull { it in outside && nodes[it].clickable && nodes[it].enabled }
            }.distinct()
            return buttons.singleOrNull()?.let { nodes[it].bounds }
        }

        fun selecting(screen: UiDump) = screen.complete && screen.nodes.any { it.packageName == ClockApp.SAMSUNG && it.hasId("action_mode_bar") }

        /**
         * One window of the alarm list, or null with the reason, a fixed word, given to [rejected]: a read that is not a
         * window of the list, or a row or card that the reader does not know, is never read as a shorter list.
         */
        fun read(screen: UiDump, today: LocalDate, rejected: (String) -> Unit = {}): PhoneAlarmPage? {
            fun reject(step: String): PhoneAlarmPage? {
                rejected(step)
                return null
            }
            if (selecting(screen)) return reject("selection mode")
            if (!screen.complete) return reject("cut dump")
            if (screen.nodes.firstOrNull()?.packageName != ClockApp.SAMSUNG) return reject("other window")
            val nodes = screen.nodes
            val list = nodes.indices.singleOrNull { nodes[it].hasId("alarm_list") } ?: return reject("list node")
            val bounds = nodes[list].bounds ?: return reject("list bounds")
            fun ancestors(index: Int) = generateSequence(index) { nodes[it].parent }
            if (nodes.indices.any { nodes[it].packageName != ClockApp.SAMSUNG && list in ancestors(it) }) return reject("foreign node")
            val roots = nodes.indices.filter { nodes[it].hasId("alarm_list_cardView") }
            if (roots.isEmpty()) return reject("no card")
            if (roots.any { list !in ancestors(it) }) return reject("card outside list")
            val rows = nodes.indices.filter { nodes[it].parent == list }
            // A row whose card scrolled almost out of the window keeps only its empty wrapper at the list's edge; any other row
            // without exactly one card is unknown.
            val empty = { row: Int -> roots.none { row in ancestors(it) } && nodes.indices.none { it != row && row in ancestors(it) } }
            val cutTop = rows.firstOrNull()?.let { empty(it) && nodes[it].bounds?.top == bounds.top && nodes[it].bounds != UiBounds(0, 0, 0, 0) } == true
            val cutBottom = rows.size > 1 && rows.last().let { empty(it) && nodes[it].bounds?.bottom == bounds.bottom && nodes[it].bounds != UiBounds(0, 0, 0, 0) }
            val edges = listOfNotNull(rows.firstOrNull()?.takeIf { cutTop }, rows.lastOrNull()?.takeIf { cutBottom })
            rows.firstOrNull { row -> row !in edges && roots.count { row in ancestors(it) } != 1 }?.let { row ->
                // Fixed words only: the row's place, class and the view IDs of its nodes, never a text.
                val ids = nodes.indices.filter { row in ancestors(it) }.mapNotNull { nodes[it].resourceId?.substringAfter(":id/") }.distinct().sorted()
                return reject(
                    "row without one card: row ${rows.indexOf(row) + 1} of ${rows.size}, ${roots.count { row in ancestors(it) }} cards, " +
                        "${nodes[row].className}, bounds ${if (nodes[row].bounds == UiBounds(0, 0, 0, 0)) "zero" else "shown"}, ids ${ids.joinToString("+").ifEmpty { "none" }}",
                )
            }
            val targets = mutableListOf<UiBounds>()
            val switches = mutableListOf<UiBounds?>()
            val zero = roots.indices.filter { index ->
                nodes.indices.firstOrNull { roots[index] in ancestors(it) && nodes[it].hasId("alarm_list_item") }?.let { nodes[it].bounds } == UiBounds(0, 0, 0, 0)
            }
            val cards = roots.mapIndexed { index, root ->
                val contents = nodes.indices.filter { root in ancestors(it) }.map(nodes::get)
                val item = contents.singleOrNull { it.hasId("alarm_list_item") } ?: return reject("item node")
                val target = item.bounds ?: return reject("item bounds")
                targets += target
                switches += contents.singleOrNull { it.hasId("alarm_onoff_switch") && it.clickable && it.enabled }?.bounds
                val summary = item.description?.takeIf(String::isNotBlank) ?: return reject("item summary")
                if (target == UiBounds(0, 0, 0, 0)) return@mapIndexed Row(summary, null)
                if (target.top < bounds.top || target.bottom > bounds.bottom || target.bottom <= target.top || target.right <= target.left) return reject("card bounds")
                if (nodes[list].scrollable && (target.top == bounds.top || target.bottom == bounds.bottom)) {
                    // Only the window's first and last visible rows may be cut; a row without bounds is beyond the window.
                    val visible = roots.indices - zero.toSet()
                    if (index != visible.first() && index != visible.last()) return reject("cut card inside: row ${index + 1} of ${roots.size}")
                    Row(summary, card(summary, contents, today, {}))
                } else {
                    Row(summary, card(summary, contents, today, rejected) ?: return null)
                }
            }
            // The expanded app bar can hide rows even when the RecyclerView itself does not scroll.
            return PhoneAlarmPage(cards, bounds, nodes[list].scrollable || cards.any { it.card == null } || cutTop || cutBottom, targets, switches, cutTop, cutBottom)
        }

        private val timePattern = Regex("""([01]?\d|2[0-3]):([0-5]\d)""")
        private val spokenTime = Regex("""^(\d{1,2})\s*(?:hours?|h),?\s*(\d{1,2})\s*(?:minutes?|min|m),\s*""")
        private val numericTime = Regex("""^[\p{Cf}\s]*(\d{1,2})[\p{Cf}\s]*[.,:]?[\p{Cf}\s]*(\d{2})[\p{Cf}\s]*,\s*""")
        private fun parseTime(value: String): LocalTime? {
            val match = timePattern.matchEntire(value.trim().trim('\u200e', '\u200f')) ?: return null
            return LocalTime.of(match.groupValues[1].toInt(), match.groupValues[2].toInt())
        }
        private val week = DayOfWeek.entries.associateBy { "Every " + it.getDisplayName(TextStyle.FULL, Locale.ENGLISH) }

        private fun ringDate(date: UiNode, today: LocalDate): LocalDate? {
            val spoken = date.description?.trimEnd(' ', ',') ?: return null
            if (spoken.count { it == ',' } == 2) {
                val day = listOf("EEEE, MMMM d, uuuu", "EEEE, d MMMM, uuuu").firstNotNullOfOrNull {
                    runCatching { LocalDate.parse(spoken, DateTimeFormatter.ofPattern(it, Locale.ENGLISH)) }.getOrNull()
                } ?: return null
                return day.takeIf { it >= today && matchesDate(date, it, true) }
            }
            val full = spoken.substringAfter(", ")
            val monthDay = listOf("d MMMM", "MMMM d").firstNotNullOfOrNull {
                runCatching { MonthDay.parse(full, DateTimeFormatter.ofPattern(it, Locale.ENGLISH)) }.getOrNull()
            } ?: return null
            return (today.year..today.year + 1).filter(monthDay::isValidYear).map(monthDay::atYear).filter {
                it >= today && it < today.plusYears(1)
            }.singleOrNull { candidate ->
                val relative = if (candidate == today) "Today" else "Tomorrow"
                val weekday = candidate.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
                val prefix = spoken.substringBefore(", ")
                fun matches(text: String?, vararg patterns: String) = patterns.any { text == candidate.format(DateTimeFormatter.ofPattern(it, Locale.ENGLISH)) }
                (prefix == weekday || (candidate <= today.plusDays(1) && prefix == relative)) && matches(date.text, "EEE, d MMM", "EEE, MMM d")
            }
        }

        private fun card(description: String, contents: List<UiNode>, today: LocalDate, rejected: (String) -> Unit, selectedState: Boolean? = null): PhoneAlarm? {
            fun reject(step: String): PhoneAlarm? {
                rejected(step)
                return null
            }
            val time = contents.singleOrNull { it.hasId("alarm_item_time") }?.text?.trim() ?: return reject("time node")
            val at = parseTime(time) ?: return reject("time format")
            val on = contents.singleOrNull { it.hasId("alarm_onoff_switch") }?.checked ?: selectedState ?: return reject("switch node")
            val labels = contents.filter { it.hasId("alarm_name") || it.hasId("alarm_item_name") || it.hasId("alarm_list_name") || it.hasId("alarm_list_alarm_name") }
            if (labels.size > 1) return reject("label nodes")
            val label = labels.firstOrNull()?.text.orEmpty()
            val labelled = label.isNotEmpty() && description.startsWith("$label, ")
            val summary = if (labelled) description.removePrefix("$label, ") else description
            val body = if (selectedState != null && summary.endsWith(", Selected")) {
                summary.removeSuffix(", Selected")
            } else {
                val edit = ", Double tap to edit."
                if (!summary.trimEnd().endsWith(edit)) return reject("summary edit action")
                val state = summary.trimEnd().removeSuffix(edit)
                if (!state.substringAfterLast(',').trim().equals(if (on) "On" else "Off", ignoreCase = true)) return reject("summary state")
                state.substringBeforeLast(',').trimEnd()
            }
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
                else -> return reject("label place")
            }
            val date = contents.singleOrNull { it.hasId("alarm_list_alert_date") }
            if (date != null) {
                val spoken = date.description?.trimEnd(' ', ',') ?: return reject("missing date summary")
                if (spoken != schedule) return reject("date summary")
                val day = ringDate(date, today) ?: return reject("date cross-check")
                return PhoneAlarm(at, label, rings = day, on = on)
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

/** How recovery leaves Samsung Clock's editor, its date picker or its dialog of unsaved changes ([PhoneAlarmPage.exit]). */
internal sealed interface EditorExit {
    /** Press [button]; [verified] says that the interrupted operation's own editor was checked. */
    data class Press(val button: UiBounds, val verified: Boolean) : EditorExit

    /** The editor of an alarm that no interrupted operation names, or one that recovery cannot close: only a person may. */
    data object Foreign : EditorExit
}
