package dev.kestrel.agent

import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** What a run says that it is doing (spec 8.9), through the goal around it. */
class DoingRunTest {
    private fun finish(summary: String, evidence: String) =
        call("finish", null, null, null, "summary" to summary, "evidence" to listOf(mapOf("target" to mapOf("label" to evidence))))

    private fun sending(answer: ConfirmEnd, last: JsonObject = finish("Told Ana that you're late.", "I'm late")) = Harness(
        Screens.chat("Ana Petrović", "Hi"),
        listOf(
            call("type_text", "Type a message…", null, null, "text" to "I'm late", "reason" to "Typing I'm late to Ana", "category" to "typing_request"),
            call("tap", "Send", "Button", null, "reason" to "Sending I'm late to Ana", "category" to "sending"),
            last,
        ),
    ).apply {
        screen.onTap("Send", Screens.chat("Ana Petrović", "Hi", "I'm late"))
        owner.confirms += answer
    }

    // Privacy: the reason of both calls holds the message's body, which is too short to look like a quotation.
    @Test
    fun aStepThatTypesOrSendsNamesItsFieldAndItsAppAndNeverTheMessage() = runTest {
        val harness = sending(ConfirmEnd.YES)

        harness.run("Send Ana a message that I'm late")

        assertEquals(listOf("Typing into \"Type a message\" in Kestrel fixtures", "Sending in Kestrel fixtures"), harness.goal.doings)
    }

    // The labels of a suggested reply's chip and of a chat's row are messages, although both are buttons.
    @Test
    fun aButtonThatShowsAMessageIsNeverNamed() = runTest {
        val screen = ScreenBuilder.screen("dev.kestrel.testapp", "Messages") {
            button("I'm running late", 1800, viewId = "suggestion_chip")
            button("Ana: I quit", 400, viewId = "chat_row")
            button("Save", 900, viewId = "save")
        }
        val taps = listOf("I'm running late", "Ana: I quit", "Save").map { call("tap", it, null, null, "reason" to "Tapping $it", "category" to "reading") }
        val harness = Harness(screen, taps + call("fail", null, null, null, "reason" to "Stopped"))

        harness.run("Look at my messages")

        assertEquals(listOf("Tapping in Kestrel fixtures", "Tapping in Kestrel fixtures", "Tapping Save in Kestrel fixtures"), harness.goal.doings)
    }

    @Test
    fun aStepThatTheOwnerDeclinedIsNeverSaid() = runTest {
        val harness = sending(ConfirmEnd.NO)

        harness.run("Send Ana a message that I'm late")

        assertEquals(1, harness.goal.doings.size)
    }

    // The safety check let the step run, and the press itself failed: nothing reached the app.
    @Test
    fun aStepWhoseActionFailedIsNeverSaid() = runTest {
        val harness = sending(ConfirmEnd.YES, last = call("fail", null, null, null, "reason" to "Stopped"))
        harness.screen.outcome = { action -> ActionOutcome(done = action !is ScreenAction.Tap, method = "fake") }

        harness.run("Send Ana a message that I'm late")

        assertEquals(1, harness.goal.doings.size)
    }

    // A link can carry a message, and an app can be opened for one, so both are named by the app alone.
    @Test
    fun openingAnAppOrALinkNamesTheAppAlone() = runTest {
        val harness = Harness(
            Screens.chats(),
            listOf(
                call("open_app", null, null, null, "name" to "Viber", "reason" to "Opening Viber to tell Ana I'm late"),
                call("open_deep_link", null, null, null, "uri" to "viber://chats", "reason" to "Writing I'm late to Ana"),
                call("fail", null, null, null, "reason" to "Stopped"),
            ),
        )
        harness.screen.resolver = { "com.viber.voip" }

        harness.run("Tell Ana I'm late on Viber")

        assertEquals(listOf("Opening Viber", "Opening Viber"), harness.goal.doings)
    }
}
