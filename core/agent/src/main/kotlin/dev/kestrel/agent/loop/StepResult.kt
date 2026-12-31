package dev.kestrel.agent.loop

import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.observe.SystemUiParts
import dev.kestrel.agent.observe.TableEntry
import dev.kestrel.agent.tools.Tools
import dev.kestrel.safety.SafetyRule
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSignature
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTitle
import dev.kestrel.screen.model.ScreenTree

/**
 * What a step did, computed by code (design D6 of sub-project 5); [words] is its form in the result line, whose quoted
 * text the run's [Quoting] marks with datamarking (design D13 of sub-project 6). The step's [StepResult] holds the one
 * `Quoting`, so an outcome holds none.
 */
sealed interface Outcome {
    fun words(quoting: Quoting): String

    /** The form in the `Last:` line, which leaves out another screen's title. */
    fun short(quoting: Quoting): String = words(quoting)

    /** [title] is the new observation's title, already redacted, which the loop fills in; it is quoted here. */
    data class AnotherScreen(val title: String?) : Outcome {
        override fun words(quoting: Quoting): String = "another screen" + (title?.let { ": " + quoting.quote(it, StepResult.LABEL_CUT) } ?: "")

        override fun short(quoting: Quoting): String = "another screen"

        override fun toString(): String = "AnotherScreen(title=${title?.length ?: 0} chars)"
    }

    data object TargetChanged : Outcome {
        override fun words(quoting: Quoting): String = "the target changed"
    }

    data object ChangedElsewhere : Outcome {
        override fun words(quoting: Quoting): String = "the screen changed elsewhere"
    }

    data object NothingChanged : Outcome {
        override fun words(quoting: Quoting): String = "nothing changed"
    }

    /**
     * [reason] is Kestrel's sentence, which may quote the model's app name or an app's label; its own full stop goes.
     * [cause] is a fixed word for why, which the evaluation's record names (StepNote), or null when Kestrel names none.
     */
    data class Failed(val reason: String, val cause: String? = null) : Outcome {
        override fun words(quoting: Quoting): String = "failed: ${reason.trimEnd('.')}"

        override fun toString(): String = "Failed(reason=${reason.length} chars${cause?.let { ", cause=$it" }.orEmpty()})"
    }

    data object Uncertain : Outcome {
        override fun words(quoting: Quoting): String = "uncertain"
    }

    /**
     * What a slider shows after set_slider read it back, in percent of its range, and whether it [moved] (design D19 of
     * sub-project 6): only a slider that moved is progress.
     */
    data class SliderAt(val percent: Int?, val moved: Boolean) : Outcome {
        override fun words(quoting: Quoting): String = percent?.let { "it shows $it %" } ?: "it shows no value"
    }

    /**
     * [reason] is Kestrel's sentence, which may quote the model's app name or an app's label; its own full stop goes.
     * [rule] is the safety rule that refused it, which the evaluation's record names (plan 8C), or null for a refusal of the
     * call's own form, such as a swipe that cannot run; [app] is the package of the app that an agent-free or Play services'
     * refusal kept the step out of (plan 8I's fix round), which the record names too.
     */
    data class Refused(val reason: String, val rule: SafetyRule?, val app: String? = null) : Outcome {
        override fun words(quoting: Quoting): String = "refused: ${reason.trimEnd('.')}"

        override fun toString(): String = "Refused(reason=${reason.length} chars, rule=$rule, app=${app != null})"
    }

    /** [what] is Kestrel's sentence with the field's text already redacted, quoted and escaped (design D14). */
    data class CheckFailed(val what: String) : Outcome {
        override fun words(quoting: Quoting): String = "check failed: $what"

        override fun toString(): String = "CheckFailed(what=${what.length} chars)"
    }

    /** [cause] is the fixed word of what stopped a part of the step that its result names, such as a clock's move (plan 9C). */
    data class DataOk(val count: Int, val cause: String? = null) : Outcome {
        override fun words(quoting: Quoting): String = "ok (${items(count)})"
    }

    data object DataEmpty : Outcome {
        override fun words(quoting: Quoting): String = "empty"
    }

    data object PermissionRefused : Outcome {
        override fun words(quoting: Quoting): String = "permission refused"
    }

    data object Answered : Outcome {
        override fun words(quoting: Quoting): String = "answered"
    }

    data object NoAnswer : Outcome {
        override fun words(quoting: Quoting): String = "no answer"
    }

    companion object {
        fun items(count: Int): String = if (count == 1) "1 item" else "$count items"
    }
}

/**
 * D6's comparison of the snapshots before and after an action, over the app's windows and the shade's Quick Settings tiles only: the rest of SystemUI, the status bar,
 * the keyboard, Kestrel's own windows and the windows that [outcome]'s `hidden` names (agent-free apps and Play services,
 * which the model never sees) never change a result. Within one step a new front window is another screen, so the
 * window's ID counts here, while `Signature.sameScreen` leaves it out for routines (review 1-2 N1). The title rule leaves
 * out rule 3, which a scroll would change, and rule 4, because `Changes` knows no launcher label and a new window title
 * comes with a new window, which the ID already catches; `AnotherScreen`'s title is left for the loop to fill from the new
 * observation. The target itself is compared wherever it lies, also a Quick Settings tile in SystemUI's shade (review 3 M1).
 */
object Changes {
    private data class State(
        val text: String?,
        val description: String?,
        val stateDescription: String?,
        val checked: Boolean,
        val selected: Boolean,
        val enabled: Boolean,
        val focused: Boolean,
    )

    fun samePage(before: ScreenSnapshot, after: ScreenSnapshot, excludingBefore: Set<String> = emptySet(), excludingAfter: Set<String> = emptySet()): Boolean {
        val beforeWindow = ScreenTree.frontWindow(before)
        val afterWindow = ScreenTree.frontWindow(after)
        if (beforeWindow?.packageName != afterWindow?.packageName || beforeWindow?.id != afterWindow?.id ||
            !ScreenSignature.of(before, excludingBefore).sameScreen(ScreenSignature.of(after, excludingAfter))
        ) {
            return false
        }
        val beforeTitle = beforeWindow?.let { ScreenTitle.of(before, it, null, withRule3 = false) }
        val afterTitle = afterWindow?.let { ScreenTitle.of(after, it, null, withRule3 = false) }
        return beforeTitle == afterTitle
    }

    fun outcome(before: ScreenSnapshot, after: ScreenSnapshot, targetKey: String?, hidden: (String?) -> Boolean = { false }): Outcome {
        if (!samePage(before, after)) return Outcome.AnotherScreen(null)

        val old = states(before, hidden)
        val new = states(after, hidden)
        if (targetKey != null) {
            val index = before.elements.indexOfFirst { it.key == targetKey }
            if (index >= 0) {
                val afterIndex = after.elements.indexOfFirst { it.key == targetKey }
                if (afterIndex < 0 || state(before.elements[index]) != state(after.elements[afterIndex]) || subtree(before, index) != subtree(after, afterIndex)) {
                    return Outcome.TargetChanged
                }
            }
        }
        return if (old != new) Outcome.ChangedElsewhere else Outcome.NothingChanged
    }

    private fun appWindows(snapshot: ScreenSnapshot, hidden: (String?) -> Boolean): Set<Int> =
        ScreenTree.appWindows(snapshot).filterNot { hidden(it.packageName) }.map { it.id }.toSet()

    private fun state(element: ScreenElement) =
        State(element.text, element.contentDescription, element.stateDescription, element.checked, element.selected, element.enabled, element.focused)

    // The app windows' elements and the Quick Settings tiles that the observation keeps of SystemUI's shade (D9), so that
    // opening them all from the shade's quick row is a change (plan 9C, Task 22).
    private fun states(snapshot: ScreenSnapshot, hidden: (String?) -> Boolean): Map<String, State> {
        val windows = appWindows(snapshot, hidden)
        val tiles = SystemUiParts.DEFAULT.tiles(snapshot)
        return snapshot.elements.withIndex()
            .filter { (index, element) -> element.windowId in windows || index in tiles }
            .associate { (_, element) -> element.key to state(element) }
    }

    /** The descendants of element [index] with their states: rows that scrolled in, a field's new text. */
    private fun subtree(snapshot: ScreenSnapshot, index: Int): Map<String, State> =
        snapshot.elements.indices.filter { index in ScreenTree.ancestors(snapshot, it) }.associate { snapshot.elements[it].key to state(snapshot.elements[it]) }
}

/**
 * One step's result (design D6): the result line that opens the tool result, the one-line summary that replaces the
 * step later, and the `Last:` line of the next observation. The target is named by the label that the observation
 * showed ([TableEntry.shownLabel], already redacted, quoted and escaped), never by its number; [appLabel] is the front
 * app's launcher label, and [detail] is a data tool's short argument text, what an `open_*` tool opened, or the direction
 * of a `scroll` or `swipe`, already redacted; both are escaped here, and [quoting] marks the app's label with datamarking
 * (design D13 of sub-project 6). The detail stays unmarked: it holds the model's own words or the launcher label that
 * Kestrel resolved for them, which the next observation's header shows marked. The texts depend only on the step's data.
 */
data class StepResult(
    val step: Int,
    val tool: String,
    val outcome: Outcome,
    val target: TableEntry? = null,
    val appLabel: String? = null,
    val detail: String? = null,
    val quoting: Quoting,
) {
    /**
     * "Result (step 3): tapped "Send" (Button) → another screen: "Ana Petrović"."; it names its step, which a checklist
     * item done by the step and `finish`'s evidence of a data step cite ([line]).
     */
    fun resultLine(): String = line(step, "${action()}$ARROW${outcome.words(quoting)}.")

    /** "Step 3: tapped "Send" (Button) in Viber → another screen: "Ana Petrović"."; at most 160 characters. */
    fun summary(): String {
        val app = appLabel?.trim()?.takeIf { it.isNotEmpty() && tool !in DATA_TOOLS }?.let { " in " + quoting.bare(it, LABEL_CUT) }.orEmpty()
        val result = if (outcome is Outcome.DataOk) Outcome.items(outcome.count) else outcome.words(quoting)
        val line = "Step $step: ${action()}$app → $result."
        if (line.length <= SUMMARY_LIMIT) return line
        // A cut inside quoted text closes the quote, so that the next line can never read as screen text.
        val cut = safeCut(line, SUMMARY_LIMIT - 2) + "…"
        return if (openQuote(cut)) "$cut\"" else cut
    }

    /** "tapped "Send" (Button) → another screen" */
    fun lastLine(): String = "${action()} → ${outcome.short(quoting)}"

    private fun action(): String {
        val verb = VERBS[tool] ?: tool
        val named = target?.let { " " + cutShown(it.shownLabel) + " (" + (if (it.ocr) "OCR" else ScreenText.shortClass(it.className)) + ")" }.orEmpty()
        // The detail can hold an app's label or the model's words, so it is escaped like screen text (review 3 M3).
        val more = detail?.trim()?.takeIf { it.isNotEmpty() }?.let { " " + ScreenText.escape(it) }.orEmpty()
        return verb + named + more
    }

    override fun toString(): String = "StepResult(step=$step, tool=$tool, outcome=${outcome::class.simpleName}, target=${target != null})"

    companion object {
        const val SUMMARY_LIMIT = 160
        const val LABEL_CUT = 40

        /** The result of a step that Kestrel handed over and the owner did. */
        const val OWNER_DID_IT = "The owner did this step by hand."

        /**
         * Step [step]'s result line with Kestrel's [words]: every step's line names its step, so that the model cites
         * the number of the step that did a checklist item, never the number of the observation that shows it, which is
         * the next step's (design 7.2 of sub-project 7; D21).
         */
        fun line(step: Int, words: String): String = "$LINE_PREFIX$step$LINE_AFTER_STEP$words"

        /**
         * The words of a result line that [line] made, without its "Result (step N): ", as a step row shows them (spec
         * 22.2.1; plan 8B); any other [text] as it is.
         */
        fun words(text: String): String = LINE_START.find(text)?.let { text.substring(it.range.last + 1) } ?: text

        /**
         * What [text], a result line as the model got it, says for the owner's eyes: the line alone, without what follows
         * it for the model, without datamarking's marks and without its step ([words]), cut at the arrow between what the
         * step did and its outcome (`tapped "Send" (Button)` and `another screen`); a line without an arrow has no outcome.
         */
        fun parts(text: String): Pair<String, String?> {
            val line = words(text.lineSequence().first()).replace(Quoting.MARK, ' ').trimEnd('.')
            val arrow = arrow(line) ?: return line to null
            return line.substring(0, arrow) to line.substring(arrow + ARROW.length)
        }

        // The arrow after the action, which is no arrow inside a quoted label.
        private fun arrow(line: String): Int? {
            var index = line.indexOf(ARROW)
            while (index >= 0 && openQuote(line.substring(0, index))) index = line.indexOf(ARROW, index + 1)
            return index.takeIf { it >= 0 }
        }

        private const val ARROW = " → "

        // The line's parts around its step's number, one source for [line] and [words].
        private const val LINE_PREFIX = "Result (step "
        private const val LINE_AFTER_STEP = "): "
        private val LINE_START = Regex("^" + Regex.escape(LINE_PREFIX) + "\\d+" + Regex.escape(LINE_AFTER_STEP))

        private val VERBS = mapOf(
            Tools.TAP to "tapped",
            Tools.LONG_PRESS to "long-pressed",
            Tools.TYPE_TEXT to "typed into",
            Tools.SCROLL to "scrolled",
            Tools.SWIPE to "swiped",
            Tools.SET_SLIDER to "set",
            Tools.BACK to "went back",
            Tools.HOME to "went home",
            Tools.OPEN_APP to "opened",
            Tools.OPEN_URL to "opened a link in",
            Tools.OPEN_DEEP_LINK to "opened a link in",
            Tools.OPEN_SETTINGS to "opened settings:",
            Tools.WAIT to "waited",
            Tools.LOOK_CLOSER to "looked closer",
            Tools.ASK_USER to "asked the owner",
            Tools.SAY to "said something",
            Tools.SEARCH_CONVERSATIONS to "searched past conversations for",
        )

        private val DATA_TOOLS = setOf(
            Tools.FIND_CONTACT, Tools.FIND_MEDIA, Tools.SHARE_MEDIA, Tools.LIST_EVENTS, Tools.CREATE_EVENT, Tools.SET_ALARM, Tools.SET_TIMER,
            Tools.LIST_NOTIFICATIONS, Tools.LIST_SMS, Tools.COMPOSE_SMS, Tools.LIST_CALLS, Tools.GET_LOCATION, Tools.MEDIA_CONTROL, Tools.NAVIGATE,
            Tools.ADD_CONTACT, Tools.DELETE_CONTACT, Tools.SEARCH_CONVERSATIONS, Tools.LIST_ALARMS, Tools.WAIT_FOR_NOTIFICATION,
        ) + Tools.WEB + Tools.FILES

        /** A shown label cut at 40 characters inside its quotes, never inside an escape. */
        private fun cutShown(shown: String): String {
            val open = shown.indexOf('"')
            if (open < 0 || !shown.endsWith('"') || open == shown.length - 1) return shown
            val inner = shown.substring(open + 1, shown.length - 1)
            if (inner.length <= LABEL_CUT) return shown
            return shown.substring(0, open + 1) + safeCut(inner, LABEL_CUT).trimEnd() + "…\""
        }

        /** Whether [text] ends inside a quote: an odd number of quotes that no backslash escapes. */
        private fun openQuote(text: String): Boolean {
            var open = false
            var index = 0
            while (index < text.length) {
                when (text[index]) {
                    '\\' -> index++
                    '"' -> open = !open
                }
                index++
            }
            return open
        }

        /** The first [limit] characters, without a lone backslash or half a surrogate pair at the end. */
        private fun safeCut(text: String, limit: Int): String {
            var end = limit.coerceAtMost(text.length)
            if (end > 0 && Character.isHighSurrogate(text[end - 1])) end--
            var slashes = 0
            while (end - slashes > 0 && text[end - slashes - 1] == '\\') slashes++
            if (slashes % 2 == 1) end--
            return text.substring(0, end)
        }
    }
}
