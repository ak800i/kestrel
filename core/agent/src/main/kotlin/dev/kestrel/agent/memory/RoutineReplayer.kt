package dev.kestrel.agent.memory

import dev.kestrel.agent.loop.Done
import dev.kestrel.agent.loop.RunEvents
import dev.kestrel.agent.loop.TaskRun
import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.ParsedCall
import dev.kestrel.agent.tools.ToolArguments
import dev.kestrel.agent.tools.Tools
import dev.kestrel.commands.phone.Contact
import dev.kestrel.commands.phone.ContactMatch
import dev.kestrel.commands.phone.ContactMatcher
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.screen.model.ScreenSignature
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTitle
import dev.kestrel.screen.model.ScreenTree
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Replays a routine without a model (design D23; spec 11.9 and 14.4). Each step reads a fresh snapshot; a step that acts
 * on the screen (a tap, a long press, typing, a scroll, a swipe or back) checks that the screen's signature before it
 * matches the recorded one (the signature has no labels, so a chat with John matches a chat recorded with Ana), while a
 * step that opens an app, a link or a settings page, goes home, waits or calls a data tool runs from any screen, so that
 * a routine that starts by opening its app replays wherever the owner is. A contact or place slot that names an alias
 * takes the alias's saved value. A step finds its element by key, or a slot-dependent target by the slot's value among
 * elements of the recorded class; then the step runs through the agent's own path, with the element check, the safety
 * check, its questions and test mode; and the signature after a step that acts on the screen or opened one, and a
 * slot-dependent title, are checked. A signature
 * leaves out the window's ID, which Android gives each new window, so a routine replays in a later session of the app. A
 * recorded target without a key or a slot (an OCR line) never replays by its old number: the step fails. Each step that
 * ran gets its `ACTION` entry and its ledger line (D24, D25). A mismatch, a pause that withdrew a step, or the owner's words during a wait return the
 * step's [ReplayFailure] with its note for the agent, which goes on from the screen as it is (plan 8H). A touch cancels a
 * replay as it cancels a task. A routine with a tool that the round does not offer, such as a data tool while "Use data
 * tools" is off, or whose steps do not carry out the request word for word ([RoutineRequest]), runs no step at all: the agent
 * takes the task over, and the routine is not counted as failing. An element that is not unique on its screen, such as a
 * row's button, is never replayed. A tap on a switch presses only when the switch does not show the recorded state yet, and
 * its state is checked afterwards ([SwitchStates]).
 */
internal class RoutineReplayer(private val run: TaskRun) {
    /** How a routine's replay ended (spec 11.9 and 22.8.2). */
    sealed interface ReplayEnd {
        /**
         * Every step ran. [checked] is false when the last step brought a screen that the routine did not record, so that
         * nothing checked where the replay ended: the task is done, but the replay is no successful use of the routine.
         */
        data class Ran(val checked: Boolean) : ReplayEnd

        /** The replay stopped at a step, with its [failure]. */
        data class Stopped(val failure: ReplayFailure) : ReplayEnd
    }

    /**
     * [ReplayEnd.Ran] when every step ran; else [ReplayEnd.Stopped] at the step at which the replay stopped, by its
     * [ReplayFault] (plan 8H), with the note `Routine "<name>" failed at step <n> of <m>: <what differed>.` for the agent,
     * the name quoted as data. A step that brought a screen that the routine did not record, as when Kestrel read the
     * window list between two screens (section 9.2), checks no screen after it: the next step checks its recorded screen
     * before it, also a step that runs from any screen, and when it was the last step, the replay ran unchecked.
     */
    suspend fun replay(match: RoutineMatch): ReplayEnd {
        val routine = match.routine
        val total = routine.steps.size
        val values = values(match)
        val toggles = RoutineRequest.toggles(match.said)
        // Whether the step before brought a screen that nobody checked yet.
        var unchecked = false
        fun failedAt(index: Int, fault: ReplayFault, what: String) = ReplayEnd.Stopped(
            ReplayFailure(
                index + 1,
                total,
                fault,
                "Routine ${ScreenText.quote(run.redactor.redact(routine.name), ScreenText.LABEL_LIMIT)} failed at step ${index + 1} of $total: $what.",
            ),
        )
        // The round's own tools bound a routine as they bound the model. This is checked before the first step, so that no
        // routine stops halfway because of a setting.
        val offered = Tools.offered(run.capabilities).map { it.name }
        routine.steps.indexOfFirst { it.tool !in offered }.takeIf { it >= 0 }?.let {
            return failedAt(it, ReplayFault.TOOL_OFF, "the owner's settings turn its tool off, so none of its steps ran")
        }
        // Before the first step too: the agent reads anew what the recorded task had read, and a half of a routine that ran
        // before it would be done twice.
        if (!RoutineRequest.carriedOut(routine.steps, match.said)) {
            return failedAt(0, ReplayFault.OTHER_REQUEST, "its steps are not exactly what the request asks for now, so none of them ran")
        }
        for ((index, step) in routine.steps.withIndex()) {
            fun failed(fault: ReplayFault, what: String) = failedAt(index, fault, what)
            val snapshot = run.fresh()
            val observation = run.observe(snapshot, last = null, targetKey = null)
            if ((step.tool in Tools.ON_SCREEN || unchecked) && step.before != null && !step.before.sameScreen(observation.signature)) {
                return failed(ReplayFault.SCREEN_BEFORE, "the screen before it was not the recorded one")
            }
            val key = step.key?.let { SwitchStates.find(snapshot, it) ?: it }
            if (step.labelSlot == null && key != null && !unique(snapshot, key)) {
                return failed(ReplayFault.NOT_UNIQUE, "its element is one of several like it")
            }
            val arguments = arguments(step, key, routine, values, observation.table) ?: return failed(ReplayFault.NO_ELEMENT, "its element was not on the screen")
            val call = (ToolArguments.parse(step.tool, arguments, observation.table, run.vault, run.capabilities) as? ParsedCall.Valid)?.call
                ?: return failed(ReplayFault.ARGUMENTS, "its arguments did not fit the screen")
            val started = run.ports.clock.elapsedMillis()
            val target = (call as? AgentCall.Tap)?.let { observation.table.entry(it.target) }
            val press = if (toggles) Press.YES else press(step, target?.key?.let { SwitchStates.of(snapshot, it) })
            if (press == Press.UNKNOWN) return failed(ReplayFault.SWITCH_STATE, "it presses a switch, and it is not known which state the switch should show")
            // The step's decisions and its result belong to the routine's own step, which no model chose (plan 8A).
            run.events.calling(RunEvents.routineCall(index + 1), step.tool, index + 1, ofResponse = false)
            if (press == Press.NO) {
                val held = "it was ${if (step.switchedTo == true) "on" else "off"} already, so it was not pressed"
                run.replayed(Done(step.tool, target = target, result = held), started, index + 1)
                continue
            }
            val done = run.execute(call)
            run.replayed(done, started, index + 1)
            if (!done.executed && !done.counted) return failed(ReplayFault.OWNER_SPOKE, "new input arrived before the action")
            if (!done.executed) return failed(ReplayFault.PAUSED, "the task was paused")
            // His words may change the wait or the task (spec 11.7), so the model gets them before anything else runs.
            if (run.ownerKeepsPhone) return failed(ReplayFault.OWNER_SPOKE, checkNotNull(done.last))
            done.outcome?.let { outcome -> ReplayFault.of(outcome)?.let { return failed(it, outcome.words(run.quoting)) } }
            // A step that brought up no screen (a wait, or a data tool that opened nothing) recorded the screen that the owner
            // happened to be on, so only a step that acts on the screen or opened one checks the screen after it; the next
            // step that acts on the screen checks its own screen before it. A screen that is not drawn yet is read once more.
            val after = (done.after ?: run.fresh()).let { if (ScreenTree.betweenScreens(it)) run.fresh() else it }
            val brought = step.tool in Tools.ON_SCREEN || (step.tool !in Tools.WAITS && done.after != null)
            if (brought && step.after != null && !step.after.sameScreen(ScreenSignature.of(after))) {
                return failed(ReplayFault.SCREEN_AFTER, "the screen after it was not the recorded one")
            }
            if (!toggles && step.switchedTo != null && target?.key != null && !shows(step, target.key, after)) {
                return failed(ReplayFault.STEP_FAILED, "the switch did not show the asked state after it")
            }
            // Unchecked until a step checks a screen: one that brought a screen and recorded it, or whose recorded screen
            // before it was checked; a later step that checks nothing, such as a wait without one, leaves it so.
            unchecked = if (brought) step.after == null else unchecked && step.before == null
            val titleSlot = step.titleSlot
            if (titleSlot != null) {
                val window = ScreenTree.frontWindow(after) ?: return failed(ReplayFault.NO_APP, "no app was in front")
                val title = ScreenTitle.of(after, window, run.label(window.packageName), withRule3 = false)
                if (title == null || !names(routine, titleSlot, values[titleSlot].orEmpty(), listOf(title))) {
                    return failed(ReplayFault.TITLE, "the screen's title was not the one asked for")
                }
            }
        }
        return ReplayEnd.Ran(checked = !unchecked)
    }

    // A contact or place slot that names an alias takes the alias's saved value ("my brother = contact John Smith" gives
    // "John Smith", "the office = …" its address), as `find_contact` and `navigate` resolve aliases (D22, D23).
    private fun values(match: RoutineMatch): Map<String, String> = match.values.mapValues { (slot, value) ->
        val type = match.routine.slots.firstOrNull { it.name == slot }?.type
        if (type == SlotType.CONTACT || type == SlotType.PLACE) run.memory.alias(value, exact = true)?.takeIf { it.isNotBlank() } ?: value else value
    }

    // The recorded arguments with each slot's value, and the target's number in the newest observation.
    private fun arguments(step: RoutineStep, key: String?, routine: Routine, values: Map<String, String>, table: ObservationTable): JsonObject? {
        val filled = (step.arguments ?: JsonObject(emptyMap())).mapValues { (_, value) ->
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return@mapValues value
            JsonPrimitive(fill(text, values))
        }.toMutableMap()
        if (step.tool == Tools.TYPE_TEXT && step.text != null) filled["text"] = JsonPrimitive(fill(step.text, values))
        val slot = step.labelSlot
        val entry = when {
            slot != null -> {
                val candidates = table.entries.filter { it.className == step.className && !it.label.isNullOrBlank() }
                candidates.singleOrNull { names(routine, slot, values[slot].orEmpty(), listOfNotNull(it.label)) } ?: return null
            }
            key != null -> table.byKey(key) ?: return null
            "target" in filled -> return null
            else -> null
        }
        if (entry != null) filled["target"] = JsonPrimitive(entry.number)
        return JsonObject(filled)
    }

    private enum class Press { YES, NO, UNKNOWN }

    // Whether [step] presses its element, which shows [now]. A row that opened another screen when it was recorded is no
    // switch then, and a chosen radio button that closed its dialog is pressed again, which leaves it chosen.
    private fun press(step: RoutineStep, now: SwitchStates.Reading?): Press = when {
        step.tool != Tools.TAP -> Press.YES
        step.switchedTo == null -> if (now == null || (!now.own && step.leaves)) Press.YES else Press.UNKNOWN
        now?.on == null -> Press.UNKNOWN
        now.on != step.switchedTo || (now.radio && step.leaves) -> Press.YES
        else -> Press.NO
    }

    // Whether the recorded step brought another screen.
    private val RoutineStep.leaves: Boolean get() = before != null && after != null && !before.sameScreen(after)

    // Whether the switch with [key] shows the recorded state: on [after], or on a second look, because a radio takes a
    // moment to turn on. A switch that went with its screen, such as a dialog's, was checked by that screen.
    private suspend fun shows(step: RoutineStep, key: String, after: ScreenSnapshot): Boolean {
        val now = SwitchStates.of(after, key) ?: return step.leaves
        return now.on == step.switchedTo || SwitchStates.of(run.fresh(), key)?.on == step.switchedTo
    }

    // Whether the element with [key] is the only one of its kind: no other element of the screen has the same package, ID,
    // label and class, and it is no control of a list's row that another row can have too.
    private fun unique(snapshot: ScreenSnapshot, key: String): Boolean {
        val index = snapshot.elements.indexOfFirst { it.key == key }
        if (index < 0) return true
        val kind = key.substringBeforeLast('|')
        if (snapshot.elements.count { it.key.substringBeforeLast('|') == kind } > 1) return false
        val around = ScreenTree.ancestors(snapshot, index).map { snapshot.elements[it] }
        val listed = around.any { it.scrollable || it.listRow != null }
        val label = snapshot.elements[index].label.orEmpty()
        // The switch of a settings row bears the row's own name, so it is no other row's.
        val named = around.filter { it.clickable }.all { row -> row.label == label || row.label.orEmpty().startsWith("$label ") }
        return !listed || (named && !RoutineRequest.namesAControl(label))
    }

    // Whether [value] names [labels], letter by letter after the fold: a contact's first name finds its full name, as
    // "call X" does; another slot's value is the whole label.
    private fun names(routine: Routine, slot: String, value: String, labels: List<String>): Boolean {
        if (routine.slots.firstOrNull { it.name == slot }?.type == SlotType.CONTACT) {
            return ContactMatcher.exact(value, listOf(Contact(0, labels, emptyList(), starred = false))) is ContactMatch.One
        }
        return labels.any { Normalizer.normalize(it) == Normalizer.normalize(value) }
    }

    private fun fill(text: String, values: Map<String, String>): String =
        values.entries.fold(text) { acc, (slot, value) -> acc.replace("{$slot}", value) }

    override fun toString(): String = "RoutineReplayer"
}
