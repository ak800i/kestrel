package dev.kestrel.agent

import dev.kestrel.agent.loop.OneLineText
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.safety.TextPlace
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A line break in the text of `type_text` for a field of one line (spec 11.4). */
class OneLineFieldTest {
    private val stop = call("fail", null, null, null, "reason" to "Stop.")

    private fun type(text: String, vararg more: Pair<String, Any?>) =
        call("type_text", "Search", null, null, "text" to text, "reason" to "Searching", "category" to "typing_request", *more)

    private fun search(text: String?, vararg results: String) = ScreenBuilder.screen("com.example.tracks") {
        field("Search", text, 100, focused = true)
        results.forEachIndexed { index, name -> text(name, 400 + index * ScreenBuilder.ROW) }
    }

    // A track list that filters by its search field's exact text, as the recorded app does.
    private fun tracks(vararg calls: kotlinx.serialization.json.JsonObject, oneLine: Boolean = true): Harness {
        val first = search(null, "Morning track", "Bike track")
        val key = first.elements.single { it.editable }.key
        return Harness(first, calls.toList() + stop).apply {
            if (oneLine) screen.oneLineFields += key
            screen.on({ action, _ -> action is ScreenAction.SetText }) { shown: ScreenSnapshot ->
                val action = screen.actions.last() as ScreenAction.SetText
                val text = action.place.result(shown.element(key)?.text.orEmpty(), action.text)
                if (text == "running") search(text, "Morning track") else search(text)
            }
        }
    }

    private fun typed(harness: Harness) = harness.screen.actions.filterIsInstance<ScreenAction.SetText>().map { it.text }

    // Recorded: a search for "running" with a trailing line break gave no result, and without it the right ones.
    @Test
    fun aLineBreakAtTheEndIsLeftOutOfAOneLineSearchFieldAndTheResultSaysSo() = runTest {
        val harness = tracks(type("running\n"))

        harness.run("How many running tracks do I have?")

        assertEquals(listOf("running"), typed(harness))
        val result = harness.requestText(1)
        assertTrue(result, OneLineText.LEFT_OUT in result)
        assertTrue(result, "Morning track" in result.substringAfter("Observation 2"))
    }

    @Test
    fun aLineBreakBetweenWordsOrAloneIsRefusedAndNothingIsTyped() = runTest {
        val harness = tracks(type("running\r\nhiking"), type("\n", "at" to "end"))

        harness.run("Search for running and hiking")

        assertEquals(emptyList<String>(), typed(harness))
        assertTrue(harness.requestText(1), OneLineText.REFUSED in harness.requestText(1))
        assertEquals(2, harness.requestText(2).lines().count { it.startsWith("Result (step") && OneLineText.REFUSED in it })
    }

    @Test
    fun aFieldOfMoreLinesGetsItsLineBreaks() = runTest {
        val harness = tracks(type("running\n"), type("\nhiking", "at" to TextPlace.END.wire), oneLine = false)

        harness.run("Write running and hiking")

        assertEquals(listOf("running\n", "\nhiking"), typed(harness))
        assertFalse(OneLineText.LEFT_OUT in harness.lastRequestText())
    }
}
