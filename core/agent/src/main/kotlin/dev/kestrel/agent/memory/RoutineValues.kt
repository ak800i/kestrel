package dev.kestrel.agent.memory

import dev.kestrel.agent.tools.Tools
import dev.kestrel.commands.SaidValues
import dev.kestrel.commands.phone.PhoneNumbers
import dev.kestrel.commands.text.Normalizer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Whether a routine may use a value that a step of it holds (spec 11.9, 1.4.1). A recorded step does not say where its
 * value came from: the owner may have said it, or the run may have read it on a screen or in a data tool's result, and
 * then it can be another one today. So a value counts only when the words of the phrasing, which the owner says each time,
 * hold it in some form, when a slot fills it, or when it is a fixed part of an app or of Kestrel. This is decided from the
 * stored routine alone, so it holds for a routine of any version, and what it cannot tell, the agent does.
 */
internal object RoutineValues {
    /**
     * The tools that no routine repeats: what a reading tool finds reaches nobody in a replay, so nothing could follow from
     * it as it did in the recorded task, and a call of the others names something by a number or a date of that day. Only
     * `find_contact` stays, because a task looks up the person that the owner named; a number that it found is checked where
     * a later step uses it.
     */
    val UNREPEATABLE: Set<String> = Tools.NOT_IN_ROUTINES + setOf(
        Tools.FIND_MEDIA, Tools.LIST_EVENTS, Tools.LIST_NOTIFICATIONS, Tools.LIST_SMS, Tools.LIST_CALLS, Tools.GET_LOCATION, Tools.LIST_ALARMS,
        Tools.SHARE_MEDIA, Tools.CREATE_EVENT, Tools.DELETE_CONTACT, Tools.REPEAT,
    )

    /** The index of the first of [steps] with a value that nothing establishes when the owner says [phrasing], or null. */
    fun unestablished(steps: List<RoutineStep>, phrasing: String): Int? {
        val said = Said(phrasing.replace(MARKER, " "))
        return steps.indexOfFirst { !established(it, said) }.takeIf { it >= 0 }
    }

    // A tool that is not named here is one whose values Kestrel cannot tell.
    private fun established(step: RoutineStep, said: Said): Boolean = when (step.tool) {
        Tools.HOME, Tools.BACK, Tools.WAIT, Tools.SCROLL, Tools.SWIPE, Tools.OPEN_APP, Tools.OPEN_SETTINGS, Tools.MEDIA_CONTROL -> true
        Tools.TAP, Tools.LONG_PRESS -> target(step, said)
        Tools.TYPE_TEXT -> said.holds(step.text ?: step.value("text"))
        Tools.SET_SLIDER -> step.value("percent")?.let(said::percent) != false
        Tools.SET_TIMER -> step.value("seconds")?.let(said::duration) != false && said.holds(step.value("label"))
        Tools.SET_ALARM -> said.time(step.value("hour"), step.value("minute")) && said.day(step.value("date")) && said.days(step.values("days")) && said.holds(step.value("label"))
        Tools.COMPOSE_SMS -> said.holds(step.value("number")) && said.holds(step.value("text"))
        Tools.FIND_CONTACT -> said.holds(step.value("name"))
        Tools.ADD_CONTACT -> said.holds(step.value("name")) && said.holds(step.value("number"))
        Tools.NAVIGATE -> step.value("to") in HOMES || said.holds(step.value("to"))
        Tools.OPEN_URL -> said.link(step.value("url"))
        Tools.OPEN_DEEP_LINK -> said.link(step.value("uri"))
        else -> false
    }

    // An element is a fixed part of its app when it stands outside every list under an ID of its own, which the recorded
    // screen tells ([dev.kestrel.screen.model.Signature]), or on Android's own pages. Anything else, such as a chat's row or
    // a calendar's event, is what the app showed that day, unless the owner named it or its words are a common control's.
    private fun target(step: RoutineStep, said: Said): Boolean {
        if (step.labelSlot != null) return true
        val key = Key.of(step.key)
        if ((step.packageName ?: key?.packageName) in ANDROID) return true
        if (key != null && key.viewId.isNotEmpty() && step.before?.parts.orEmpty().any { it.viewId == key.viewId }) return true
        val label = Normalizer.words(key?.label ?: step.label ?: step.key.orEmpty())
        return label.isNotEmpty() && key?.lookAlike != true && label.all { it in CONTROLS || said.holds(it) }
    }

    // An element's key ([dev.kestrel.screen.model.ScreenElement]): "package|viewId|label|class|position", with "~n" after a look-alike.
    private class Key(val packageName: String, val viewId: String, val label: String, val lookAlike: Boolean) {
        companion object {
            fun of(key: String?): Key? {
                val parts = key?.split('|')?.takeIf { it.size >= 5 } ?: return null
                return Key(parts[0], parts[1], parts.subList(2, parts.size - 2).joinToString("|"), lookAlike = parts.last() != "0")
            }
        }
    }

    /** The words of a request, without its slots. */
    private class Said(text: String) {
        private val words = Normalizer.words(text).toSet()
        private val values = SaidValues(text)
        private val numbers = PhoneNumbers.numbers(text)

        /** Whether the words hold every word and number of [value], which without its slots may hold none. */
        fun holds(value: String?): Boolean {
            val fixed = value.orEmpty().replace(MARKER, " ")
            val long = PhoneNumbers.numbers(fixed)
            if (long.isNotEmpty()) return long.all { number -> numbers.any { PhoneNumbers.sameWhole(number, it) } } && Normalizer.words(fixed).none { it.any(Char::isLetter) && it !in words }
            return Normalizer.words(fixed).all { it in words || it.toIntOrNull()?.let(values.numbers::contains) == true }
        }

        fun percent(value: String): Boolean {
            val percent = number(value) ?: return holds(value)
            return percent in values.numbers || PERCENTS[percent].orEmpty().any { it in words }
        }

        fun duration(value: String): Boolean = number(value)?.let { it in values.durations } ?: holds(value)

        fun time(hour: String?, minute: String?): Boolean {
            val hours = hour?.let { number(it) ?: return holds(it) && holds(minute) }
            val minutes = minute?.let { number(it) ?: return holds(it) && holds(hour) }
            return values.times.any { it.hour == hours && it.minute == minutes }
        }

        // A date is never his, because he says it anew each time: only the words that move with the day are.
        fun day(date: String?): Boolean = when (val day = date?.trim()?.lowercase()) {
            null -> true
            "today" -> "today" in words || "tonight" in words
            "tomorrow" -> day in words
            else -> day.replace(MARKER, "").isBlank()
        }

        fun days(days: List<String>): Boolean = days.all { day ->
            val name = day.lowercase()
            name in words || "${name}s" in words || "daily" in words || "everyday" in words || ("every" in words && "day" in words) ||
                (if (name in WEEKEND) "weekend" in words || "weekends" in words else "weekdays" in words || "weekday" in words)
        }

        /** A link's words but its scheme, its fields' names and the parts of a host that every site has. */
        fun link(uri: String?): Boolean =
            Normalizer.words(uri.orEmpty().substringAfter(':').replace(FIELD, " ").replace(HOST_PARTS, " ").replace(NOWHERE, " ").replace(MARKER, " ")).joinToString(" ").let(::holds)

        private fun number(value: String): Int? = value.trim().toIntOrNull()
    }

    private fun RoutineStep.value(name: String): String? = (arguments?.get(name) as? JsonPrimitive)?.contentOrNull

    private fun RoutineStep.values(name: String): List<String> = (arguments?.get(name) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    private val MARKER = Regex("""\{[a-z][a-z0-9_]*\}""")
    private val FIELD = Regex("[?&][A-Za-z0-9_.-]+=")
    private val HOST_PARTS = Regex("""\b(?:www\.|\.(?:com|org|net|io|app|rs|co|uk|de|eu)\b)""", RegexOption.IGNORE_CASE)

    // The point of a "geo:0,0?q=…" link, which names no place.
    private val NOWHERE = Regex("^0,0")
    private val HOMES = setOf("home", "work")
    private val WEEKEND = setOf("saturday", "sunday")
    private val PERCENTS = mapOf(
        0 to setOf("zero", "off", "min", "minimum", "lowest", "mute"), 50 to setOf("half", "middle"), 100 to setOf("max", "maximum", "full", "fully", "highest"),
    )

    // Android's pages, whose rows and tiles are its own.
    private val ANDROID = setOf("com.android.settings", "com.android.systemui")

    // Words of controls that mean the same in every app, and of a switch's state.
    private val CONTROLS = setOf(
        "send", "save", "done", "ok", "next", "close", "back", "navigate", "up", "search", "menu", "more", "options", "add", "new", "create", "compose", "play", "pause",
        "start", "on", "off",
    )
}
