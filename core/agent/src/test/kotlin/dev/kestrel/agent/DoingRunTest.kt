package dev.kestrel.agent

import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** What a run says that it is doing (spec 8.9), through the goal around it. */
class DoingRunTest {
    private fun finish(summary: String, evidence: String) =
        call("finish", null, null, null, "summary" to summary, "evidence" to listOf(mapOf("target" to mapOf("label" to evidence))))

    private fun sending(answer: ConfirmEnd) = Harness(
        Screens.chat("Ana Petrović", "Hi"),
        listOf(
            call("type_text", "Type a message…", null, null, "text" to "I'm late", "reason" to "Typing the message to Ana", "category" to "typing_request"),
            call("tap", "Send", "Button", null, "reason" to "Sending the message to Ana", "category" to "sending"),
            finish("Told Ana that you're late.", "I'm late"),
        ),
    ).apply {
        screen.onTap("Send", Screens.chat("Ana Petrović", "Hi", "I'm late"))
        owner.confirms += answer
    }

    @Test
    fun eachStepSaysWhatItDoesAsItActs() = runTest {
        val harness = sending(ConfirmEnd.YES)

        harness.run("Send Ana a message that I'm late")

        assertEquals(listOf("Typing the message to Ana", "Sending the message to Ana"), harness.goal.doings)
    }

    @Test
    fun aStepThatTheOwnerDeclinedIsNeverSaid() = runTest {
        val harness = sending(ConfirmEnd.NO)

        harness.run("Send Ana a message that I'm late")

        assertEquals(listOf("Typing the message to Ana"), harness.goal.doings)
    }
}
