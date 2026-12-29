package dev.kestrel.customization.format

import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.memory.Slot
import dev.kestrel.agent.memory.SlotType
import dev.kestrel.screen.model.Region
import dev.kestrel.screen.model.Signature
import dev.kestrel.screen.model.SignaturePart
import dev.kestrel.screen.model.WindowKind
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A routine's file routine.json and its readable steps (main spec 22.6.4 and 22.3.5; section 11.9; plan 8F). */
class RoutineFormatTest {
    private fun read(text: String) = RoutineFormat.read(text.encodeToByteArray())

    private fun problem(routine: Routine) = (RoutineFormat.read(RoutineFormat.write(routine)) as RoutineRead.NotUsed).problem

    private fun arguments(vararg pairs: Pair<String, String>) = buildJsonObject { pairs.forEach { (key, value) -> put(key, value) } }

    private val contact = Slot("contact", SlotType.CONTACT)
    private val valid = Routine("Viber late", listOf("tell {contact} on viber that I'm late"), listOf(contact), listOf(RoutineStep("back")), 1L)

    // Spec 22.6.4: every field of Routine and RoutineStep survives the file, slots of all four types, a step's slots,
    // its signatures, its text, its JSON arguments, and the time it was made.
    @Test
    fun aFullRoutineSurvivesItsFile() {
        val signature = Signature("com.viber.voip", 7, WindowKind.APPLICATION, listOf(SignaturePart("android.widget.TextView", "title", Region.TOP, 2)))
        val routine = Routine(
            name = "Viber late",
            phrasings = listOf("tell {contact} on viber that {text} at {place} by {time}", "viber {contact} {text} {place} {time}"),
            slots = listOf(contact, Slot("text", SlotType.TEXT), Slot("place", SlotType.PLACE), Slot("time", SlotType.TIME)),
            steps = listOf(
                RoutineStep("open_app", arguments = arguments("name" to "Viber", "reason" to "open")),
                RoutineStep(
                    tool = "tap", key = "k-1", label = "\"Mila\"", className = "android.widget.TextView", packageName = "com.viber.voip",
                    category = "reading", before = signature, after = signature.copy(windowId = null), title = "Mila",
                    labelSlot = "contact", titleSlot = "contact",
                ),
                RoutineStep("type_text", text = "{text}, at {place} by {time}"),
                RoutineStep(
                    "navigate",
                    arguments = buildJsonObject {
                        put("to", "{place}")
                        putJsonArray("stops") { add(JsonPrimitive(1)) }
                        putJsonObject("nested") { put("flag", true) }
                    },
                ),
            ),
            created = 1_764_000_000_000L,
        )

        assertEquals(RoutineRead.Used(routine), RoutineFormat.read(RoutineFormat.write(routine)))
    }

    // Spec 22.6.4: the stored form, byte for byte: format first, two spaces, a step on a line of its own, one final LF.
    @Test
    fun aRoutineIsWrittenInItsStoredForm() {
        val routine = Routine(
            "Viber late",
            listOf("tell {contact} on viber that I'm late"),
            listOf(contact),
            listOf(RoutineStep("open_app", arguments = arguments("name" to "Viber")), RoutineStep("tap", label = "\"Mila\"", labelSlot = "contact")),
            1_764_000_000_000L,
        )

        assertEquals(
            "{\n" +
                "  \"format\": 1,\n" +
                "  \"name\": \"Viber late\",\n" +
                "  \"phrasings\": [\"tell {contact} on viber that I'm late\"],\n" +
                "  \"slots\": [{\"name\": \"contact\", \"type\": \"CONTACT\"}],\n" +
                "  \"steps\": [\n" +
                "    {\"tool\": \"open_app\", \"arguments\": {\"name\": \"Viber\"}},\n" +
                "    {\"tool\": \"tap\", \"label\": \"\\\"Mila\\\"\", \"labelSlot\": \"contact\"}\n" +
                "  ],\n" +
                "  \"created\": 1764000000000\n" +
                "}\n",
            RoutineFormat.write(routine).decodeToString(),
        )
    }

    // Plan 8F, "Changes to the design" 10: a newer format, an unknown key in the routine or in a step, no JSON and no text
    // are each not used.
    @Test
    fun aFileOfAnotherFormatOrShapeIsNotUsed() {
        val text = RoutineFormat.write(valid).decodeToString()

        assertEquals(RoutineRead.NotUsed(RoutineProblem.FORMAT), read(text.replace("\"format\": 1", "\"format\": 2")))
        assertEquals(RoutineRead.NotUsed(RoutineProblem.SHAPE), read(text.replace("\"format\": 1,", "\"format\": 1, \"repeat\": true,")))
        assertEquals(RoutineRead.NotUsed(RoutineProblem.SHAPE), read(text.replace("{\"tool\": \"back\"}", "{\"tool\": \"back\", \"delay\": 2}")))
        assertEquals(RoutineRead.NotUsed(RoutineProblem.NOT_JSON), read("{\"format\": 1,"))
        assertEquals(RoutineRead.NotUsed(RoutineProblem.NOT_TEXT), read(text.replace("Viber late", "Viber\u0000late")))
        assertTrue(read(text) is RoutineRead.Used)
    }

    // Spec 11.9 and 22.6.4: the checks of a routine that Kestrel replays, each with its problem.
    @Test
    fun eachCheckOfAReplayedRoutineGivesItsProblem() {
        assertEquals(RoutineProblem.NAME, problem(valid.copy(name = " ")))
        assertEquals(RoutineProblem.NAME, problem(valid.copy(name = "Viber\nlate")))
        assertEquals(RoutineProblem.PHRASINGS, problem(valid.copy(phrasings = emptyList())))
        assertEquals(RoutineProblem.PHRASINGS, problem(valid.copy(phrasings = listOf("tell {who} on viber that I'm late"))))
        assertEquals(RoutineProblem.SLOTS, problem(valid.copy(slots = listOf(contact, contact))))
        assertEquals(RoutineProblem.SLOTS, problem(valid.copy(phrasings = listOf("tell {Contact} late"), slots = listOf(Slot("Contact", SlotType.CONTACT)))))
        assertEquals(RoutineProblem.SLOTS, problem(valid.copy(steps = listOf(RoutineStep("tap", titleSlot = "who")))))
        assertEquals(RoutineProblem.STEPS, problem(valid.copy(steps = emptyList())))
        assertEquals(RoutineProblem.STEPS, problem(valid.copy(steps = listOf(RoutineStep("run_script")))))
        for (tool in listOf("web_search", "web_fetch", "list_files", "delete_file")) assertEquals(tool, RoutineProblem.STEPS, problem(valid.copy(steps = listOf(RoutineStep("back"), RoutineStep(tool)))))
        assertEquals(RoutineProblem.PLACEHOLDER, problem(valid.copy(steps = listOf(RoutineStep("type_text", text = "[OTP_1]")))))
        assertEquals(RoutineProblem.OWN_PHRASE, problem(valid.copy(phrasings = listOf("save that as {contact}"))))
    }

    // Spec 22.3.6: the format has no size limit; the 256 KB are the reads' of outside bytes.
    @Test
    fun aRoutineLargerThanTheFoldersLimitIsStillUsed() {
        val steps = List(300) { RoutineStep("tap", label = "\"" + "x".repeat(1_000) + "\"") }
        val bytes = RoutineFormat.write(valid.copy(steps = steps))

        assertTrue(bytes.size > Limits.ROUTINE)
        assertEquals(RoutineRead.Used(valid.copy(steps = steps)), RoutineFormat.read(bytes))
    }

    // Spec 22.6.4: the review's readable steps, one sentence a step in Kestrel's words, with {slot} where a slot stands.
    @Test
    fun aRoutinesStepsReadInKestrelsWords() {
        val routine = valid.copy(
            steps = listOf(
                RoutineStep("open_app", arguments = arguments("name" to "Viber")),
                RoutineStep("tap", label = "\"Mila\"", labelSlot = "contact", titleSlot = "contact"),
                RoutineStep("type_text", label = "\"Message\"", text = "{text}"),
                RoutineStep("find_contact", arguments = arguments("name" to "{contact}")),
                RoutineStep("back"),
                RoutineStep("wait", arguments = buildJsonObject { put("seconds", 3) }),
            ),
        )

        assertEquals(
            listOf(
                "Open Viber.",
                "Tap the chat of {contact}, then see the screen of {contact}.",
                "Type \"{text}\" into \"Message\".",
                "Find a contact: name {contact}.",
                "Go back.",
                "Wait up to 3 seconds.",
            ),
            RoutineText.steps(routine),
        )
    }
}
