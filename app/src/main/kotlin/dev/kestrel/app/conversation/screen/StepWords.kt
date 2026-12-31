package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.loop.StepResult
import dev.kestrel.agent.tools.Tools
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The kinds of a step's icon. */
internal enum class StepIcon { TOUCH, TYPE, MOVE, OPEN, LOOK, WEB, PHONE, FILE, TALK, WAIT, NOTE }

/** A step as its row says it: an [icon], [what] was done, and why it [failed], if it did. toString prints no words. */
internal data class StepLine(val icon: StepIcon, val what: String, val failed: String? = null) {
    override fun toString(): String = "StepLine(icon=$icon, what=${what.length} chars, failed=${failed != null})"
}

/**
 * The steps in plain words (spec 22.2.1): `Tapped "Send"` instead of the line that the model got, `tapped "Send" (Button) →
 * another screen: "Ana".`, which the open row still shows whole. The words come from Kestrel's own line of the step, so
 * they say what Kestrel did, never what the model meant to do, and they work for the conversations of earlier versions too.
 */
internal object StepWords {
    private class Kind(val icon: StepIcon, val words: String)

    // Every tool, with its icon and the words for a step whose line names nothing more. The lines of the tools without a
    // verb of their own begin with the tool's name, which these words replace.
    private val KINDS = mapOf(
        Tools.TAP to Kind(StepIcon.TOUCH, "Tapped the screen"),
        Tools.LONG_PRESS to Kind(StepIcon.TOUCH, "Held an item"),
        Tools.SET_SLIDER to Kind(StepIcon.TOUCH, "Moved a slider"),
        Tools.REPEAT to Kind(StepIcon.TOUCH, "Went through a list"),
        Tools.TYPE_TEXT to Kind(StepIcon.TYPE, "Typed a text"),
        Tools.SCROLL to Kind(StepIcon.MOVE, "Scrolled"),
        Tools.SWIPE to Kind(StepIcon.MOVE, "Swiped"),
        Tools.BACK to Kind(StepIcon.MOVE, "Went back"),
        Tools.HOME to Kind(StepIcon.MOVE, "Went home"),
        Tools.OPEN_APP to Kind(StepIcon.OPEN, "Opened an app"),
        Tools.OPEN_URL to Kind(StepIcon.OPEN, "Opened a link"),
        Tools.OPEN_DEEP_LINK to Kind(StepIcon.OPEN, "Opened a link"),
        Tools.OPEN_SETTINGS to Kind(StepIcon.OPEN, "Opened Android's settings"),
        Tools.NAVIGATE to Kind(StepIcon.OPEN, "Opened a route"),
        Tools.SHARE_MEDIA to Kind(StepIcon.OPEN, "Opened the share screen"),
        Tools.COMPOSE_SMS to Kind(StepIcon.OPEN, "Opened a new SMS"),
        Tools.CREATE_EVENT to Kind(StepIcon.OPEN, "Opened a new calendar event"),
        Tools.WAIT to Kind(StepIcon.WAIT, "Waited for the screen"),
        Tools.WAIT_FOR_TIME to Kind(StepIcon.WAIT, "Waited for the time"),
        Tools.WAIT_FOR_NOTIFICATION to Kind(StepIcon.WAIT, "Waited for a notification"),
        Tools.WAIT_FOR_SCREEN to Kind(StepIcon.WAIT, "Waited for the screen"),
        Tools.LOOK_CLOSER to Kind(StepIcon.LOOK, "Looked closer at the screen"),
        Tools.WEB_SEARCH to Kind(StepIcon.WEB, "Searched the web"),
        Tools.WEB_FETCH to Kind(StepIcon.WEB, "Read a web page"),
        Tools.FIND_CONTACT to Kind(StepIcon.PHONE, "Looked for a contact"),
        Tools.FIND_MEDIA to Kind(StepIcon.PHONE, "Looked for photos and videos"),
        Tools.LIST_EVENTS to Kind(StepIcon.PHONE, "Read the calendar"),
        Tools.LIST_ALARMS to Kind(StepIcon.PHONE, "Read the alarms"),
        Tools.LIST_NOTIFICATIONS to Kind(StepIcon.PHONE, "Read the notifications"),
        Tools.LIST_SMS to Kind(StepIcon.PHONE, "Read the text messages"),
        Tools.LIST_CALLS to Kind(StepIcon.PHONE, "Read the call list"),
        Tools.GET_LOCATION to Kind(StepIcon.PHONE, "Looked up where the phone is"),
        Tools.SET_ALARM to Kind(StepIcon.PHONE, "Set an alarm"),
        Tools.SET_TIMER to Kind(StepIcon.PHONE, "Set a timer"),
        Tools.MEDIA_CONTROL to Kind(StepIcon.PHONE, "Controlled the music"),
        Tools.ADD_CONTACT to Kind(StepIcon.PHONE, "Added a contact"),
        Tools.DELETE_CONTACT to Kind(StepIcon.PHONE, "Deleted a contact"),
        Tools.LIST_FILES to Kind(StepIcon.FILE, "Looked through the files"),
        Tools.READ_FILE to Kind(StepIcon.FILE, "Read a file"),
        Tools.OPEN_FILE to Kind(StepIcon.FILE, "Opened a file"),
        Tools.MOVE_FILE to Kind(StepIcon.FILE, "Moved a file"),
        Tools.DELETE_FILE to Kind(StepIcon.FILE, "Deleted a file"),
        Tools.INSTALL_APK to Kind(StepIcon.FILE, "Installed an app"),
        Tools.ASK_USER to Kind(StepIcon.TALK, "Asked you"),
        Tools.SAY to Kind(StepIcon.TALK, "Told you something"),
        Tools.SEARCH_CONVERSATIONS to Kind(StepIcon.NOTE, "Searched past conversations"),
        Tools.MEMORY to Kind(StepIcon.NOTE, "Used the memory"),
        Tools.SKILL to Kind(StepIcon.NOTE, "Read a skill"),
        Tools.UPDATE_CHECKLIST to Kind(StepIcon.NOTE, "Updated the plan"),
        Tools.FINISH to Kind(StepIcon.LOOK, "Checked the result"),
        Tools.FAIL to Kind(StepIcon.NOTE, "Gave up"),
    )

    // The tools whose lines begin with a verb and name what the step touched or opened.
    private val VERBS = setOf(
        Tools.TAP, Tools.LONG_PRESS, Tools.TYPE_TEXT, Tools.SCROLL, Tools.SWIPE, Tools.SET_SLIDER, Tools.OPEN_APP, Tools.OPEN_URL, Tools.OPEN_DEEP_LINK,
        Tools.OPEN_SETTINGS, Tools.SEARCH_CONVERSATIONS,
    )

    // An element's class after its label: `"Send" (Button)`.
    private val CLASS = Regex("(?<=\") \\([A-Za-z]+\\)")

    private const val FAILED = "failed: "
    private val BY_OWNER = StepResult.OWNER_DID_IT.trimEnd('.')

    private val DAY = Regex("(\\d{4}-\\d{2}-\\d{2})(T\\d{2}:\\d{2})?")
    private val DAY_WORDS = DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH)

    /** The step of [tool] whose result line is [text], which ended as [status]. */
    fun of(tool: String?, text: String?, status: RowStatus): StepLine {
        val (action, outcome) = text?.let(StepResult::parts) ?: ("" to null)
        if (action == BY_OWNER) return StepLine(StepIcon.TALK, "You did this step", failure(status, null))
        val kind = tool?.let(KINDS::get) ?: Kind(StepIcon.NOTE, "Did a step")
        val detail = tool?.takeIf { outcome != null && action.startsWith("$it ") }?.let { dated(action.removePrefix("$it ").trim()) }
        val what = when {
            detail != null -> "${kind.words}: $detail"
            tool in VERBS && outcome != null -> action.replace(CLASS, "").replaceFirstChar(Char::titlecase)
            else -> kind.words
        }
        return StepLine(kind.icon, what, failure(status, outcome?.takeIf { it.startsWith(FAILED) }?.removePrefix(FAILED)))
    }

    /** [what] of a step that the safety check did not let run: "Didn't tap "Pay"" instead of "Tapped "Pay"". */
    fun undone(what: String): String = base(what)?.let { "Didn't $it" } ?: "Not done: $what"

    /** [what] of a step that did not work: "Tried to tap "Pay"". */
    fun tried(what: String): String = base(what)?.let { "Tried to $it" } ?: what

    private fun base(what: String): String? {
        val past = what.substringBefore(' ')
        val base = BASES[past] ?: past.removeSuffix("ed").lowercase().takeIf { past.endsWith("ed") }
        return base?.let { it + what.removePrefix(past) }
    }

    // The first words of the steps whose base form is more than the word without its "ed".
    private val BASES = mapOf(
        "Tapped" to "tap", "Held" to "hold", "Moved" to "move", "Went" to "go", "Typed" to "type", "Swiped" to "swipe", "Set" to "set", "Read" to "read",
        "Deleted" to "delete", "Used" to "use", "Updated" to "update", "Told" to "tell", "Gave" to "give", "Long-pressed" to "hold",
    )

    // The model writes days as 2026-12-04; the owner reads "4 December", and the time after it.
    private fun dated(detail: String): String = DAY.replace(detail) { match ->
        val (day, time) = match.destructured
        runCatching { DAY_WORDS.format(LocalDate.parse(day)) }.getOrDefault(day) + if (time.isEmpty()) "" else " at ${time.drop(1)}"
    }

    private fun failure(status: RowStatus, reason: String?): String? = when (status) {
        RowStatus.DONE, RowStatus.RUNNING, RowStatus.WAITING -> reason?.let { "didn't work" }
        RowStatus.FAILED, RowStatus.INVALID -> "didn't work"
        RowStatus.REFUSED -> "not allowed by the safety check"
        RowStatus.NOT_RUN -> "not done"
        RowStatus.CANCELLED -> "stopped"
    }
}
