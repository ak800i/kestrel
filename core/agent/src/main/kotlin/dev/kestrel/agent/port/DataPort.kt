package dev.kestrel.agent.port

import dev.kestrel.agent.ModelUsage
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * The data tools (design D12 of sub-project 5). `:core:datatools`' `AndroidDataPort` (plan 5B) implements it; the tests
 * use the fixtures' `FakeData`. Field values are untrusted and come unquoted and unredacted: `:core:agent` redacts and
 * quotes them (design D3, D17).
 */
interface DataPort {
    suspend fun findContact(name: String): DataResult

    suspend fun findMedia(from: LocalDate, until: LocalDate, kinds: MediaKinds): DataResult

    /** Shares the task's media items ([items] are item numbers such as `m1`) with [packageName]. */
    suspend fun shareMedia(packageName: String, items: List<String>): DataResult

    /**
     * The events of the visible calendars that cover the local days [from] to [to], in time order, [EVENTS_PAGE] a page,
     * from one read of the calendar provider's instances: the first line names every calendar with events in those days
     * ([CalendarInfo.line]), [calendars] narrows the events to the calendars that it picks from them, or fails with
     * [CalendarFilter.failed] when it picks none, and [page] counts from 1 (spec 11.5, plan 9A).
     */
    suspend fun listEvents(from: LocalDate, to: LocalDate, calendars: CalendarFilter? = null, page: Int = 1): DataResult

    suspend fun createEvent(title: String, start: LocalDateTime, end: LocalDateTime?, location: String?): DataResult

    /**
     * Sets an alarm through Android's alarm intent: every week on [days], or once at its next time. With [showClock], the
     * clock app shows its alarms after it set it, so that Kestrel can move it to a later day on its screen (plan 9A). The
     * agent's result says when the alarm rings, by the phone's time when the intent fires, in place of the Opens sentence.
     */
    suspend fun setAlarm(hour: Int, minute: Int, label: String?, days: List<DayOfWeek>, showClock: Boolean): DataResult

    /**
     * Android's intent that shows the clock app's alarms, which Kestrel reads before it sets an alarm that it moves to a
     * later day (plan 9A): the alarm intent takes a one-time alarm of the same time and label as its own.
     */
    fun showAlarms(): IntentSpec

    fun alarmsRead(result: DataResult.Ok) = Unit

    suspend fun setTimer(seconds: Int, label: String?): DataResult

    /** All active notices of the selected clock, or null if they cannot be read. An empty list means a successful read. */
    suspend fun timerNotices(packageName: String): List<TimerNotice>? = null

    suspend fun listNotifications(): DataResult

    /** Begins to watch for a notification that fits [wanted], which the caller closes; it needs what [listNotifications] needs. */
    suspend fun watchNotifications(wanted: NotificationWanted): DataResult

    suspend fun listSms(from: String?, limit: Int): DataResult

    suspend fun composeSms(number: String, text: String): DataResult

    suspend fun listCalls(limit: Int): DataResult

    suspend fun getLocation(): DataResult

    suspend fun mediaControl(action: MediaAction): DataResult

    suspend fun navigate(app: NavigationApp, to: String, mode: TravelMode?): DataResult

    /** Adds a contact to the phone's own contacts, or nothing when it has that number already (design D19 of sub-project 6). */
    suspend fun addContact(name: String, number: String): DataResult

    /** Deletes the contact whose handle [ref] a `find_contact` line of this task carried, with every account's copy of it. */
    suspend fun deleteContact(ref: String): DataResult

    /**
     * Searches the web for [query], when the profile's provider has a search, and numbers the results (`w1`, `w2`, …) for
     * the task (D55). [spent] gets what the search cost as soon as the provider has answered, also when it found nothing.
     */
    suspend fun webSearch(query: String, spent: (ModelUsage) -> Unit): DataResult

    /**
     * Reads the page at the https [address], which the safety check has judged, and numbers the page and its links for the
     * task (D55). The agent keeps the text and reads it in pages, so it asks for each page once.
     */
    suspend fun webFetch(address: String): DataResult

    /**
     * The address behind each number that a web result of this task has. The web wrote it, or answered at it after the
     * safety check had judged it, so a fetch of it sends nothing new (D55).
     */
    val webAddresses: Map<String, String>

    /** The files of the phone's shared storage (D56). */
    val files: FilePort

    /** Drops the task's media item table and its web results' numbers. */
    fun forgetTask()

    companion object {
        /** The fixed text of the line that `addContact` returns when the contact was already there and it added nothing. */
        const val ADDED_NOTHING = "added nothing: a contact with this name already has this number"

        /** How many events a page of `list_events` holds (plan 9A). */
        const val EVENTS_PAGE = 20
    }
}

/**
 * `list_events`' `calendar` as the port applies it (plan 9A): from the calendars with events in the days, in the order of
 * their line, the ids of those that it names, or null when it names none. The port gives it the calendars of the same
 * read as the events, so that the pick and the events never come from two reads.
 */
fun interface CalendarFilter {
    fun ids(calendars: List<CalendarInfo>): Set<Long>?

    companion object {
        /** The sentence of a `calendar` that names no single calendar with events in the days; the calendars' line follows. */
        const val NO_CALENDAR = "No single calendar with events in these days has this name or account."

        /** The failure of a filter that picked none of [calendars]: the sentence, then their line, which names the choices. */
        fun failed(calendars: List<CalendarInfo>): DataResult.Failed = DataResult.Failed(NO_CALENDAR, listOfNotNull(CalendarInfo.line(calendars)))
    }
}

/** A visible calendar with [count] events in the days asked for: its [name] and its [account] are the owner's text. */
data class CalendarInfo(val id: Long, val name: String, val account: String, val count: Int) {
    override fun toString(): String = "CalendarInfo(name=${name.length} chars, account=${account.length} chars, count=$count)"

    companion object {
        /** How many fields each calendar has in its [line]: its name, then its account. */
        const val FIELDS_EACH = 2

        /**
         * The one line that names [calendars] (plan 9A): `list_events`' first line, and the line of a failed `calendar`.
         * Calendar i has exactly [FIELDS_EACH] fields, its name under its count and its account, so that the agent reads
         * each calendar's name and account as the model saw them; null without calendars.
         */
        fun line(calendars: List<CalendarInfo>): DataLine? {
            if (calendars.isEmpty()) return null
            val fixed = if (calendars.size == 1) "1 calendar with events" else "${calendars.size} calendars with events"
            val fields = calendars.flatMap { calendar ->
                val events = if (calendar.count == 1) "1 event" else "${calendar.count} events"
                listOf(DataField("calendar ($events)", calendar.name), DataField("account", calendar.account))
            }
            return DataLine(fixed, fields)
        }
    }
}

enum class MediaKinds { PHOTOS, VIDEOS, BOTH }

enum class MediaAction { PLAY, PAUSE, NEXT, PREVIOUS }

enum class NavigationApp { WAZE, GOOGLE_MAPS }

enum class TravelMode { DRIVE, BICYCLE, WALK, TWO_WHEELER }

enum class AccessKind { NOTIFICATIONS }

sealed interface DataResult {
    /**
     * The tool's items: [note] is Kestrel's own text ("Android gave Kestrel only the photos that you selected"), and
     * [footer] is Kestrel's own closing sentence about the list as a whole, such as its count or the page that comes next,
     * which is no item, so that a step's count of the items leaves it out (the live list-alarms runs of 26 and 27 December
     * 2026: "5 items" over 4 alarms read as a missing alarm). A tool that opens an app's screen gives [Opens] instead,
     * because no port opens anything itself.
     */
    data class Ok(val lines: List<DataLine>, val note: String? = null, val footer: String? = null) : DataResult {
        override fun toString(): String = "Ok(lines=${lines.size}, note=${note != null}, footer=${footer != null})"
    }

    /**
     * One long untrusted [text], whole and not redacted: the agent redacts it, cuts it and gives the model one page of it
     * (D55). [header] names it: its fixed part is what a call for another page names it by, such as `w5`. [items] are what
     * the text leads to, such as a web page's links, [cut] says that the text is only the beginning of a longer one, and
     * [note] is Kestrel's own sentence about the text, which every page repeats.
     */
    data class Text(val header: DataLine, val text: String, val items: List<DataLine> = emptyList(), val cut: Boolean = false, val note: String? = null) : DataResult {
        override fun toString(): String = "Text(text=${text.length} chars, items=${items.size}, cut=$cut, note=${note != null})"
    }

    data class NeedsPermission(val permissions: List<String>) : DataResult

    /**
     * An app's screen that the tool prepared and does not open itself (plan 6B-basefix): [intent] opens only through the
     * agent's launch check, and [done] is Kestrel's fixed sentence for the result once it opened. [front] tells whether
     * the app comes to the front, which a clock app that sets an alarm without its screen does not.
     */
    data class Opens(val intent: IntentSpec, val done: String, val front: Boolean = true) : DataResult {
        override fun toString(): String = "Opens(intent=$intent, done=${done.length} chars, front=$front)"
    }

    data class NeedsAccess(val kind: AccessKind) : DataResult

    /** [DataPort.watchNotifications] watches: the caller waits with [watch] and closes it. */
    data class Watches(val watch: NotificationWatch) : DataResult

    /**
     * [reason] is one of Kestrel's fixed sentences; [lines] are items that tell the model how to go on, such as the
     * calendars that a `calendar` which fits none can name (plan 9A).
     */
    data class Failed(val reason: String, val lines: List<DataLine> = emptyList()) : DataResult {
        override fun toString(): String = "Failed(reason=${reason.length} chars, lines=${lines.size})"
    }
}

/**
 * One item: [fixed] is Kestrel's own text, the [fields] are untrusted, and [ref] is Kestrel's own handle of the item, such
 * as a found contact's ID, which stays on the phone and never reaches the model (design D19 of sub-project 6).
 */
data class DataLine(val fixed: String, val fields: List<DataField>, val ref: String? = null) {
    override fun toString(): String = "DataLine(fixed=${fixed.length} chars, fields=${fields.size}, ref=${ref != null})"
}

data class DataField(val name: String, val value: String) {
    override fun toString(): String = "DataField(name=$name, value=${value.length} chars)"
}
