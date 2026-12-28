package dev.kestrel.agent.memory

import dev.kestrel.agent.Screens
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.tools.Tools
import dev.kestrel.screen.model.ScreenSignature
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which values a routine may use (spec 11.9, 1.4.1): only those that the owner says, a slot fills or an app or Kestrel fixes. */
class RoutineValuesTest {
    private fun step(tool: String, vararg arguments: Pair<String, Any>) = RoutineStep(
        tool,
        arguments = JsonObject(
            arguments.associate { (name, value) ->
                name to when (value) {
                    is Int -> JsonPrimitive(value)
                    is List<*> -> JsonArray(value.map { JsonPrimitive(it as String) })
                    else -> JsonPrimitive(value as String)
                }
            },
        ),
    )

    private fun tap(screen: ScreenSnapshot, label: String) = screen.elements.first { it.label == label }.let {
        RoutineStep(Tools.TAP, key = it.key, label = "\"$label\"", className = it.className, packageName = it.packageName, before = ScreenSignature.of(screen))
    }

    private fun check(expected: Boolean, vararg cases: Pair<String, RoutineStep>) {
        for ((said, step) in cases) assertEquals("$said: ${step.tool} ${step.arguments} ${step.label}", expected, RoutineValues.unestablished(listOf(step), said) == null)
    }

    @Test
    fun aValueThatTheOwnerSaysInAnyFormReplays() = check(
        true,
        "set an alarm for 7" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 0),
        "wake me at half past seven tomorrow" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 30, "date" to "tomorrow"),
        "alarm at 7:30 pm tonight" to step(Tools.SET_ALARM, "hour" to 19, "minute" to 30, "date" to "today"),
        "wake me at 6 on weekdays" to step(Tools.SET_ALARM, "hour" to 6, "minute" to 0, "days" to listOf("monday", "friday")),
        "gym alarm at 6 on mondays" to step(Tools.SET_ALARM, "hour" to 6, "minute" to 0, "label" to "Gym", "days" to listOf("monday")),
        "start a five minute timer" to step(Tools.SET_TIMER, "seconds" to 300),
        "set the brightness to forty percent" to step(Tools.SET_SLIDER, "percent" to 40),
        "set the brightness to maximum" to step(Tools.SET_SLIDER, "percent" to 100),
        "text 064 123 4567 that I'm late" to step(Tools.COMPOSE_SMS, "number" to "+381641234567", "text" to "I'm late"),
        "take me home" to step(Tools.NAVIGATE, "app" to "waze", "to" to "home"),
        "drive to {place}" to step(Tools.NAVIGATE, "app" to "waze", "to" to "{place}"),
        "search google for {text}" to step(Tools.OPEN_URL, "url" to "https://www.google.com/search?q={text}"),
        "open bbc news" to step(Tools.OPEN_URL, "url" to "https://www.bbc.com/news"),
        "show {place} on the map" to step(Tools.OPEN_DEEP_LINK, "uri" to "geo:0,0?q={place}"),
        "find {contact}" to step(Tools.FIND_CONTACT, "name" to "{contact}"),
        "write buy milk" to step(Tools.TYPE_TEXT, "text" to "Buy milk"),
        "write chapter five" to step(Tools.TYPE_TEXT, "text" to "Chapter 5"),
        "pause the music" to step(Tools.MEDIA_CONTROL, "action" to "pause"),
    )

    @Test
    fun aValueThatTheOwnerDoesNotSayDoesNot() = check(
        false,
        "set an alarm for my first meeting tomorrow" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 30, "date" to "tomorrow"),
        "set an alarm for 7" to step(Tools.SET_ALARM, "hour" to 19, "minute" to 0),
        "set an alarm for 7" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 0, "date" to "tomorrow"),
        "set an alarm for 7 on friday" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 0, "date" to "2026-11-27"),
        "set an alarm for 7" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 0, "label" to "Stand-up"),
        "wake me at 6 on my office days" to step(Tools.SET_ALARM, "hour" to 6, "minute" to 0, "days" to listOf("tuesday")),
        "wake me at 6 on weekdays" to step(Tools.SET_ALARM, "hour" to 6, "minute" to 0, "days" to listOf("saturday")),
        "start my tea timer" to step(Tools.SET_TIMER, "seconds" to 180),
        "dim the screen" to step(Tools.SET_SLIDER, "percent" to 20),
        "text {contact} that {text}" to step(Tools.COMPOSE_SMS, "number" to "0641234567", "text" to "{text}"),
        "reply with the address to {contact}" to step(Tools.TYPE_TEXT, "text" to "Main Street 12"),
        "send {text} and the code" to step(Tools.TYPE_TEXT, "text" to "{text} 4821"),
        "open the newest link" to step(Tools.OPEN_URL, "url" to "https://news.example.com/story/4821"),
        "send today's photos to {contact}" to step(Tools.SHARE_MEDIA, "app" to "viber", "items" to listOf("m1")),
        "add lunch at 12:00 to my calendar" to step(Tools.CREATE_EVENT, "title" to "lunch", "start" to "2026-11-21T12:00"),
        "read my messages" to step(Tools.LIST_SMS),
        "do something new" to step("a_later_tool"),
    )

    @Test
    fun anElementThatIsAFixedPartOfItsAppReplays() {
        val quick = ScreenBuilder.screen("com.android.systemui") { button("Flashlight", 300) }
        val compose = ScreenBuilder.screen("com.example.notes") { button("Save", 300) }
        check(
            true,
            "turn on the flashlight" to tap(quick, "Flashlight"),
            "turn on dark mode" to tap(ScreenBuilder.screen("com.android.settings") { button("Display", 300) }, "Display"),
            // Outside every list, under an ID of its own.
            "put the note away" to tap(ScreenBuilder.screen("com.example.notes") { button("Archive", 300, viewId = "archive") }, "Archive"),
            // Named by the request, or a control's common word.
            "save the note" to tap(compose, "Save"),
            "open the chat of ana petrovic" to tap(Screens.chats(), "Ana Petrović"),
            "open {contact}" to tap(Screens.chats(), "Ana Petrović").copy(labelSlot = "contact"),
        )
    }

    @Test
    fun anElementThatTheAppShowedThatDayDoesNot() = check(
        false,
        "open my newest chat" to tap(Screens.chats(), "Ana Petrović"),
        "open my first meeting" to tap(Screens.day(), "Meeting B"),
        // The second of two controls that look alike belongs to a row, and rows move.
        "delete the note" to RoutineStep(Tools.TAP, key = "com.example.notes||Delete|Button|0~2", label = "\"Delete\""),
        "open it" to RoutineStep(Tools.TAP, key = "com.example.notes|||View|3"),
    )

    @Test
    fun theFirstStepWithSuchAValueIsNamed() {
        val steps = listOf(step(Tools.OPEN_APP, "name" to "Clock"), step(Tools.SET_TIMER, "seconds" to 60), step(Tools.SET_TIMER, "seconds" to 90))

        assertEquals(2, RoutineValues.unestablished(steps, "clock timer for a minute"))
    }
}
