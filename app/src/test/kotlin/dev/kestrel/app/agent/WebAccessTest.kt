package dev.kestrel.app.agent

import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.datatools.web.SearchAnswer
import dev.kestrel.privacy.web.WebAnswer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private val access = WebAccess(::lease, { address, taskId -> WebAnswer.Status(404).also { requests += address to taskId } })
    private val full = Capabilities.of(dataTools = true, NetworkAccess.FULL)

    @Test
    fun onlyARoundWithWebAccessHasTheWebToolsAndItsRequestsNameItsTask() = runTest {
        assertNull(access.round(Capabilities.of(dataTools = true, NetworkAccess.RESTRICTED), "task-1"))
        assertNull(access.round(Capabilities.of(dataTools = false, NetworkAccess.FULL), "task-1"))

        access.round(full, "task-1")!!.tool.fetch("https://birds.example/")

        assertEquals(listOf("https://birds.example/" to "task-1"), requests)
    }

    @Test
    fun theLeaseIsOpenFromTheRoundsStartToItsReleaseAlsoWhenTheWatcherFails() = runTest {
        var forgotten = 0
        val web = access.round(full, "task-1")!!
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
    fun aSearchServiceIsThereOnlyWhenOneIsConnected() = runTest {
        assertFalse(access.hasSearch)

        val searching = WebAccess(::lease, { _, _ -> WebAnswer.TimedOut }, { SearchAnswer.Found(emptyList()) })

        assertTrue(searching.hasSearch)
        assertEquals(DataResult.Ok(emptyList()), searching.round(full, "task-1")!!.tool.search("kestrels"))
    }
}
