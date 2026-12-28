package dev.kestrel.agent

import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.safety.SafetySettings
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The web tools in the loop (D55): what each call sends, and what the owner is asked first. */
class WebToolsTest {
    private val page = DataResult.Ok(listOf(DataLine("page 1 of 1", listOf(DataField("text", "Kestrels hover.")))))
    private val stop = call("fail", null, null, null, "reason" to "Stop.")

    private fun harness(vararg replies: JsonObject, network: NetworkAccess = NetworkAccess.FULL, testMode: Boolean = false, webSearch: Boolean = true): Harness =
        Harness(Screens.chats(), replies.toList() + stop, AgentSettings(SafetySettings(testMode = testMode), datamarking = false, network = network, webSearch = webSearch)).apply {
            data.answer("web_search", page)
            data.answer("web_fetch", page)
        }

    private fun fetch(address: String) = call("web_fetch", null, null, null, "address" to address)

    @Test
    fun aWebResultsNumberIsFetchedAtItsAddressWithoutAQuestion() = runTest {
        val harness = harness(call("web_search", null, null, null, "query" to "kestrel hovering"), fetch("w2"))
        harness.data.webAddresses["w2"] = "https://birds.example/a?id=483920"

        harness.run("Why do kestrels hover?")

        assertEquals(listOf("kestrel hovering", "https://birds.example/a?id=483920"), harness.data.webRequests)
        assertTrue(harness.owner.confirmations.isEmpty())
        assertTrue(harness.lastRequestText().contains("web_fetch w2 → ok (1 item)"))
        assertTrue(harness.lastRequestText().contains("Kestrels hover."))
    }

    @Test
    fun aNumberThatNoWebResultHasFailsAndFetchesNothing() = runTest {
        val harness = harness(fetch("w9"))

        harness.run("Why do kestrels hover?")

        assertTrue(harness.data.webRequests.isEmpty())
        assertTrue(harness.lastRequestText().contains("failed: no web result of this task has the number w9"))
    }

    @Test
    fun anAddressThatTheModelWroteIsFetchedOnlyAfterTheOwnersYes() = runTest {
        val address = "https://birds.example/meet-ana"
        val refused = harness(fetch(address))
        assertEquals(EndReason.DECLINED, refused.run("Why do kestrels hover?").end)
        assertTrue(refused.data.webRequests.isEmpty())

        val agreed = harness(fetch(address))
        agreed.owner.confirms += ConfirmEnd.YES
        agreed.run("Why do kestrels hover?")
        assertEquals(listOf(address), agreed.data.webRequests)
        val asked = agreed.owner.confirmations.single()
        assertEquals("You didn't ask me to send anything. Fetch a page from birds.example? It sends what the address holds.\n$address", asked.question)
        assertFalse(asked.saidWhole)
    }

    @Test
    fun testModeEndsATaskThatWouldSendToTheWeb() = runTest {
        val harness = harness(fetch("https://birds.example/meet-ana"), testMode = true)

        assertEquals(EndReason.TEST_MODE, harness.run("Why do kestrels hover?").end)
        assertTrue(harness.data.webRequests.isEmpty())
    }

    @Test
    fun withoutASearchServiceTheModelIsSentToASearchOnTheScreenAndStillFetches() = runTest {
        val harness = harness(call("web_search", null, null, null, "query" to "kestrels"), fetch("https://birds.example/a"), webSearch = false)

        harness.run("What does birds.example/a say?")

        assertTrue(harness.requestText(1).contains("Kestrel has no web search. Open a search on the screen with open_url"))
        assertEquals(listOf("https://birds.example/a"), harness.data.webRequests)
        assertTrue(harness.model.requests.all { request -> request.tools.none { it.name == "web_search" } && request.tools.any { it.name == "web_fetch" } })
    }

    @Test
    fun withRestrictedAccessTheModelReadsThatWebAccessIsOff() = runTest {
        val harness = harness(call("web_search", null, null, null, "query" to "kestrels"), network = NetworkAccess.RESTRICTED)

        harness.run("Why do kestrels hover?")

        assertTrue(harness.data.calls.isEmpty())
        assertTrue(harness.lastRequestText().contains("Web access is off; the owner can turn it on in Kestrel's settings under Network access."))
        assertTrue(harness.model.requests.all { request -> request.tools.none { it.name.startsWith("web_") } })
    }

    // Review of Task 3: a routine replays without a model, so what the web gave one task never becomes a step of it.
    @Test
    fun noWebStepIsRecordedForARoutine() = runTest {
        val open = call("open_app", null, null, null, "name" to "Viber", "reason" to "Opening Viber")
        val finish = call("finish", null, null, null, "summary" to "They hover.", "evidence" to listOf(mapOf("step" to 2)))
        val harness = Harness(
            Screens.chats(), listOf(call("web_search", null, null, null, "query" to "kestrels"), fetch("w1"), open, finish),
            AgentSettings(SafetySettings(testMode = false), datamarking = false, network = NetworkAccess.FULL, webSearch = true),
        )
        harness.data.answer("web_search", page)
        harness.data.answer("web_fetch", page)
        harness.data.webAddresses["w1"] = "https://birds.example/a"

        val report = harness.run("Why do kestrels hover? Then open Viber")

        assertEquals(EndReason.FINISHED, report.end)
        assertEquals(2, harness.data.webRequests.size)
        assertEquals(listOf("open_app"), report.recording!!.steps.map { it.tool })
    }
}
