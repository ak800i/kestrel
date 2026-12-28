package dev.kestrel.app.agent

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.agent.port.ProviderSearch
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.privacy.web.Rendering
import dev.kestrel.privacy.web.WebAnswer
import dev.kestrel.providers.search.WebSearchOutcome
import dev.kestrel.providers.search.WebSearchReply
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The web lease of a round (D55; spec 13.1): the gateway is open for the web only while a round with Full access runs. */
class WebAccessTest {
    private var open = 0
    private val requests = mutableListOf<Pair<String, String>>()

    private fun lease(): AutoCloseable {
        open++
        return AutoCloseable { open-- }
    }

    private val access = WebAccess(::lease, { address, taskId -> WebAnswer.Status(404).also { requests += address to taskId } }, { _, _ -> Rendering.TimedOut })
    private val full = Capabilities.of(dataTools = true, NetworkAccess.FULL)

    @Test
    fun onlyARoundWithWebAccessHasTheWebToolsAndItsRequestsNameItsTask() = runTest {
        assertNull(access.round(Capabilities.of(dataTools = true, NetworkAccess.RESTRICTED), "task-1", null))
        assertNull(access.round(Capabilities.of(dataTools = false, NetworkAccess.FULL), "task-1", null))

        access.round(full, "task-1", null)!!.tool.fetch("https://birds.example/")

        assertEquals(listOf("https://birds.example/" to "task-1"), requests)
    }

    @Test
    fun theLeaseIsOpenFromTheRoundsStartToItsReleaseAlsoWhenTheWatcherFails() = runTest {
        var forgotten = 0
        val web = access.round(full, "task-1", null)!!
        assertEquals(0, open)
        web.open()
        assertEquals(1, open)

        val failed = runCatching { releaseRound(web, stopWatcher = { throw IllegalStateException() }, forgetTask = { forgotten++ }) }

        assertTrue(failed.exceptionOrNull() is IllegalStateException)
        assertEquals(0, open)
        assertEquals(1, forgotten)
        releaseRound(web, stopWatcher = {}, forgetTask = {})
        assertEquals(0, open)
    }

    @Test
    fun aSearchNamesTheRoundsTaskAndARoundWithoutWebAccessDoesNotAskForOne() = runTest {
        val searched = mutableListOf<Pair<String, String>>()
        val service = ProviderSearch { query, taskId -> WebSearchReply(WebSearchOutcome.Found(emptyList())).also { searched += query to taskId } }
        var asked = 0
        val model = object : ModelPort by ScriptedModel(emptyList()) {
            override suspend fun webSearch(): ProviderSearch = service.also { asked++ }
        }

        assertNull(WebAccess.search(AgentSettings(datamarking = false, network = NetworkAccess.RESTRICTED), model))
        assertNull(WebAccess.search(AgentSettings(datamarking = false, network = NetworkAccess.FULL, dataTools = false), model))
        assertEquals(0, asked)
        val search = WebAccess.search(AgentSettings(datamarking = false, network = NetworkAccess.FULL), model)
        assertEquals(DataResult.Ok(emptyList()), access.round(full, "task-1", search)!!.tool.search("kestrels") {})
        assertEquals(listOf("kestrels" to "task-1"), searched)
    }

    // Review of Task 7: the page reader's process starts only when it is asked for a page, so a round that never asks starts none.
    @Test
    fun aRestrictedRoundStartsNoPartOfTheWebAndAFullOneNoPageReaderBeforeItNeedsIt() = runTest {
        val started = mutableListOf<String>()
        val plain = WebAnswer.Page("https://birds.example/", "text/html", Charsets.UTF_8, "<p>They hover.</p>".toByteArray(), cut = false)
        val access = WebAccess({ lease().also { started += "lease" } }, { _, _ -> plain.also { started += "client" } }, { _, _ -> Rendering.TimedOut.also { started += "page reader" } })
        val model = object : ModelPort by ScriptedModel(emptyList()) {
            override suspend fun webSearch(): ProviderSearch? = null.also { started += "search" }
        }
        suspend fun round(network: NetworkAccess) {
            val settings = AgentSettings(datamarking = false, network = network)
            val web = access.round(Capabilities.of(settings), "task-1", WebAccess.search(settings, model))
            web?.open()
            web?.tool?.fetch("https://birds.example/")
            releaseRound(web, stopWatcher = {}, forgetTask = {})
        }

        round(NetworkAccess.RESTRICTED)
        assertEquals(emptyList<String>(), started)
        round(NetworkAccess.FULL)
        assertEquals(listOf("search", "lease", "client"), started)
    }

    @Test
    fun aPageThatItsScriptsWriteIsRenderedForItsTask() = runTest {
        val page = WebAnswer.Page("https://birds.example/", "text/html", Charsets.UTF_8, "<script>write()</script>".toByteArray(), cut = false)
        val rendered = mutableListOf<Pair<WebAnswer.Page, String>>()
        val access = WebAccess(::lease, { _, _ -> page }, { asked, taskId -> Rendering.TimedOut.also { rendered += asked to taskId } })

        access.round(full, "task-1", null)!!.tool.fetch("https://birds.example/")

        assertEquals(listOf(page to "task-1"), rendered)
    }
}
