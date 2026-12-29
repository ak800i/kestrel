package dev.kestrel.app.update

import dev.kestrel.privacy.network.BlockedRequestException
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.net.InetAddress

/** The question for the newest release, against a stand-in for GitHub's API. */
class ReleaseSourceTest {
    private val server = MockWebServer()
    private val client = OkHttpClient.Builder().followRedirects(false).build()
    private val now = 1_798_550_000_000L

    @Before
    fun start() = server.start(InetAddress.getByName("127.0.0.1"), 0)

    @After
    fun stop() = server.close()

    private fun source(calls: Call.Factory = client) =
        ReleaseSource(calls, server.url("/repos/a/b/releases/latest"), listOf("arm64-v8a"), { now }) { it.header("User-Agent", "Kestrel/1.6.0") }

    private fun newest(etag: String? = null) = runBlocking { source().newest(etag) }

    private fun answer(code: Int, body: String = "", vararg headers: Pair<String, String>) {
        server.enqueue(MockResponse.Builder().code(code).body(body).apply { headers.forEach { (name, value) -> addHeader(name, value) } }.build())
    }

    @Test
    fun theQuestionSaysOnlyWhoAsksAndComesBackWithTheMarkOfTheLastAnswer() {
        answer(200, """{"tag_name":"v1.7.0","body":"New."}""", "ETag" to "W/\"one\"")
        answer(304)

        assertEquals(ReleaseAnswer.Newest(Release("1.7.0", "New.", null), "W/\"one\""), newest())
        assertEquals(ReleaseAnswer.NotChanged, newest("W/\"one\""))

        val (first, second) = List(2) { server.takeRequest() }
        // OkHttp adds the last three to every request.
        assertEquals(setOf("Accept", "User-Agent", "Host", "Connection", "Accept-Encoding"), first.headers.names())
        assertEquals("Kestrel/1.6.0", first.headers["User-Agent"])
        assertEquals("/repos/a/b/releases/latest", first.target)
        assertNull(first.headers["If-None-Match"])
        assertEquals("W/\"one\"", second.headers["If-None-Match"])
    }

    @Test
    fun aRateLimitSaysUntilWhen() {
        val hour = 3_600_000L
        answer(403, "", "X-RateLimit-Remaining" to "0", "X-RateLimit-Reset" to "${now / 1000 + 600}")
        answer(429, "", "Retry-After" to "60")
        answer(429)
        // A header that is wrong stops the checks for a day at most.
        answer(403, "", "X-RateLimit-Remaining" to "0", "X-RateLimit-Reset" to "${Long.MAX_VALUE}")
        answer(429, "", "Retry-After" to "${Long.MAX_VALUE}")

        val until = List(5) { (newest() as ReleaseAnswer.Limited).until - now }

        assertEquals(listOf(600_000L, 60_000L, hour, 24 * hour, 24 * hour), until)
    }

    @Test
    fun anyOtherAnswerIsAFailureAndNoConnectionIsSaidAsThat() {
        answer(403, "", "X-RateLimit-Remaining" to "12")
        answer(404, """{"message":"Not Found"}""")
        answer(302, "", "Location" to "https://example.org/")
        answer(200, "<html>")
        answer(200, "x".repeat(1_000_001))

        repeat(5) { assertEquals(ReleaseAnswer.Failed, newest()) }
        assertEquals(ReleaseAnswer.Failed, runBlocking { source { throw BlockedRequestException(it.url, "not a host of Kestrel's updates") }.newest(null) })
        server.close()
        assertEquals(ReleaseAnswer.NoConnection, newest())
    }
}
