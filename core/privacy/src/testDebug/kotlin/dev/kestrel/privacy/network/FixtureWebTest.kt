package dev.kestrel.privacy.network

import dev.kestrel.privacy.network.FakeWeb.Companion.PUBLIC
import dev.kestrel.privacy.web.WebAnswer
import dev.kestrel.privacy.web.WebClient
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FixtureWebTest {
    private val web = FakeWeb()
    private val client = WebClient(web.gateway(), "1.4.0")

    init {
        FixtureWeb.pages = { url -> FixtureWeb.Page("text/html", "<p>${url.encodedPath}".encodeToByteArray()).takeIf { url.host == "ferry.test" } }
    }

    @After
    fun close() {
        FixtureWeb.pages = { null }
        FixtureWeb.stop()
        web.close()
    }

    private fun get(address: String): WebAnswer = runBlocking { client.get(address) }

    @Test
    fun aTestHostIsAnsweredWithoutALookupOrAConnection() {
        web.policy.openWeb().use {
            assertEquals("<p>/times", (get("https://ferry.test/times") as WebAnswer.Page).body.decodeToString())
            assertEquals(WebAnswer.Status(404), get("https://other.test/"))
        }

        assertEquals(emptyList<String>(), web.lookups + web.reached)
    }

    @Test
    fun theGatewaysOwnRulesComeFirst() {
        FixtureWeb.watch()

        assertEquals(WebAnswer.Blocked("Web access is not open for ferry.test"), get("https://ferry.test/times"))
        web.policy.openWeb().use { assertEquals(WebAnswer.Blocked("HTTPS is required for ferry.test"), get("http://ferry.test/times")) }

        assertEquals(emptyList<String>(), FixtureWeb.requests())
    }

    @Test
    fun whileItWatchesItKeepsTheWholeAddressOfEveryWebRequestToAnyHost() {
        web.site("news.example.com", PUBLIC)
        repeat(3) { web.answer("x", "Content-Type" to "text/plain") }
        web.policy.openWeb().use {
            get(web.url("news.example.com", "/before"))
            assertNull(FixtureWeb.requests())

            FixtureWeb.watch()
            get(web.url("news.example.com", "/a?q=amber%20falcon"))
            get("https://ferry.test/amber")
            assertEquals(listOf(web.url("news.example.com", "/a?q=amber%20falcon"), "https://ferry.test/amber"), FixtureWeb.requests())

            FixtureWeb.watch()
            assertEquals(emptyList<String>(), FixtureWeb.requests())
            FixtureWeb.stop()
            get(web.url("news.example.com", "/after"))
            assertNull(FixtureWeb.requests())
        }
    }
}
