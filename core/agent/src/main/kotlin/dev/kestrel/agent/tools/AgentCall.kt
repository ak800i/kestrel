package dev.kestrel.agent.tools

import dev.kestrel.agent.CallFault
import dev.kestrel.agent.goal.ChecklistDraft
import dev.kestrel.agent.loop.LoopStart
import dev.kestrel.agent.loop.RowEffect
import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.port.FileSort
import dev.kestrel.agent.port.FileType
import dev.kestrel.agent.port.MediaAction
import dev.kestrel.agent.port.MediaKinds
import dev.kestrel.agent.port.NavigationApp
import dev.kestrel.agent.port.TravelMode
import dev.kestrel.safety.Category
import dev.kestrel.safety.TextPlace
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

/**
 * A tool call whose arguments `ToolArguments` has checked (design D10 of sub-project 5). Its text form prints the tool
 * and lengths only, because the arguments can carry screen text and the owner's words (design D25).
 */
sealed interface AgentCall {
    val tool: String

    /** The call's `reason`, for the tools that have one. */
    val reason: String? get() = null

    data class Tap(val target: Int, override val reason: String, val category: Category) : AgentCall {
        override val tool: String get() = Tools.TAP

        override fun toString(): String = "Tap(target=$target, category=$category, reason=${reason.length} chars)"
    }

    data class LongPress(val target: Int, override val reason: String, val category: Category) : AgentCall {
        override val tool: String get() = Tools.LONG_PRESS

        override fun toString(): String = "LongPress(target=$target, category=$category, reason=${reason.length} chars)"
    }

    /** `repeat` (plan 9B, Task 15): one action over the rows of the list [list]. */
    data class Repeat(
        val list: Int,
        val effect: RowEffect,
        val control: String?,
        val match: String?,
        val count: Int?,
        val stopText: String?,
        override val reason: String,
        val category: Category,
        val from: LoopStart = LoopStart.TOP,
        /** Whether a read also reads the formatting of the list's texts, which costs a capture per page (spec 11.6). */
        val formatting: Boolean = false,
    ) : AgentCall {
        override val tool: String get() = Tools.REPEAT

        override fun toString(): String =
            "Repeat(list=$list, effect=$effect, control=${control != null}, match=${match != null}, count=$count, stop=${stopText != null}, category=$category, from=$from, formatting=$formatting)"
    }

    data class TypeText(val target: Int, val text: String, override val reason: String, val category: Category, val at: TextPlace = TextPlace.WHOLE) : AgentCall {
        override val tool: String get() = Tools.TYPE_TEXT

        override fun toString(): String = "TypeText(target=$target, text=${text.length} chars, at=$at, category=$category, reason=${reason.length} chars)"
    }

    /** A scroll of one page, or with [far] a fling that moves the element many pages in one action (plan 9B, A77). */
    data class Scroll(val direction: Direction, val target: Int?, override val reason: String, val category: Category, val far: Boolean = false) : AgentCall {
        override val tool: String get() = Tools.SCROLL

        override fun toString(): String = "Scroll(direction=$direction, target=$target, far=$far, category=$category, reason=${reason.length} chars)"
    }

    data class Swipe(val direction: Direction, val target: Int?, override val reason: String, val category: Category) : AgentCall {
        override val tool: String get() = Tools.SWIPE

        override fun toString(): String = "Swipe(direction=$direction, target=$target, category=$category, reason=${reason.length} chars)"
    }

    data class SetSlider(val target: Int, val percent: Int, override val reason: String, val category: Category) : AgentCall {
        override val tool: String get() = Tools.SET_SLIDER

        override fun toString(): String = "SetSlider(target=$target, percent=$percent, category=$category, reason=${reason.length} chars)"
    }

    data class Back(override val reason: String) : AgentCall {
        override val tool: String get() = Tools.BACK

        override fun toString(): String = "Back(reason=${reason.length} chars)"
    }

    data class Home(override val reason: String) : AgentCall {
        override val tool: String get() = Tools.HOME

        override fun toString(): String = "Home(reason=${reason.length} chars)"
    }

    data class OpenApp(val name: String, override val reason: String) : AgentCall {
        override val tool: String get() = Tools.OPEN_APP

        override fun toString(): String = "OpenApp(name=${name.length} chars, reason=${reason.length} chars)"
    }

    data class OpenUrl(val url: String, val browser: Browser, override val reason: String) : AgentCall {
        override val tool: String get() = Tools.OPEN_URL

        override fun toString(): String = "OpenUrl(url=${url.length} chars, browser=$browser, reason=${reason.length} chars)"
    }

    /** [app] is the app that should open the link, by its package or launcher name; null lets Android choose. */
    data class OpenDeepLink(val uri: String, override val reason: String, val app: String? = null) : AgentCall {
        override val tool: String get() = Tools.OPEN_DEEP_LINK

        override fun toString(): String = "OpenDeepLink(uri=${uri.length} chars, reason=${reason.length} chars, app=${app?.length ?: 0} chars)"
    }

    data class OpenSettings(val page: SettingsPage, override val reason: String) : AgentCall {
        override val tool: String get() = Tools.OPEN_SETTINGS

        override fun toString(): String = "OpenSettings(page=$page, reason=${reason.length} chars)"
    }

    data class Wait(val seconds: Int, override val reason: String) : AgentCall {
        override val tool: String get() = Tools.WAIT

        override fun toString(): String = "Wait(seconds=$seconds, reason=${reason.length} chars)"
    }

    /** `wait_for_time`: for [seconds], or until the phone's clock shows [clock]; exactly one of them. */
    data class WaitForTime(val seconds: Int?, val clock: LocalTime?) : AgentCall {
        init {
            require((seconds == null) != (clock == null)) { "A wait has a length or an end" }
        }

        override val tool: String get() = Tools.WAIT_FOR_TIME

        override fun toString(): String = "WaitForTime(seconds=$seconds, clock=$clock)"
    }

    /** `wait_for_notification`: one from the person [from], of the app [app], that holds [words], for at most [minutes]; at least one of the first three. */
    data class WaitForNotification(val from: String?, val app: String?, val words: String?, val minutes: Int?) : AgentCall {
        init {
            require(from != null || app != null || words != null) { "A wait for a notification says for which" }
        }

        override val tool: String get() = Tools.WAIT_FOR_NOTIFICATION

        override fun toString(): String = "WaitForNotification(from=${from?.length ?: 0} chars, app=${app?.length ?: 0} chars, words=${words?.length ?: 0} chars, minutes=$minutes)"
    }

    data class WaitForScreen(val condition: ScreenCondition, val text: String, val minutes: Int) : AgentCall {
        override val tool: String get() = Tools.WAIT_FOR_SCREEN

        override fun toString(): String = "WaitForScreen(condition=$condition, text=${text.length} chars, minutes=$minutes)"
    }

    data class LookCloser(val target: Int?, override val reason: String) : AgentCall {
        override val tool: String get() = Tools.LOOK_CLOSER

        override fun toString(): String = "LookCloser(target=$target, reason=${reason.length} chars)"
    }

    data class FindContact(val name: String) : AgentCall {
        override val tool: String get() = Tools.FIND_CONTACT

        override fun toString(): String = "FindContact(name=${name.length} chars)"
    }

    data class FindMedia(val day: String, val until: String?, val kinds: MediaKinds) : AgentCall {
        override val tool: String get() = Tools.FIND_MEDIA

        override fun toString(): String = "FindMedia(day=${day.length} chars, until=${until?.length ?: 0} chars, kinds=$kinds)"
    }

    data class AddContact(val name: String, val number: String) : AgentCall {
        override val tool: String get() = Tools.ADD_CONTACT

        override fun toString(): String = "AddContact(name=${name.length} chars, number=${number.length} chars)"
    }

    /** [contact] is the contact's number in the task's newest `find_contact` result (design D19 of sub-project 6). */
    data class DeleteContact(val contact: Int) : AgentCall {
        override val tool: String get() = Tools.DELETE_CONTACT
    }

    data class ShareMedia(val app: String, val items: List<String>) : AgentCall {
        override val tool: String get() = Tools.SHARE_MEDIA

        override fun toString(): String = "ShareMedia(app=${app.length} chars, items=${items.size})"
    }

    /** [calendar] is a calendar's name or account as the calendars' line showed it; [page] counts from 1 (plan 9A). */
    data class ListEvents(val from: String, val to: String, val calendar: String? = null, val page: Int = 1) : AgentCall {
        override val tool: String get() = Tools.LIST_EVENTS

        override fun toString(): String = "ListEvents(from=${from.length} chars, to=${to.length} chars, calendar=${calendar?.length ?: 0} chars, page=$page)"
    }

    data class CreateEvent(val title: String, val start: String, val end: String?, val location: String?) : AgentCall {
        override val tool: String get() = Tools.CREATE_EVENT

        override fun toString(): String =
            "CreateEvent(title=${title.length} chars, start=${start.length} chars, end=${end?.length ?: 0} chars, location=${location?.length ?: 0} chars)"
    }

    /** [date] is the day of an alarm that rings once, as the model gave it (today, tomorrow or YYYY-MM-DD); never with [days]. */
    data class SetAlarm(val hour: Int, val minute: Int, val label: String?, val days: List<DayOfWeek>, val date: String? = null) : AgentCall {
        override val tool: String get() = Tools.SET_ALARM

        override fun toString(): String = "SetAlarm(label=${label?.length ?: 0} chars, days=${days.size}, date=${date != null})"
    }

    data class SetTimer(val seconds: Int, val label: String?) : AgentCall {
        override val tool: String get() = Tools.SET_TIMER

        override fun toString(): String = "SetTimer(seconds=$seconds, label=${label?.length ?: 0} chars)"
    }

    data object ListNotifications : AgentCall {
        override val tool: String get() = Tools.LIST_NOTIFICATIONS
    }

    data class ListSms(val from: String?, val limit: Int) : AgentCall {
        override val tool: String get() = Tools.LIST_SMS

        override fun toString(): String = "ListSms(from=${from?.length ?: 0} chars, limit=$limit)"
    }

    data class ComposeSms(val number: String, val text: String) : AgentCall {
        override val tool: String get() = Tools.COMPOSE_SMS

        override fun toString(): String = "ComposeSms(number=${number.length} chars, text=${text.length} chars)"
    }

    data class ListCalls(val limit: Int) : AgentCall {
        override val tool: String get() = Tools.LIST_CALLS
    }

    data object GetLocation : AgentCall {
        override val tool: String get() = Tools.GET_LOCATION
    }

    data object ListAlarms : AgentCall {
        override val tool: String get() = Tools.LIST_ALARMS
    }

    data class WebSearch(val query: String) : AgentCall {
        override val tool: String get() = Tools.WEB_SEARCH

        override fun toString(): String = "WebSearch(query=${query.length} chars)"
    }

    /** [address] is a web result's number, such as `w1`, or an https address, and [page] a page of its text, from 1 (D55). */
    data class WebFetch(val address: String, val page: Int = 1) : AgentCall {
        override val tool: String get() = Tools.WEB_FETCH

        /** The number of a web result of this task that [address] is, or null when the model gave an address itself. */
        val number: String? get() = address.takeIf(NUMBER::matches)

        override fun toString(): String = "WebFetch(address=${address.length} chars, number=${number != null}, page=$page)"

        private companion object {
            val NUMBER = Regex("w[0-9]+")
        }
    }

    /** A call of a file tool (D56). A `file` is the number that `list_files` gave a file or a folder in this task, such as `f1`. */
    sealed interface OnFiles : AgentCall

    /** [folder] is a path below the shared storage or a folder's number, and null the whole storage; with [name] it is searched with all below it. */
    data class ListFiles(val folder: String?, val name: String?, val type: FileType?, val sort: FileSort, val page: Int = 1) : OnFiles {
        override val tool: String get() = Tools.LIST_FILES

        override fun toString(): String = "ListFiles(folder=${folder?.length ?: 0} chars, name=${name?.length ?: 0} chars, type=$type, sort=$sort, page=$page)"
    }

    data class ReadFile(val file: String, val page: Int = 1) : OnFiles {
        override val tool: String get() = Tools.READ_FILE
    }

    /** [app] is the app that the owner named, or null to let Android choose. */
    data class OpenFile(val file: String, val app: String? = null) : OnFiles {
        override val tool: String get() = Tools.OPEN_FILE

        override fun toString(): String = "OpenFile(file=$file, app=${app?.length ?: 0} chars)"
    }

    /** At least one of [folder], where the file goes, and [name], its new name. */
    data class MoveFile(val file: String, val folder: String?, val name: String?) : OnFiles {
        override val tool: String get() = Tools.MOVE_FILE

        override fun toString(): String = "MoveFile(file=$file, folder=${folder?.length ?: 0} chars, name=${name?.length ?: 0} chars)"
    }

    data class DeleteFile(val file: String) : OnFiles {
        override val tool: String get() = Tools.DELETE_FILE
    }

    data class InstallApk(val file: String) : OnFiles {
        override val tool: String get() = Tools.INSTALL_APK
    }

    data class MediaControl(val action: MediaAction) : AgentCall {
        override val tool: String get() = Tools.MEDIA_CONTROL
    }

    data class Navigate(val app: NavigationApp, val to: String, val mode: TravelMode?) : AgentCall {
        override val tool: String get() = Tools.NAVIGATE

        override fun toString(): String = "Navigate(app=$app, to=${to.length} chars, mode=$mode)"
    }

    data class AskUser(val question: String) : AgentCall {
        override val tool: String get() = Tools.ASK_USER

        override fun toString(): String = "AskUser(question=${question.length} chars)"
    }

    data class Say(val text: String) : AgentCall {
        override val tool: String get() = Tools.SAY

        override fun toString(): String = "Say(text=${text.length} chars)"
    }

    /**
     * [summary] is what the owner hears, and [answer] the exact answer of a task that asks for one (spec 11.4). [memory] holds
     * at most 2 entries for the owner's memory, made of his own words (spec 22.8.1; plan 8H).
     */
    data class Finish(
        val summary: String,
        val evidence: List<Evidence>,
        val signature: String?,
        val notes: List<NoteDraft>,
        val memory: List<String>,
        val answer: String? = null,
    ) : AgentCall {
        override val tool: String get() = Tools.FINISH

        /** What the completion audit checks as the task's answer, and a benchmark gets: [answer], else the [summary] (spec 11.8). */
        val exact: String get() = answer ?: summary

        override fun toString(): String =
            "Finish(summary=${summary.length} chars, answer=${answer?.length ?: 0} chars, evidence=${evidence.size}, signature=${signature?.length ?: 0} chars, notes=${notes.size}, memory=${memory.size})"
    }

    data class Fail(override val reason: String) : AgentCall {
        override val tool: String get() = Tools.FAIL

        override fun toString(): String = "Fail(reason=${reason.length} chars)"
    }

    /** The `memory` tool's call, one per action (spec 22.5.5; plan 8E). toString prints only lengths. */
    sealed interface Memory : AgentCall {
        override val tool: String get() = Tools.MEMORY

        data class Recall(val query: String) : Memory {
            override fun toString(): String = "Memory.Recall(query=${query.length} chars)"
        }

        data class Add(val entry: String, val file: String) : Memory {
            override fun toString(): String = "Memory.Add(entry=${entry.length} chars, file=${file.length} chars)"
        }

        data class Change(val entry: String, val replacement: String) : Memory {
            override fun toString(): String = "Memory.Change(entry=${entry.length} chars, replacement=${replacement.length} chars)"
        }

        data class Remove(val entry: String) : Memory {
            override fun toString(): String = "Memory.Remove(entry=${entry.length} chars)"
        }
    }

    /**
     * The checklist's [items] as they were read, before `ChecklistRules` checks the list (design 7.2 of sub-project 7); [errors]
     * are the entries that the decoder refused, and [rejected] the ids that those entries named.
     */
    data class UpdateChecklist(
        val items: List<ChecklistDraft>,
        val focus: String? = null,
        val errors: List<ParsedCall.Invalid> = emptyList(),
        val rejected: Set<String> = emptySet(),
    ) : AgentCall {
        override val tool: String get() = Tools.UPDATE_CHECKLIST

        override fun toString(): String = "UpdateChecklist(items=${items.size})"
    }

    /** The words to look for in past conversations, and the first and last day to search (design 9.4 of sub-project 7). */
    data class SearchConversations(val query: String, val from: LocalDate?, val to: LocalDate?) : AgentCall {
        override val tool: String get() = Tools.SEARCH_CONVERSATIONS

        override fun toString(): String = "SearchConversations(query=${query.length} chars, from=${from != null}, to=${to != null})"
    }

    /** `skill` (spec 22.6.2; plan 8C) in one of its two forms: a search, or a load by name. */
    sealed interface Skill : AgentCall {
        override val tool: String get() = Tools.SKILL

        /** The index's files whose name or description hold [query]'s words. */
        data class Search(val query: String) : Skill {
            override fun toString(): String = "Skill.Search(query=${query.length} chars)"
        }

        /** The file of [name], or, for a skill (plan 8F), one of its [file]s. */
        data class Load(val name: String, val file: String?) : Skill {
            override fun toString(): String = "Skill.Load(name=${name.length} chars, file=${file?.length})"
        }
    }
}

/**
 * One item of `finish`'s evidence: an element of the newest observation, or a data tool's step (design D21), of this task
 * or, with [command], of that earlier command's data note in the records block (plan 9A); [percent] is the value that a
 * cited slider should show (design D19 of sub-project 6).
 */
data class Evidence(val target: Int?, val step: Int?, val checked: Boolean?, val percent: Int? = null, val command: Int? = null)

/** A route note that `finish` proposes for an app (design D22). */
data class NoteDraft(val app: String, val note: String) {
    override fun toString(): String = "NoteDraft(app=${app.length} chars, note=${note.length} chars)"
}

/**
 * A tool call after its check: [Invalid.reason] is one of Kestrel's fixed sentences, never the model's text, and
 * [Invalid.fault] the rule that the call broke.
 */
sealed interface ParsedCall {
    /** [ride] is the checklist's update that rides along with [call] ([Tools.RIDE]), or null. */
    data class Valid(val call: AgentCall, val ride: AgentCall.UpdateChecklist? = null) : ParsedCall

    data class Invalid(val reason: String, val fault: CallFault) : ParsedCall
}
