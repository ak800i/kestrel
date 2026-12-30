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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which values a routine may use (spec 11.9, 1.4.1): only those that the owner says, a slot fills or an app or Kestrel fixes. */
class RoutineRequestTest {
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
        for ((said, step) in cases) assertEquals("$said: ${step.tool} ${step.arguments} ${step.label}", expected, RoutineRequest.carriedOut(listOf(step), said))
    }

    @Test
    fun aValueThatTheOwnerSaysInAnyFormReplays() = check(
        true,
        "set an alarm for 7" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 0),
        "wake me at half past seven tomorrow" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 30, "date" to "tomorrow"),
        "wake me at seven o'clock" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 0),
        "alarm at 7:30 pm tonight" to step(Tools.SET_ALARM, "hour" to 19, "minute" to 30, "date" to "today"),
        "wake me at 6 on weekdays" to step(Tools.SET_ALARM, "hour" to 6, "minute" to 0, "days" to WEEKDAYS),
        "gym alarm at 6 on mondays" to step(Tools.SET_ALARM, "hour" to 6, "minute" to 0, "label" to "Gym", "days" to listOf("monday")),
        "start a five minute timer" to step(Tools.SET_TIMER, "seconds" to 300),
        "wait 20 seconds" to step(Tools.WAIT_FOR_TIME, "seconds" to 20),
        "wait until 14:33" to step(Tools.WAIT_FOR_TIME, "clock" to "14:33"),
        "then wait for two minutes" to step(Tools.WAIT_FOR_TIME, "seconds" to 120),
        "set the brightness to forty percent" to step(Tools.SET_SLIDER, "percent" to 40).copy(label = "Brightness"),
        "set the brightness to maximum" to step(Tools.SET_SLIDER, "percent" to 100).copy(label = "Brightness"),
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
        "wake me at 6" to step(Tools.SET_ALARM, "hour" to 6, "minute" to 0, "days" to listOf("tuesday")),
        "wake me at 6 on weekdays" to step(Tools.SET_ALARM, "hour" to 6, "minute" to 0, "days" to listOf("saturday")),
        "start my timer" to step(Tools.SET_TIMER, "seconds" to 180),
        "wait a bit" to step(Tools.WAIT_FOR_TIME, "seconds" to 20),
        "wait 20 seconds" to step(Tools.WAIT_FOR_TIME, "seconds" to 30),
        "wait until 14:33" to step(Tools.WAIT_FOR_TIME, "clock" to "14:34"),
        "change the brightness" to step(Tools.SET_SLIDER, "percent" to 20).copy(label = "Brightness"),
        "text {contact} that {text}" to step(Tools.COMPOSE_SMS, "number" to "0641234567", "text" to "{text}"),
        "send the text" to step(Tools.TYPE_TEXT, "text" to "Main Street 12"),
        "send {text}" to step(Tools.TYPE_TEXT, "text" to "{text} 4821"),
        "open the link" to step(Tools.OPEN_URL, "url" to "https://news.example.com/story/4821"),
        "send today's photos to {contact}" to step(Tools.SHARE_MEDIA, "app" to "viber", "items" to listOf("m1")),
        "add lunch at 12:00 to my calendar" to step(Tools.CREATE_EVENT, "title" to "lunch", "start" to "2026-11-21T12:00"),
        "read my messages" to step(Tools.LIST_SMS),
        "open" to step("a_later_tool"),
    )

    @Test
    fun aRequestForMoreThanTheStepDoesIsNotCarriedOut() = check(
        false,
        "in calendar set an alarm 30 minutes before my first meeting after 8 tomorrow" to step(Tools.SET_ALARM, "hour" to 8, "minute" to 0, "date" to "tomorrow"),
        "set an alarm for 7 on the weekdays I work in the office" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 0, "days" to listOf("monday", "friday")),
        "set an alarm for 7 on the weekdays I work" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 0, "days" to WEEKDAYS),
        "wake me at 6 on weekdays" to step(Tools.SET_ALARM, "hour" to 6, "minute" to 0, "days" to listOf("monday", "friday")),
        "wake me at 7 tomorrow" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 0),
        "wake me at 7 on monday" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 0),
        "do not set an alarm for 7" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 0),
        "start a 5 minute timer after lunch" to step(Tools.SET_TIMER, "seconds" to 300),
        "set the brightness to 40 percent for an hour" to step(Tools.SET_SLIDER, "percent" to 40).copy(label = "Brightness"),
        "pause the music in 10 minutes" to step(Tools.MEDIA_CONTROL, "action" to "pause"),
        "close viber" to step(Tools.OPEN_APP, "name" to "Viber"),
        "turn on wifi" to step(Tools.OPEN_SETTINGS, "page" to "wifi"),
        "text {contact} that {text}" to step(Tools.COMPOSE_SMS, "number" to "{contact}", "text" to ""),
    )

    @Test
    fun aRequestThatNamesTheStepsInOtherWordsIsCarriedOut() {
        val tile = ScreenBuilder.screen("com.android.systemui") { button("Flashlight", 300) }
        check(
            true,
            "turn on the flashlight" to tap(tile, "Flashlight"),
            "upali lampu" to tap(tile, "Flashlight"),
            "uključi baterijsku lampu" to tap(tile, "Flashlight"),
            "turn on dark mode" to tap(ScreenBuilder.screen("com.android.settings") { button("Dark theme", 300) }, "Dark theme"),
            "turn off wifi" to tap(ScreenBuilder.screen("com.android.systemui") { button("Wi-Fi", 300) }, "Wi-Fi"),
            "postavi alarm za 7" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 0),
            "probudi me sutra u 7 ujutru" to step(Tools.SET_ALARM, "hour" to 7, "minute" to 0, "date" to "tomorrow"),
            "postavi tajmer na 5 minuta" to step(Tools.SET_TIMER, "seconds" to 300),
            "wake me at 6 every day" to step(Tools.SET_ALARM, "hour" to 6, "minute" to 0, "days" to WEEKDAYS + listOf("saturday", "sunday")),
            "wake me at 6 monday to friday" to step(Tools.SET_ALARM, "hour" to 6, "minute" to 0, "days" to WEEKDAYS),
            "otvori kameru" to step(Tools.OPEN_APP, "name" to "Camera"),
            "open wifi settings" to step(Tools.OPEN_SETTINGS, "page" to "wifi"),
            "can you please skip the song" to step(Tools.MEDIA_CONTROL, "action" to "next"),
        )
        val message = listOf(
            step(Tools.OPEN_APP, "name" to "Viber"),
            RoutineStep(Tools.TAP, key = "com.viber.voip|row|Ivan|ViewGroup|0", labelSlot = "contact"),
            RoutineStep(Tools.TYPE_TEXT, key = "com.viber.voip|compose||EditText|0", text = "{text}"),
            RoutineStep(Tools.TAP, key = "com.viber.voip||Send|Button|0"),
        )
        for (said in listOf("send {contact} a viber message that {text}", "text {contact} on viber that {text}", "pošalji {contact} poruku na viber da {text}")) {
            assertTrue(said, RoutineRequest.carriedOut(message, said))
        }
        assertFalse(RoutineRequest.carriedOut(message, "send {contact} a viber message that {text} after work"))
        assertFalse(RoutineRequest.carriedOut(message, "reply to {contact} on viber that {text}"))
    }

    @Test
    fun anElementThatIsAFixedPartOfItsAppReplays() {
        val notes = ScreenBuilder.screen("com.example.notes") { button("Archive", 300, viewId = "archive") }
        check(
            true,
            // Outside every list, under an ID of its own.
            "press the notes button" to tap(notes, "Archive"),
            // A control's common word, or named by the request.
            "press the notes button" to tap(ScreenBuilder.screen("com.example.notes") { button("Save", 300) }, "Save"),
            "open the chat of ana petrovic" to tap(Screens.chats(), "Ana Petrović"),
            "open {contact}" to tap(Screens.chats(), "Ana Petrović").copy(labelSlot = "contact"),
        )
    }

    @Test
    fun anElementThatTheAppShowedThatDayDoesNot() = check(
        false,
        "open the chat" to tap(Screens.chats(), "Ana Petrović"),
        "open the meeting" to tap(Screens.day(), "Meeting B"),
        "turn on the display" to tap(ScreenBuilder.screen("com.android.settings") { button("Office", 300) }, "Office"),
        // The second of two controls that look alike belongs to a row, and rows move.
        "press delete" to RoutineStep(Tools.TAP, key = "com.example.notes||Delete|Button|0~2", label = "\"Delete\""),
        "delete the message from ana" to RoutineStep(Tools.TAP, key = "com.example.notes||Delete|Button|0", label = "\"Delete\""),
        "open the button" to RoutineStep(Tools.TAP, key = "com.example.notes|||View|0"),
    )

    private companion object {
        val WEEKDAYS = listOf("monday", "tuesday", "wednesday", "thursday", "friday")
    }
}
