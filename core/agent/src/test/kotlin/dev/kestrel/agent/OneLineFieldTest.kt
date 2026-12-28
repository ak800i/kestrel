package dev.kestrel.agent

import dev.kestrel.agent.loop.OneLineText
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.FakeScreen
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

    // A chat whose compose field has one line and holds [held], where the task types [text] at [at], does [then] and claims it.
    private fun compose(held: String, text: String, at: TextPlace, vararg then: kotlinx.serialization.json.JsonObject): Harness {
        val chat = Screens.chat("Ana Petrović", "Which gate?", typed = held)
        return Harness(
            chat,
            listOf(
                call(
                    "type_text", "Type a message…", null, null,
                    "text" to text, "at" to at.wire, "reason" to "write it", "category" to "typing_request",
                ),
                *then,
                call("finish", null, null, null, "summary" to "Wrote it.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Which gate?")))),
            ),
        ).apply { screen.oneLineFields += chat.elements.single { it.editable }.key }
    }

    private fun shown(harness: Harness): String? = harness.screen.current!!.elements.single { it.editable }.text

    private fun audited(harness: Harness): String = harness.text(harness.model.audits.single())

    // Review of release 1.3.3: "Gate 1" and "\n2 bags" became "Gate 12 bags", which the check before a send took as typed.
    @Test
    fun aLineBreakBetweenTheFieldsTextAndTheAddedTextIsRefusedAndTheAuditReadsNoTyping() = runTest {
        for ((text, at) in listOf("\n2 bags" to TextPlace.END, "2 bags\r\n" to TextPlace.START)) {
            val harness = compose("Gate 1", text, at)

            harness.run("Add my 2 bags to the message to Ana, but don't send it")

            assertEquals(at.wire, emptyList<String>(), typed(harness))
            assertEquals(at.wire, "Gate 1", shown(harness))
            assertTrue(harness.requestText(1), OneLineText.REFUSED in harness.requestText(1))
            assertFalse(audited(harness), "It typed" in audited(harness))
        }
    }

    @Test
    fun aLineBreakThatJoinsNothingIsLeftOutAndTheAuditReadsWhatWentIntoTheField() = runTest {
        val cases = listOf(
            Triple("", "\n2 bags", TextPlace.END) to "2 bags",
            Triple("", "2 bags\n", TextPlace.START) to "2 bags",
            Triple("Gate 1", "\n2 bags\n", TextPlace.WHOLE) to "2 bags",
            Triple("Gate 1", ", 2 bags\n", TextPlace.END) to "Gate 1, 2 bags",
            Triple("Gate 1", "\n2 bags, ", TextPlace.START) to "2 bags, Gate 1",
        )
        for ((case, field) in cases) {
            val (held, text, at) = case
            val harness = compose(held, text, at)

            harness.run("Write my 2 bags to Ana, but don't send it")

            assertEquals(field, shown(harness))
            assertTrue(harness.requestText(1), OneLineText.LEFT_OUT in harness.requestText(1))
            val place = if (at == TextPlace.WHOLE) "" else " at the ${at.wire}"
            assertTrue(audited(harness), "It typed \"${text.trim('\n')}\"$place. ${OneLineText.LEFT_OUT}" in audited(harness))
        }
    }

    @Test
    fun theAuditReadsNoTypingThatFailed() = runTest {
        val harness = compose("Gate 1", ", 2 bags", TextPlace.END)
        harness.screen.outcome = { ActionOutcome(done = false, reason = "The text field didn't take the change.") }

        harness.run("Add my 2 bags to the message to Ana, but don't send it")

        assertFalse(audited(harness), "It typed" in audited(harness))
    }

    // [compose] with an app that brings back its draft "Gate 1" once the typing gives the empty field the focus.
    private fun draft(text: String, at: TextPlace, vararg then: kotlinx.serialization.json.JsonObject): Harness = compose("", text, at, *then).apply {
        val key = screen.oneLineFields.single()
        screen.beforeAct = { action -> if (action is ScreenAction.SetText) screen.current = FakeScreen.typed(screen.current!!, key, "Gate 1") }
    }

    // Second review of release 1.3.3: the line break was judged by the empty field that the snapshot showed, and the text then
    // went beside the draft, so that the field held "Gate 12 bags".
    @Test
    fun aDraftThatTheFocusBringsBackStopsTheTypingAndTheAuditReadsNone() = runTest {
        val cases = listOf("\n2 bags" to TextPlace.END, "2 bags\n" to TextPlace.START, "2 bags" to TextPlace.END, "2 bags" to TextPlace.START, "2 bags" to TextPlace.WHOLE)
        val harnesses = cases.map { (text, at) -> draft(text, at) }

        harnesses.forEach { it.run("Add my 2 bags to the message to Ana, but don't send it") }

        assertEquals(cases.map { "Gate 1" }, harnesses.map(::shown))
        for (harness in harnesses) {
            assertTrue(harness.requestText(1), FakeScreen.HELD_CHANGED in harness.requestText(1))
            assertFalse(harness.requestText(1), OneLineText.LEFT_OUT in harness.requestText(1))
            assertFalse(audited(harness), "It typed" in audited(harness))
        }
    }

    @Test
    fun aTextThatWasNotAddedIsNoTypedTextForTheCheckBeforeASend() = runTest {
        val harness = draft("\n2 bags", TextPlace.END, call("tap", "Send", null, null, "reason" to "send it", "category" to "sending"))
        // One yes for the typing and one for the send.
        harness.owner.confirms += listOf(ConfirmEnd.YES, ConfirmEnd.YES)

        harness.run("Send Ana the message")

        assertFalse(harness.requestText(2), "not the text that I typed" in harness.requestText(2))
        assertEquals("Gate 1", harness.owner.confirmations.last().content)
    }

    // The app changed the field in the moment of the write, which only the editor's read-back finds: the joined text is not
    // the text that the task typed, so the check before a send stops it.
    @Test
    fun aTextThatTheAppJoinedDuringTheTypingIsNotSent() = runTest {
        val harness = compose("", "\n2 bags", TextPlace.END, call("tap", "Send", null, null, "reason" to "send it", "category" to "sending"))
        val key = harness.screen.oneLineFields.single()
        harness.screen.outcome = { action ->
            if (action is ScreenAction.SetText) harness.screen.current = FakeScreen.typed(harness.screen.current!!, key, "2 bagsGate 1")
            ActionOutcome(done = action !is ScreenAction.SetText, reason = "The field's text changed during the typing.")
        }
        harness.owner.confirms += listOf(ConfirmEnd.YES, ConfirmEnd.YES)

        harness.run("Send Ana the message")

        assertTrue(harness.requestText(2), "not the text that I typed" in harness.requestText(2))
        assertEquals(emptyList<ScreenAction>(), harness.screen.actions.filterIsInstance<ScreenAction.Tap>())
        assertFalse(audited(harness), "It typed" in audited(harness))
    }
}
