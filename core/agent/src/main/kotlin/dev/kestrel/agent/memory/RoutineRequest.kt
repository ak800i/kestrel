package dev.kestrel.agent.memory

import dev.kestrel.agent.tools.Tools
import dev.kestrel.commands.SaidValues
import dev.kestrel.commands.phone.PhoneNumbers
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Whether a routine's steps do what a request says, no less and no more (spec 11.9, 1.4.1), decided from the stored steps
 * and the request alone, so that it holds for a routine of any version. Two directions:
 *
 * - every value of a step is said by the request, is filled by a slot, or is a fixed part of an app or of Kestrel. A
 *   recorded step does not say where its value came from, and what the run read on a screen or in a tool's result can be
 *   another value today;
 * - every word of the request is used by a value, a slot or the action of a step, or is a [FILLERS] word. A word that is
 *   left, such as "before", "first" or "office", asks for something that no step does.
 *
 * What fails either way, the agent does.
 */
internal object RoutineRequest {
    /**
     * The tools that no routine repeats: what a reading tool finds reaches nobody in a replay, so nothing could follow from
     * it as it did in the recorded task, and a call of the others names something by a number or a date of that day. Only
     * `find_contact` stays, because a task looks up the person that the owner named.
     */
    val UNREPEATABLE: Set<String> = Tools.NOT_IN_ROUTINES + setOf(
        Tools.FIND_MEDIA, Tools.LIST_EVENTS, Tools.LIST_NOTIFICATIONS, Tools.LIST_SMS, Tools.LIST_CALLS, Tools.GET_LOCATION, Tools.LIST_ALARMS,
        Tools.SHARE_MEDIA, Tools.CREATE_EVENT, Tools.DELETE_CONTACT, Tools.REPEAT, Tools.WAIT_FOR_NOTIFICATION, Tools.WAIT_FOR_SCREEN,
    )

    /** Whether [steps] carry out [said]: the owner's request, or a phrasing, with a `{slot}` marker for each slot's value. */
    fun carriedOut(steps: List<RoutineStep>, said: String): Boolean {
        val slots = MARKER.findAll(said).map { it.value }.toSet()
        val request = Request(said.replace(MARKER, " "))
        return slots.all { slot -> steps.any { it.uses(slot) } } && steps.all { carriedOut(it, request) } && request.explained()
    }

    /** Whether [said] asks to toggle something, so that a tap on a switch presses whatever its state is. */
    fun toggles(said: String): Boolean = Request(said.replace(MARKER, " ")).toggles

    /** Whether [label] names a control, which each row of a list can have, and not what the element stands for. */
    fun namesAControl(label: String): Boolean = SaidValues.words(label).all { it in FIXED_CONTROLS || it in ROW_CONTROLS }

    private fun RoutineStep.uses(slot: String): Boolean =
        "{$labelSlot}" == slot || "{$titleSlot}" == slot || text?.contains(slot) == true || arguments?.values.orEmpty().any { it is JsonPrimitive && slot in it.content }

    // A tool that is not named here is one whose values Kestrel cannot tell.
    private fun carriedOut(step: RoutineStep, request: Request): Boolean {
        val key = Key.of(step.key)
        // The recorded element had others like it, so its key names a place among them and no element.
        if (step.labelSlot == null && key?.lookAlike == true) return false
        val packageName = step.packageName ?: key?.packageName
        request.explain(packageName.orEmpty().split('.').toSet() - COMMON_PACKAGE_WORDS)
        VERBS[step.tool]?.let(request::explain)
        return when (step.tool) {
            Tools.HOME, Tools.BACK, Tools.WAIT, Tools.SCROLL, Tools.SWIPE -> true
            Tools.OPEN_APP -> request.names(step.value("name"))
            Tools.OPEN_SETTINGS -> true.also { request.mentions(step.value("page")) }
            Tools.MEDIA_CONTROL -> true.also { MEDIA[step.value("action")]?.let(request::explain) }
            Tools.TAP -> element(step, key, request) && switched(step, request)
            Tools.LONG_PRESS -> element(step, key, request)
            Tools.SET_SLIDER -> element(step, key, request) && request.percent(step.value("percent"))
            Tools.TYPE_TEXT -> request.holds(step.text ?: step.value("text"))
            Tools.SET_TIMER -> request.duration(step.value("seconds")) && request.holds(step.value("label"))
            Tools.SET_ALARM -> request.time(step.value("hour"), step.value("minute")) && request.day(step.value("date"), step.values("days")) && request.holds(step.value("label"))
            Tools.COMPOSE_SMS -> request.holds(step.value("number")) && request.holds(step.value("text"))
            // A wait repeats only a time that the owner's own words hold (spec 11.9).
            Tools.WAIT_FOR_TIME -> step.value("clock")?.split(':')?.let { (hour, minute) -> request.time(hour, minute) } ?: request.duration(step.value("seconds"))
            Tools.FIND_CONTACT -> request.holds(step.value("name"))
            Tools.ADD_CONTACT -> request.holds(step.value("name")) && request.holds(step.value("number"))
            Tools.NAVIGATE -> {
                request.mentions(step.value("app"))
                request.mentions(step.value("mode"))
                HOMES[step.value("to")]?.let(request::any) ?: request.holds(step.value("to"))
            }
            Tools.OPEN_URL -> request.link(step.value("url")).also { request.mentions(step.value("browser")) }
            Tools.OPEN_DEEP_LINK -> request.link(step.value("uri")) && request.names(step.value("app"))
            else -> false
        }
    }

    // An element is a fixed part of its app when it stands outside every list under an ID of its own, which the recorded
    // screen tells ([dev.kestrel.screen.model.Signature]), or when its label is a common control's. Anything else, such as a
    // chat's row, is what the app showed that day, unless the request says its label. The replay then checks that the
    // element is unique on its screen.
    private fun element(step: RoutineStep, key: Key?, request: Request): Boolean {
        if (step.labelSlot != null) return true
        val label = (key?.label ?: step.label ?: step.key)?.let(SwitchStates::name)
        if (key != null && key.viewId.isNotEmpty() && step.before?.parts.orEmpty().any { it.viewId == key.viewId }) return true.also { request.mentions(label) }
        return !label.isNullOrBlank() && request.names(label, FIXED_CONTROLS)
    }

    // The state that the tap led to is a value as every other: a request that says "on" or "off" means that one. A switch
    // without it, as an earlier version recorded, can only be toggled.
    private fun switched(step: RoutineStep, request: Request): Boolean = when {
        request.toggles -> true
        step.switchedTo == null -> !SwitchStates.switches(step.className)
        else -> request.states.all { it == step.switchedTo }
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

    /** The words of a request outside its slots; each check that finds a value in them explains the words that say it. */
    private class Request(text: String) {
        private val values = SaidValues(text)
        private val words = values.words
        private val phones = PhoneNumbers.numbers(text)
        private val explained = mutableSetOf<Int>()

        /** The states that the request asks for: "on" only as part of "turn on", because it is also a place's word. */
        val states: Set<Boolean> = buildSet {
            if (words.any { it in TURNS_OFF }) add(false)
            if (words.any { it in TURNS_ON }) add(true)
            if (words.indices.any { at -> words[at] == "on" && (words.getOrNull(at - 1) in TURNS || words.drop(at + 1).all { it in FILLERS }) }) add(true)
        }
        val toggles: Boolean = "toggle" in words && states.isEmpty()

        fun explained(): Boolean = words.indices.all { it in explained || words[it] in FILLERS }

        fun explain(used: Set<String>) {
            words.indices.filterTo(explained) { words[it] in used }
        }

        /** Whether the request says one of [used]. */
        fun any(used: Set<String>): Boolean = words.any { it in used }.also { explain(used) }

        /** Whether the request holds every word and number of [value]; what a slot fills in it needs no word. */
        fun holds(value: String?): Boolean {
            val fixed = value.orEmpty().replace(MARKER, " ")
            val long = PhoneNumbers.numbers(fixed)
            if (long.isEmpty()) return SaidValues.words(fixed).all(::word)
            return long.all(::phone) && SaidValues.words(fixed).filter { word -> word.any(Char::isLetter) }.all(::word)
        }

        private fun word(word: String): Boolean {
            val number = word.toIntOrNull()
            return any(setOf(word)) || values.numbers.filter { it.value == number }.onEach { explained += it.words }.isNotEmpty()
        }

        private fun phone(number: String): Boolean {
            val said = phones.filter { PhoneNumbers.sameWhole(number, it) }.map { it.removePrefix("+") }
            for (from in words.indices) {
                for (to in from + 1..words.size) if (words.subList(from, to).joinToString("") in said) explained += from until to
            }
            return said.isNotEmpty()
        }

        /** Whether the request says every word of [name], a control or a page, in one of the [NAMES] of its function, but for the [unsaid] words. */
        fun names(name: String?, unsaid: Set<String> = emptySet()): Boolean = SaidValues.words(name.orEmpty()).map { any(namesOf(it)) || it in unsaid }.all { it }

        /** The words of [name], a fixed part, that the request says are explained by it. */
        fun mentions(name: String?) = SaidValues.words(name.orEmpty()).forEach { explain(namesOf(it)) }

        private fun namesOf(word: String): Set<String> = NAMES.filter { word in it }.flatten().toSet() + word

        fun percent(value: String?): Boolean {
            val percent = value?.toIntOrNull() ?: return holds(value)
            return holds(value) || any(PERCENTS[percent].orEmpty())
        }

        fun duration(value: String?): Boolean {
            val seconds = value?.toIntOrNull() ?: return holds(value)
            return said(values.durations.filter { it.value == seconds })
        }

        fun time(hour: String?, minute: String?): Boolean {
            if (hour?.toIntOrNull() == null || minute?.toIntOrNull() == null) return holds(hour) && holds(minute)
            return said(values.times.filter { it.value.hour == hour.toInt() && it.value.minute == minute.toInt() })
        }

        private fun said(found: List<SaidValues.Said<*>>): Boolean = found.onEach { explained += it.words }.isNotEmpty()

        // A date is never his, because he says it anew each time: only the words that move with the day are.
        fun day(date: String?, days: List<String>): Boolean = saidDays() == days.map(String::lowercase).toSet() && when (val day = date?.trim()?.lowercase()) {
            null -> true
            "today" -> any(TODAY)
            "tomorrow" -> any(TOMORROW)
            else -> day.replace(MARKER, "").isBlank()
        }

        // The days on which the request says that something repeats. A collective word is its whole set and nothing less.
        private fun saidDays(): Set<String> = buildSet {
            for (at in words.indices) {
                val day = dayAt(at)
                val end = if (words.getOrNull(at + 1) in RANGE) dayAt(at + 2) else null
                val every = words.getOrNull(at - 1) == "every"
                when {
                    day != null -> {
                        addAll(if (end != null && end > day) Tools.DAYS.subList(day, end + 1) else listOf(Tools.DAYS[day]))
                        if (every) explained += at - 1
                        if (end != null) explained += at + 1
                    }
                    words[at] in COLLECTIVE -> addAll(COLLECTIVE.getValue(words[at]))
                    every && words[at] == "day" -> addAll(Tools.DAYS).also { explained += at - 1 }
                    else -> continue
                }
                explained += at
            }
        }

        private fun dayAt(at: Int): Int? = words.getOrNull(at)?.let { word -> Tools.DAYS.indexOfFirst { word == it || word == "${it}s" }.takeIf { it >= 0 } }

        /** A link's words but its scheme, its fields' names and the parts of a host that every site has. */
        fun link(uri: String?): Boolean = holds(uri.orEmpty().substringAfter(':').replace(FIELD, " ").replace(HOST_PARTS, " ").replace(NOWHERE, " "))
    }

    private fun RoutineStep.value(name: String): String? = (arguments?.get(name) as? JsonPrimitive)?.contentOrNull

    private fun RoutineStep.values(name: String): List<String> = (arguments?.get(name) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    private val MARKER = Regex("""\{[a-z][a-z0-9_]*\}""")
    private val FIELD = Regex("[?&][A-Za-z0-9_.-]+=")
    private val HOST_PARTS = Regex("""\b(?:www\.|\.(?:com|org|net|io|app|rs|co|uk|de|eu)\b)""", RegexOption.IGNORE_CASE)

    // The point of a "geo:0,0?q=…" link, which names no place.
    private val NOWHERE = Regex("^0,0")
    private val COMMON_PACKAGE_WORDS = setOf("com", "org", "net", "io", "dev", "android", "google", "apps", "app")

    private fun set(words: String): Set<String> = words.split(' ').toSet()

    // Every word below is folded, as the request's are. The Serbian ones cover what the owner types.

    /** Words that ask for nothing by themselves. None of them points at something ("it", "this") or limits ("not", "only"). */
    private val FILLERS = set(
        "a an the i im my me you please can could will would want to for at on in of with and that now just hey ok kestrel " +
            "molim te mi se na u za da je li mozes hocu zelim sad sada",
    )

    private val TURNS = set("turn switch turned switched set")
    private val TURNS_ON = set("enable check upali ukljuci")
    private val TURNS_OFF = set("off disable uncheck ugasi iskljuci")

    private val MESSAGE = set("send text message write type tell saying posalji poruku poruka napisi pisi javi reci")

    /** The words by which people ask for each tool's action. */
    private val VERBS = mapOf(
        Tools.OPEN_APP to set("open launch start run go show app application otvori pokreni upali aplikaciju"),
        Tools.OPEN_SETTINGS to set("open show go settings page otvori prikazi pokazi podesavanja"),
        Tools.TAP to set(
            "open tap press click touch select choose show go turn switch toggle enable disable check uncheck set on off button tab page screen chat chats conversation " +
                "otvori pritisni dodirni izaberi prikazi pokazi idi upali ugasi ukljuci iskljuci dugme stranu cet razgovor",
        ),
        Tools.LONG_PRESS to set("long press hold touch drzi pritisni"),
        Tools.TYPE_TEXT to MESSAGE + set("enter search find look up upisi trazi potrazi nadji"),
        Tools.SCROLL to set("scroll up down"),
        Tools.SWIPE to set("swipe left right up down"),
        Tools.WAIT to set("wait"),
        Tools.WAIT_FOR_TIME to set("wait until till then after sacekaj cekaj pricekaj do onda posle"),
        Tools.SET_SLIDER to set("set turn change adjust put up down percent slider postavi stavi podesi smanji pojacaj posto"),
        Tools.SET_ALARM to set("set alarm wake up get create add make postavi stavi namesti navij alarm budilnik probudi"),
        Tools.SET_TIMER to set("set start timer time create make countdown postavi stavi namesti pokreni tajmer"),
        Tools.COMPOSE_SMS to MESSAGE + "sms",
        Tools.FIND_CONTACT to set("find look up contact number nadji kontakt broj"),
        Tools.ADD_CONTACT to set("add save create new contact number dodaj sacuvaj kontakt broj"),
        Tools.NAVIGATE to set("navigate drive take go directions route navigation vozi odvedi navigacija"),
        Tools.OPEN_URL to set("open show go search look up web website site page link browser otvori prikazi pokazi trazi potrazi sajt stranicu"),
        Tools.OPEN_DEEP_LINK to set("open show go search find look up map maps link otvori prikazi pokazi trazi potrazi nadji mapi mapu"),
    )

    private val MUSIC = set("music song track playback muziku muzika pesmu pesma")
    private val MEDIA = mapOf(
        "play" to MUSIC + set("play resume continue start pusti nastavi"),
        "pause" to MUSIC + set("pause stop pauziraj zaustavi"),
        "next" to MUSIC + set("next skip play sledeca sledecu preskoci pusti"),
        "previous" to MUSIC + set("previous back play go prethodna prethodnu pusti vrati"),
    )

    /** The names of one function of the phone in the owner's words and on the screens of Android and its apps. */
    private val NAMES = listOf(
        "flashlight torch lampa lampu baterijsku", "dark tamni tamna tamnu", "theme mode tema temu rezim", "wifi wi fi", "airplane aeroplane flight avionski",
        "brightness osvetljenje osvetljenost", "volume sound zvuk jacina jacinu", "location gps lokacija lokaciju", "mobile cellular mobilni mobilne", "data podaci podatke",
        "battery baterija bateriju", "saver saving stednja stednju", "notification notifications obavestenja", "camera kamera kameru", "calculator kalkulator",
        "display screen ekran", "settings podesavanja",
    ).map(::set)

    private val HOMES = mapOf("home" to set("home house kuci kuca kucu"), "work" to set("work posao posla"))
    private val PERCENTS = mapOf(
        0 to set("zero off min minimum lowest mute najmanje"), 50 to set("half middle pola"), 100 to set("max maximum full highest maksimum najvise"),
    )
    private val TODAY = set("today tonight danas veceras")
    private val TOMORROW = set("tomorrow sutra")
    private val RANGE = set("to through till until")
    private val COLLECTIVE = mapOf(
        "weekdays" to Tools.DAYS.take(5), "weekday" to Tools.DAYS.take(5), "weekend" to Tools.DAYS.drop(5), "weekends" to Tools.DAYS.drop(5),
        "daily" to Tools.DAYS, "everyday" to Tools.DAYS,
    )

    // Words of controls that mean the same in every app, which a task presses without being told, and of a switch's state.
    private val FIXED_CONTROLS = set("send save done ok next close back navigate up search menu more options add new create compose play pause start on off")

    // Words of controls that a request can name and that a list's rows can each have.
    private val ROW_CONTROLS = set("delete remove edit reply share call like archive open join select mute obrisi ukloni izmeni odgovori podeli pozovi arhiviraj otvori")
}
