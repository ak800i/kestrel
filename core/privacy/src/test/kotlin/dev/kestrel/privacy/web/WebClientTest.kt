package dev.kestrel.privacy.web

import dev.kestrel.privacy.logs.NetworkOutcome
import dev.kestrel.privacy.network.FakeWeb
import dev.kestrel.privacy.network.FakeWeb.Companion.PUBLIC
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import okio.Buffer
import okio.GzipSink
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

class WebClientTest {
    private val web = FakeWeb().apply {
        site(HOST, PUBLIC)
        site(OTHER, PUBLIC)
        policy.openWeb()
    }
    private val client = WebClient(web.gateway(), "1.4.0")

    @After
    fun close() = web.close()

    private fun get(url: String, key: WebKey? = null): WebAnswer = runBlocking { client.get(url, "task-1", key) }

    private fun page(url: String): WebAnswer.Page = get(url) as WebAnswer.Page

    @Test
    fun aPageComesWithItsAddressItsKindAndTheServersCharset() {
        web.answer("<p>zdravo", "Content-Type" to "text/html; charset=windows-1250")

        val page = page(web.url(HOST, "/a?b=c"))

        assertEquals(web.url(HOST, "/a?b=c"), page.address)
        assertEquals("<p>zdravo", page.body.decodeToString())
        assertEquals("windows-1250", page.charset?.name())
        assertTrue(page.isHtml)
        assertFalse(page.cut)
        assertEquals("task-1", web.events.single().taskId)
    }

    @Test
    fun aRequestNamesKestrelAndCarriesNoCookieNoRefererAndNoKey() {
        web.answer("", "Location" to "/next", "Set-Cookie" to "id=1; Path=/", code = 302)
        web.answer("one", "Content-Type" to "text/plain", "Set-Cookie" to "id=2; Path=/")
        web.answer("two", "Content-Type" to "text/plain")

        page(web.url(HOST))
        page(web.url(HOST))

        repeat(3) {
            val headers = web.server.takeRequest().headers
            assertEquals("Kestrel/1.4.0", headers["User-Agent"])
            assertEquals(setOf("Host", "User-Agent", "Connection", "Accept-Encoding"), headers.names().toSet())
        }
    }

    @Test
    fun aKeyGoesToItsOwnHostOnlyAndARedirectOfItsRequestIsRefused() {
        val key = WebKey(HOST, "X-Subscription-Token", "made-up-key")
        web.answer("{}", "Content-Type" to "application/json")
        web.redirect(web.url(OTHER))
        web.answer("{}", "Content-Type" to "application/json")

        get(web.url(HOST), key)
        assertEquals("made-up-key", web.server.takeRequest().headers["X-Subscription-Token"])
        assertEquals(WebAnswer.Blocked("$HOST redirects a request that has a key"), get(web.url(HOST), key))
        assertThrows(IllegalArgumentException::class.java) { get(web.url(OTHER), key) }

        assertEquals(2, web.server.requestCount)
    }

    @Test
    fun aKeyThatNoHeaderCanHoldIsRefusedWithoutItsText() {
        val message = assertThrows(IllegalArgumentException::class.java) { WebKey(HOST, "X-Subscription-Token", "made-up\nkey") }.message

        assertEquals("The key holds a character that a header cannot hold", message)
    }

    @Test
    fun fiveRedirectsAreFollowedAndTheSixthIsRefused() {
        repeat(5) { web.redirect("/hop$it") }
        web.answer("there", "Content-Type" to "text/plain")

        assertEquals(web.url(HOST, "/hop4"), page(web.url(HOST)).address)
        assertEquals(6, web.events.size)

        repeat(6) { web.redirect("/hop$it") }
        web.answer("there", "Content-Type" to "text/plain")

        assertEquals(WebAnswer.Blocked("$HOST redirects more than 5 times"), get(web.url(HOST)))
        assertEquals(12, web.server.requestCount)
    }

    @Test
    fun aRedirectIsCheckedByTheSameRules() {
        web.site("home.example.com", "192.168.1.1")
        for ((target, reason) in listOf(
            web.url("192.168.1.1") to "192.168.1.1 is not at a public address",
            web.url("home.example.com") to "home.example.com is not at a public address",
            web.url("nas.local") to "nas.local is not a public host",
            web.url(OTHER, scheme = "http") to "HTTPS is required for $OTHER",
            "intent://scan" to "$HOST redirects to something that is not a web page",
        )) {
            web.redirect(target)
            assertEquals(WebAnswer.Blocked(reason), get(web.url(HOST)))
        }

        assertEquals(5, web.server.requestCount)
        assertEquals(setOf(PUBLIC), web.reached.toSet())
    }

    @Test
    fun aCompressedPageIsCutAt2MegabytesOfText() {
        val zipped = Buffer()
        GzipSink(zipped).buffer().use { sink -> repeat(50) { sink.write(ByteArray(1_000_000) { 'k'.code.toByte() }) } }
        assertTrue(zipped.size < WebClient.MAX_BODY_BYTES)
        web.server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/plain").addHeader("Content-Encoding", "gzip").body(zipped).build())

        val page = page(web.url(HOST))

        assertEquals(WebClient.MAX_BODY_BYTES to true, page.body.size.toLong() to page.cut)
    }

    @Test
    fun aPageOfExactly2MegabytesIsWhole() {
        web.answer("k".repeat(WebClient.MAX_BODY_BYTES.toInt()), "Content-Type" to "text/plain")

        val page = page(web.url(HOST))

        assertEquals(WebClient.MAX_BODY_BYTES to false, page.body.size.toLong() to page.cut)
    }

    @Test
    fun theTimeLimitCoversAPageWithItsRedirects() {
        val slow = MockResponse.Builder().code(302).addHeader("Location", "/next").headersDelay(200, TimeUnit.MILLISECONDS).build()
        repeat(6) { web.server.enqueue(slow) }
        val hasty = WebClient(web.gateway(), "1.4.0", 500.milliseconds)

        assertEquals(WebAnswer.TimedOut, runBlocking { hasty.get(web.url(HOST)) })
    }

    @Test
    fun aCancelledTaskClosesTheCall() = runBlocking {
        web.server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/plain").body("late").bodyDelay(30, TimeUnit.SECONDS).build())
        val fetch = async(Dispatchers.IO) { client.get(web.url(HOST)) }
        web.server.takeRequest()

        fetch.cancelAndJoin()

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (web.events.isEmpty() && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals(listOf(NetworkOutcome.FAILED), web.events.map { it.outcome })
    }

    @Test
    fun onlyTextIsRead() {
        val html = setOf("text/html", "application/xhtml+xml")
        for (type in html + listOf(
            "text/plain", "text/markdown", "application/json", "application/ld+json", "application/xml", "text/xml", "application/rss+xml",
        )) {
            web.answer("x", "Content-Type" to type)
            assertEquals(type, type in html, page(web.url(HOST)).isHtml)
        }
        for (type in listOf("application/pdf", "image/svg+xml", "text/css", "application/octet-stream")) {
            web.answer("12345", "Content-Type" to type)
            assertEquals(WebAnswer.NotText(type, 5), get(web.url(HOST)))
        }
        web.answer("12345")
        assertEquals(WebAnswer.NotText(null, 5), get(web.url(HOST)))
    }

    @Test
    fun anErrorStatusIsGivenWithoutARetry() {
        for (code in listOf(401, 403, 404, 429, 500, 503)) {
            web.answer("no", "Content-Type" to "text/html", "Retry-After" to "1", code = code)
            assertEquals(WebAnswer.Status(code), get(web.url(HOST)))
        }

        assertEquals(6, web.server.requestCount)
    }

    @Test
    fun aFailureIsNamedWithoutTheAddress() {
        assertEquals(WebAnswer.Failed("UnknownHostException"), get(web.url("gone.example.com", "/?q=secret")))
        assertEquals(WebAnswer.Blocked("This is not a web address"), get("ftp://secret"))
    }

    private companion object {
        const val HOST = "news.example.com"
        const val OTHER = "other.example.com"
    }
}
