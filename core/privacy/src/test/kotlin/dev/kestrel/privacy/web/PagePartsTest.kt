package dev.kestrel.privacy.web

import dev.kestrel.privacy.network.FakeWeb
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class PagePartsTest {
    private val asked = mutableListOf<Pair<String, Long>>()

    private fun page(size: Int, cut: Boolean = false) = WebAnswer.Page("https://a.example.com/", "text/javascript", Charsets.UTF_8, ByteArray(size), cut)

    private fun parts(answer: (String) -> WebAnswer) = PageParts { address, maxBytes ->
        asked += address to maxBytes
        answer(address)
    }

    @Test
    fun aPartKeepsItsKindAndEveryOtherAnswerIsAnErrorWithoutABody() = runTest {
        val script = parts { page(3) }.get("a")
        assertEquals(listOf(200, "text/javascript", "UTF-8", 3), listOf(script.status, script.mediaType, script.charset, script.body.size))

        val answers = mapOf(
            WebAnswer.Status(404) to 404,
            // WebResourceResponse takes no redirect, and no status above 599.
            WebAnswer.Status(304) to 502,
            WebAnswer.Status(999) to 502,
            WebAnswer.NotText("image/png", 9) to 415,
            WebAnswer.Blocked("no") to 403,
            WebAnswer.Failed("IOException") to 502,
            WebAnswer.TimedOut to 504,
            page(5, cut = true) to 413,
        )
        for ((answer, status) in answers) {
            val part = parts { answer }.get("a")
            assertEquals(status to 0, part.status to part.body.size)
        }
    }

    @Test
    fun anAddressThatIsTooLongAndThe61stPartAreRefusedWithoutARequest() = runTest {
        val parts = parts { page(1) }

        assertEquals(403, parts.get("x".repeat(PageParts.MAX_ADDRESS + 1)).status)
        assertEquals(List(60) { 200 }, List(60) { parts.get("x".repeat(PageParts.MAX_ADDRESS)).status })
        assertEquals(403, parts.get("one more").status)
        assertEquals(60, asked.size)
    }

    @Test
    fun aPageLoadsAtMost10MegabytesAnd4InOnePart() = runTest {
        val parts = parts { page(4_000_000) }

        assertEquals(listOf(200, 200, 413, 403), List(4) { parts.get("$it").status })
        assertEquals(listOf(4_000_000L, 4_000_000L, 2_000_000L), asked.map { it.second })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun fourPartsLoadAtATime() = runTest {
        val gate = CompletableDeferred<Unit>()
        var running = 0
        val parts = PageParts { _, _ ->
            running++
            gate.await()
            page(1)
        }

        val all = List(10) { async { parts.get("$it").status } }
        runCurrent()
        assertEquals(4, running)

        gate.complete(Unit)
        assertEquals(List(10) { 200 }, all.awaitAll())
    }

    @Test
    fun theHostFetchesForItsPageOnlyWhileThatPageIsRendered() = FakeWeb().use { web ->
        web.site("news.example.com", FakeWeb.PUBLIC)
        web.policy.openWeb()
        val requests = CoroutineScope(Job())
        val host = PageHost(requests, WebClient(web.gateway(), "1.4.0"), "task-1")
        fun ask(): CompletableFuture<Int> = CompletableFuture<Int>().also { status ->
            host.get(
                web.url("news.example.com", "/part.js"),
                object : IPartSink.Stub() {
                    override fun answer(code: Int, mediaType: String?, charset: String?, body: android.os.SharedMemory?) {
                        status.complete(code)
                    }
                },
            )
        }

        web.answer("", code = 404)
        assertEquals(404, ask().get(5, TimeUnit.SECONDS))
        assertEquals("task-1", web.events.single().taskId)
        assertTrue(web.events.single().web)

        requests.cancel()
        web.answer("", code = 404)
        assertNull(ask().completeOnTimeout(null, 300, TimeUnit.MILLISECONDS).get())
        assertEquals(1, web.server.requestCount)
    }
}
