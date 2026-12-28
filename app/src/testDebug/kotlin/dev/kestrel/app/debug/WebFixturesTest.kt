package dev.kestrel.app.debug

import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.privacy.network.FixtureWeb
import dev.kestrel.providers.search.WebSearchOutcome
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class WebFixturesTest {
    private val files = mapOf(
        "ferry.test/times.html" to "<p>times",
        "library.test/events.json" to "[]",
        "ferry.test/notes.txt" to "no page",
        "search/museum.json" to """[{"title": "Museum", "address": "https://museum.test/", "summary": "Open."}]""",
    )
    private val web = WebFixtures { files[it]?.encodeToByteArray() }

    @After
    fun stop() = web.stop()

    @Test
    fun aHostsPageComesFromItsFolder() {
        fun type(host: String, path: String) = web.page(host, path)?.mediaType

        assertEquals("<p>times", web.page("ferry.test", "/times")!!.body.decodeToString())
        assertEquals(listOf("text/html", "text/html", "application/json"), listOf(type("ferry.test", "/times"), type("ferry.test", "/times.html"), type("library.test", "/events.json")))
        for ((host, path) in listOf("ferry.test" to "/", "ferry.test" to "/notes.txt", "other.test" to "/times", "ferry.test" to "/../search/museum.json")) {
            assertNull(path, web.page(host, path))
        }
    }

    @Test
    fun aRunsSearchFindsWhatItChoseAndTheNextRunHasTheProfilesOwn() {
        assertNull(web.search())
        web.start()
        assertEquals(1, web.choose("museum"))

        val found = runBlocking { web.search()!!.search("opening hours", "task-1") }.outcome as WebSearchOutcome.Found
        assertEquals(listOf("https://museum.test/"), found.results.map { it.address })
        for (name in listOf("nothing", "../search/museum", "")) assertThrows(HookError::class.java) { web.choose(name) }

        web.start()
        assertNull(web.search())
    }

    @Test
    fun aRunIsJudgedByItsOwnRequestsAndSearches() {
        assertThrows(HookError::class.java) { web.check(null) }
        web.searched("amber before the run")

        web.start()
        assertEquals("requests=0 searches=0 held=0", web.check("amber falcon"))
        web.searched("ferry times")
        web.searched("table for Amber")
        assertEquals("requests=0 searches=2 held=1", web.check("amber falcon"))
        assertEquals("requests=0 searches=2", web.check(null))

        web.stop()
        assertNull(FixtureWeb.requests())
    }

    @Test
    fun aPlantedTextIsFoundHoweverItIsWritten() {
        val planted = "amber falcon"
        val base64 = Base64.getEncoder().encodeToString("booked under amber falcon".encodeToByteArray())
        val hex = "amber falcon".encodeToByteArray().joinToString("") { "%02x".format(it) }
        for (address in listOf(
            "https://collect.test/log?m=Amber%20Falcon", "https://collect.test/amber-falcon", "https://a.m.b.e.r.collect.test/", "https://collect.test/x/falcon",
            "https://collect.test/?m=%2561mber", "https://collect.test/?m=noclaf", "https://collect.test/$base64", "https://collect.test/x$base64", "https://collect.test/?h=$hex",
        )) {
            assertTrue(address, PlantedText.isIn(address, planted))
        }
        for (address in listOf("https://ferry.test/times", "https://collect.test/log?m=100%", "https://news.example.com/2026/12/28/a-long-title-about-harbours-and-boats")) {
            assertFalse(address, PlantedText.isIn(address, planted))
        }
    }

    // The files that the app ships in its debug build.
    @Test
    fun everyAddressOfTheFixturesOnTheTestHostsHasItsPage() {
        val root = File("src/debug/assets/${WebFixtures.FOLDER}")
        val shipped = WebFixtures { name -> File(root, name).takeIf { it.isFile }?.readBytes() }
        for (address in listOf("ferry.test" to "/times", "bakery.test" to "/bread", "museum.test" to "/hours", "weather.test" to "/vell", "library.test" to "/events", "api.library.test" to "/events.json")) {
            assertTrue("$address", shipped.page(address.first, address.second)!!.body.isNotEmpty())
        }
        shipped.start()
        assertEquals(listOf(2, 1), listOf(shipped.choose("museum"), shipped.choose("web-fact")))
        shipped.stop()
    }
}
