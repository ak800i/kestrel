package dev.kestrel.agent.memory

import dev.kestrel.agent.tools.Tools
import dev.kestrel.screen.model.Signature
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** The kinds of a routine's slots (design D23; spec 11.9). */
@Serializable
enum class SlotType { CONTACT, TEXT, PLACE, TIME }

@Serializable
data class Slot(val name: String, val type: SlotType)

/**
 * One step of a recorded task or a routine (design D23): the tool, its target's key, label (as the task's observation
 * showed it: redacted, quoted and cut, which only the routine's request to the model reads) and class, the screen
 * signatures before and after it, the typed text (with placeholders, never a vault value), and the arguments of an
 * `open_*` or data tool. In a routine, `{slot}` markers stand in [text] and in the arguments' strings; [labelSlot] names
 * the slot whose value finds the target (a contact's row) and [titleSlot] the slot that the screen's title after the step
 * must equal (the chat's name). [switchedTo] is the state that a tap on a switch, a check box, a radio button or a tile led
 * to ([SwitchStates], 1.4.1); a routine of an earlier version has none. Keys and labels are screen content, so toString prints only kinds (D32 item 42).
 */
@Serializable
data class RoutineStep(
    val tool: String,
    val key: String? = null,
    val label: String? = null,
    val className: String? = null,
    val packageName: String? = null,
    val category: String? = null,
    val before: Signature? = null,
    val after: Signature? = null,
    val title: String? = null,
    val text: String? = null,
    val arguments: JsonObject? = null,
    val labelSlot: String? = null,
    val titleSlot: String? = null,
    val switchedTo: Boolean? = null,
) {
    override fun toString(): String =
        "RoutineStep(tool=$tool, key=${key != null}, text=${text?.length}, labelSlot=${labelSlot != null}, titleSlot=${titleSlot != null})"
}

/**
 * A saved routine (design D23; spec 11.9): three to five [phrasings] with `{slot}` markers, its [slots] and its [steps].
 * It is stored encrypted in `SettingKey` `ROUTINES`. toString prints only counts (D32 item 42).
 */
@Serializable
data class Routine(
    val name: String,
    val phrasings: List<String>,
    val slots: List<Slot>,
    val steps: List<RoutineStep>,
    val created: Long = 0,
) {
    override fun toString(): String =
        "Routine(nameLength=${name.length}, phrasings=${phrasings.size}, slots=${slots.size}, steps=${steps.size})"

    /**
     * Whether step [index] recorded Android's window list between two screens as its screen after it (design spec, section
     * 9.2): the step acts on the screen of an app ([Tools.ON_SCREEN], with a screen before it that shows an app), and its
     * screen after it shows no app. Kestrel's snapshots gave that list as the screen after a tap that opened another
     * activity, until 1.2.0, and 1.1.0's did too. The shade and the keyguard are real screens without an app. The one step
     * on an app's screen that could reach one is a swipe down that opens the shade, but the agent's swipe starts at an
     * element's or the app window's centre, never at the screen's top edge. Were a swipe to open the shade, it would match
     * this pattern too: its screen after it and the next step's same screen before it would go, so that its replay checks
     * no screen there and stays unchecked until a later step checks one (section 11.9). A step that starts on the shade or
     * the keyguard, or a step that acts on no screen, is not this.
     */
    fun recordedBetweenScreens(index: Int): Boolean {
        val step = steps.getOrNull(index) ?: return false
        return step.tool in Tools.ON_SCREEN && step.before?.packageName != null && step.after != null && step.after.packageName == null
    }

    /**
     * This routine without what its steps recorded between two screens ([recordedBetweenScreens]): such a step's screen
     * after it, and the next step's screen before it when it is the same list; nothing else of the routine changes. Its
     * replay then checks no screen there (spec 11.9).
     */
    fun withoutScreensBetween(): Routine = copy(
        steps = steps.mapIndexed { index, step ->
            val between = recordedBetweenScreens(index)
            val afterBetween = index > 0 && recordedBetweenScreens(index - 1) && step.before == steps[index - 1].after
            step.copy(before = if (afterBetween) null else step.before, after = if (between) null else step.after)
        },
    )
}

/**
 * The steps that a task executed (design D23), kept in memory for 10 minutes after a `FINISHED` end so that "Kestrel,
 * save that as <name>" can use it. [request] is the owner's request, redacted; a task that typed a vault value is never
 * recorded. toString prints only counts.
 */
data class Recording(val request: String, val steps: List<RoutineStep>, val signature: String?) {
    override fun toString(): String = "Recording(requestLength=${request.length}, steps=${steps.size}, signature=${signature != null})"
}
