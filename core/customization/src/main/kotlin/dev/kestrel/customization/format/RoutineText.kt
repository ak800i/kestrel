package dev.kestrel.customization.format

import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.tools.Tools
import kotlinx.serialization.json.JsonPrimitive

/**
 * A routine's steps as the review shows them above its JSON (spec 22.3.4 and 22.6.4; plan 8F): one sentence a step, in
 * Kestrel's words by its tool, with a tapped element's label as the step recorded it (as the task's observation showed it:
 * quoted and cut), a typed text quoted, and `{slot}` where a slot stands, such as "Open Viber." and "Tap the chat of
 * {contact}.". The screen numbers them.
 */
object RoutineText {
    private const val NO_LABEL = "(no label)"

    // A data tool's or another tool's action in Kestrel's words, by the tool's name.
    private val ACTIONS = mapOf(
        Tools.FIND_CONTACT to "Find a contact",
        Tools.FIND_MEDIA to "Find photos and videos",
        Tools.SHARE_MEDIA to "Share photos and videos",
        Tools.LIST_EVENTS to "List the calendar's events",
        Tools.CREATE_EVENT to "Add an event to the calendar",
        Tools.SET_ALARM to "Set an alarm",
        Tools.SET_TIMER to "Set a timer",
        Tools.LIST_ALARMS to "List the clock's alarms",
        Tools.LIST_NOTIFICATIONS to "List the notifications",
        Tools.LIST_SMS to "List the text messages",
        Tools.COMPOSE_SMS to "Write a text message",
        Tools.LIST_CALLS to "List the calls",
        Tools.GET_LOCATION to "Find the phone's location",
        Tools.MEDIA_CONTROL to "Control the media that plays",
        Tools.NAVIGATE to "Start navigation",
        Tools.ADD_CONTACT to "Add a contact",
        Tools.DELETE_CONTACT to "Delete a contact",
        Tools.LOOK_CLOSER to "Look closer at the screen",
        Tools.SEARCH_CONVERSATIONS to "Search the past conversations",
    )

    fun steps(routine: Routine): List<String> = routine.steps.map(::sentence)

    private fun sentence(step: RoutineStep): String {
        val action = when (step.tool) {
            Tools.OPEN_APP -> "Open ${argument(step, "name") ?: "an app"}"
            Tools.OPEN_URL -> "Open the link ${argument(step, "url").orEmpty()}".trimEnd()
            Tools.OPEN_DEEP_LINK -> "Open the link ${argument(step, "uri").orEmpty()}".trimEnd() + (argument(step, "app")?.let { " in $it" } ?: "")
            Tools.OPEN_SETTINGS -> "Open the settings page ${argument(step, "page").orEmpty()}".trimEnd()
            Tools.TAP -> "Tap ${target(step)}" + (step.switchedTo?.let { if (it) ", unless it is on" else ", unless it is off" } ?: "")
            Tools.LONG_PRESS -> "Long-press ${target(step)}"
            Tools.SET_SLIDER -> "Move the slider ${target(step)}"
            Tools.TYPE_TEXT -> "Type ${step.text?.let(ScreenText::quoteWhole) ?: "nothing"}" + (step.label?.let { " into $it" } ?: "")
            Tools.SCROLL -> "Scroll ${argument(step, "direction").orEmpty()}".trimEnd() + (step.label?.let { " in $it" } ?: "")
            Tools.SWIPE -> "Swipe ${argument(step, "direction").orEmpty()}".trimEnd() + (step.label?.let { " on $it" } ?: "")
            Tools.BACK -> "Go back"
            Tools.HOME -> "Go to the home screen"
            Tools.WAIT -> argument(step, "seconds")?.let { "Wait up to $it seconds" } ?: "Wait"
            Tools.WAIT_FOR_TIME -> argument(step, "clock")?.let { "Wait until $it" } ?: "Wait ${argument(step, "seconds").orEmpty()} seconds"
            else -> (ACTIONS[step.tool] ?: "Use ${step.tool}") + slotArguments(step)
        }
        return action + (step.titleSlot?.let { ", then see the screen of {$it}" } ?: "") + "."
    }

    // The element that a step acts on: the contact's row that a slot finds, or its recorded label.
    private fun target(step: RoutineStep): String = step.labelSlot?.let { "the chat of {$it}" } ?: step.label ?: NO_LABEL

    private fun argument(step: RoutineStep, name: String): String? = (step.arguments?.get(name) as? JsonPrimitive)?.content

    // A data tool's arguments that hold a slot, which show what the routine fills in each time.
    private fun slotArguments(step: RoutineStep): String {
        val slotted = step.arguments.orEmpty().mapNotNull { (name, value) ->
            (value as? JsonPrimitive)?.takeIf { it.isString && '{' in it.content }?.let { "$name ${it.content}" }
        }
        return if (slotted.isEmpty()) "" else ": " + slotted.joinToString(", ")
    }
}
