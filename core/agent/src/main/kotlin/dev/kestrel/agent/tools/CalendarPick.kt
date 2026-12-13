package dev.kestrel.agent.tools

import dev.kestrel.agent.port.CalendarInfo
import dev.kestrel.agent.port.DataLine
import dev.kestrel.commands.text.NamePick
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.commands.text.Pick

/**
 * `list_events`' `calendar` (spec 11.5, plan 9A): the calendars that the model named. The model can name only what it
 * saw, so the name is compared with each calendar's name and account as the calendars' line showed them, which the
 * redaction made, so that an account that it replaced is its placeholder; never with the raw texts. First the name or
 * account that is the name, as the launcher's matcher normalizes both, then the launcher's matcher over the names.
 */
object CalendarPick {
    /**
     * The ids of the [calendars] that [asked] names, where [shown] gives a line's values as the request showed them; every
     * calendar with that name or account counts. Null when none fits or several names could.
     */
    fun ids(asked: String, calendars: List<CalendarInfo>, shown: (DataLine) -> List<String>): Set<Long>? {
        val line = CalendarInfo.line(calendars) ?: return null
        val each = shown(line).chunked(CalendarInfo.FIELDS_EACH)
        val names = each.map { Normalizer.normalize(it[0]) }
        val accounts = each.map { Normalizer.normalize(it[1]) }
        val key = Normalizer.normalize(asked)
        if (key.isEmpty()) return null
        val named = calendars.indices.filter { key == names[it] || key == accounts[it] }
        if (named.isNotEmpty()) return named.map { calendars[it].id }.toSet()
        // The matcher compares distinct names, so that two calendars with the same name are one choice, not "Which one?".
        val distinct = each.map { it[0] }.distinctBy { Normalizer.normalize(it) }
        val picked = (NamePick.pick(asked, distinct, { it }, { false }) as? Pick.One)?.item ?: return null
        val name = Normalizer.normalize(picked)
        return calendars.indices.filter { names[it] == name }.map { calendars[it].id }.toSet()
    }
}
