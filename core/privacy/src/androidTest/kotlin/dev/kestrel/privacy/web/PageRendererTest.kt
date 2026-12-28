package dev.kestrel.privacy.web

import android.app.ActivityManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.privacy.network.FakeWeb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** A page reader in a process that may use the network, which no build of Kestrel's has. */
internal class NetworkedReaderService : ReaderService()

/**
 * The hidden page reader through its real process, its real link and the real gateway (design spec, D55; web research plan,
 * Task 7). Only the web behind the gateway is made up ([FakeWeb]).
 */
@RunWith(AndroidJUnit4::class)
class PageRendererTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val requests = CopyOnWriteArrayList<Pair<String, String>>()
    private val web = FakeWeb().apply {
        policy.openWeb()
        SITES.forEach { site("$it.example.com", FakeWeb.PUBLIC) }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
    }
    private val client = WebClient(web.gateway(), "1.4.0")
    private val renderer = PageRenderer(context, client)

    @After
    fun close() = web.close()

    private fun answer(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        requests += request.method to request.url.host.substringBefore('.')
        fun text(type: String, body: String) = MockResponse.Builder().addHeader("Content-Type", type).body(body).build()
        return when {
            path == "/worker.js" -> text("text/javascript", "fetch('${web.url("worker.example.com")}').finally(() => postMessage('done')); try { new WebSocket('wss://workerws.s12.test/') } catch (e) {}")
            path == "/sw.js" -> text("text/javascript", "self.addEventListener('install', e => { self.skipWaiting(); e.waitUntil(fetch('${web.url("serviceworker.example.com")}')); });")
            path.endsWith(".js") -> text("text/javascript", "window.partRan = true")
            path == "/redirect" -> MockResponse.Builder().code(302).addHeader("Location", web.url("redirected.example.com")).build()
            path == "/data" -> text("text/plain", "words from the web")
            else -> text("text/html", "<p>a frame")
        }
    }

    private fun page(html: String) = WebAnswer.Page(web.url("page.example.com"), "text/html", Charsets.UTF_8, html.encodeToByteArray(), cut = false)

    private fun script(code: String) = page("<!doctype html><p id=\"out\">empty</p><script>const out = document.getElementById('out');$code</script>")

    private fun render(page: WebAnswer.Page, by: PageRenderer = renderer): Rendering = runBlocking { by.render(page, "task-1") }

    /** What the script wrote into the page. */
    private fun written(rendering: Rendering): String =
        Regex("<p id=\"out\">(.*?)</p>", RegexOption.DOT_MATCHES_ALL).find((rendering as Rendering.Page).page.body.decodeToString())!!.groupValues[1]

    private fun readerPid(): Int? =
        context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().firstOrNull { it.processName == "${context.packageName}:reader" }?.pid

    private fun <T> timed(block: () -> T): Pair<T, Long> {
        val start = SystemClock.elapsedRealtime()
        return block() to SystemClock.elapsedRealtime() - start
    }

    @Test
    fun aPageThatAScriptBuildsGivesItsText() {
        val (rendering, millis) = timed {
            render(script("fetch('${web.url("data.example.com", "/data")}').then(r => r.text()).then(t => out.textContent = (t + ' ').repeat(50))"))
        }

        val page = (rendering as Rendering.Page).page
        assertEquals("words from the web ".repeat(50), written(rendering))
        assertEquals(listOf(web.url("page.example.com"), true, false), listOf(page.address, page.isHtml, page.cut))
        assertEquals(listOf(Triple("data.example.com", "/data", "task-1")), web.events.map { Triple(it.host, it.path, it.taskId) })
        assertTrue("$millis ms", millis < 10_000)
        // Android's list of processes follows the process's end by a moment.
        val gone = SystemClock.elapsedRealtime() + 2_000
        while (readerPid() != null && SystemClock.elapsedRealtime() < gone) Thread.sleep(20)
        assertEquals(null, readerPid())
    }

    // WebView asks the other site first whether it takes such a request (an OPTIONS "preflight"), which the reader answers.
    @Test
    fun aPageReadsAnotherSitesDataThatNeedsAPreflight() {
        val data = web.url("data.example.com", "/data")
        val headers = "{'Content-Type': 'application/json', 'X-Requested-With': 'XMLHttpRequest'}"
        val read = "fetch('$data', {credentials: 'include', headers: $headers}).then(r => r.text()).then(t => out.textContent = t, e => out.textContent = 'refused ' + e.name)"

        assertEquals("words from the web", written(render(script(read))))
        // The gateway saw the one GET and nothing of the question before it.
        assertEquals(listOf("GET" to "data"), requests)
    }

    /** Ports of the phone's own, one for each feature that the gateway cannot answer. */
    private class Outside : AutoCloseable {
        val contacts = CopyOnWriteArrayList<String>()
        private val loopback = java.net.InetAddress.getByName("127.0.0.1")
        private val tcp = listOf("websocket", "preconnect", "webrtc").associateWith { java.net.ServerSocket(0, 50, loopback) }
        private val udp = java.net.DatagramSocket(0, loopback)
        val ports = "{" + (tcp.map { (name, socket) -> "$name: ${socket.localPort}" } + "webtransport: ${udp.localPort}").joinToString() + "}"

        init {
            for ((name, socket) in tcp) listen(name) { socket.accept().close() }
            listen("webtransport") { udp.receive(java.net.DatagramPacket(ByteArray(2_000), 2_000)) }
        }

        private fun listen(name: String, once: () -> Unit) = kotlin.concurrent.thread {
            try {
                while (true) {
                    once()
                    contacts += name
                }
            } catch (e: java.io.IOException) {
                // Closed.
            }
        }

        override fun close() {
            tcp.values.forEach { it.close() }
            udp.close()
        }
    }

    private fun leaks(outside: Outside) = page(
        InstrumentationRegistry.getInstrumentation().context.assets.open("leaks.html").use { it.readBytes() }.decodeToString()
            .replace("\$WEB", "${web.server.port}").replace("\$PORTS", outside.ports),
    )

    private fun assertEverythingWasTriedAndOnlyGetsReachedTheGateway(html: String) {
        assertTrue(html.takeLast(1_500), "Everything was tried." in html)
        assertEquals(setOf("GET"), requests.map { it.first }.toSet())
        assertEquals(
            setOf("fetch", "xhr", "eventsource", "iframe", "script", "style", "prefetch", "redirect", "redirected", "page", "worker", "serviceworker"),
            requests.map { it.second }.toSet(),
        )
    }

    @Test
    fun noFeatureOfAPageGetsPastTheGateway() = Outside().use { outside ->
        val rendering = render(leaks(outside))

        assertEverythingWasTriedAndOnlyGetsReachedTheGateway((rendering as Rendering.Page).page.body.decodeToString())
        assertEquals(emptyList<String>(), outside.contacts)
    }

    // The control of the test above: the same WebView and the same link, but in this process, which has a network.
    @Test
    fun theSamePageLeavesAProcessThatHasANetwork() = Outside().use { outside ->
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val html = CompletableFuture<String>()
        val page = leaks(outside)
        Handler(Looper.getMainLooper()).post {
            HiddenPage(context, page.address, "UTF-8", page.body, PageHost(scope, client, "task-1")) { _, text -> html.complete(text) }.start()
        }

        assertEverythingWasTriedAndOnlyGetsReachedTheGateway(html.get(20, TimeUnit.SECONDS))
        assertTrue("${outside.contacts}", outside.contacts.toSet().containsAll(setOf("websocket", "preconnect", "webtransport")))
        scope.cancel()
    }

    @Test
    fun aReaderWhoseProcessHasANetworkLoadsNothing() {
        val networked = PageRenderer(context, client, NetworkedReaderService::class.java)

        assertEquals(Rendering.Failed(RenderFailure.NETWORK_NOT_DENIED), render(script("fetch('${web.url("data.example.com", "/data")}')"), networked))
        assertEquals(emptyList<Pair<String, String>>(), requests)
    }

    @Test
    fun storageAndCookiesAreEmptyForTheNextPage() {
        val keeper = script(
            """
            const held = async () => [document.cookie, localStorage.length, (await indexedDB.databases()).length, (await caches.keys()).length, (await navigator.serviceWorker.getRegistrations()).length].join();
            (async () => {
              const before = await held();
              document.cookie = 'a=1'; localStorage.a = '1'; await caches.open('a'); await navigator.serviceWorker.register('/sw.js');
              await new Promise(done => indexedDB.open('a').onsuccess = done);
              out.textContent = before + ' then ' + await held();
            })();
            """.trimIndent(),
        )

        assertEquals(List(2) { ",0,0,0,0 then ,1,1,1,1" }, List(2) { written(render(keeper)) })
    }

    @Test
    fun aPageThatNeverRestsIsReadAfter12SecondsAndMarkedAsCut() {
        val (rendering, millis) = timed { render(script("setInterval(() => out.textContent += ' tick', 50)")) }

        assertTrue(written(rendering), written(rendering).startsWith("empty tick tick"))
        assertTrue((rendering as Rendering.Page).page.cut)
        assertTrue("$millis ms", millis in 12_000..15_000)
    }

    @Test
    fun aPageWhoseScriptNeverReturnsEndsWithin15SecondsAndTheNextOneWorks() {
        val (rendering, millis) = timed { render(script("while (true) {}")) }

        assertEquals(Rendering.TimedOut, rendering)
        assertTrue("$millis ms", millis <= 15_500)
        assertEquals("next", written(render(script("out.textContent = 'next'"))))
    }

    @Test
    fun aCrashedRendererFailsTheCallOnly() {
        // Elements so deep inside each other that laying them out takes more stack than the renderer has.
        val deep = script("let inner = document.body; for (let n = 0; n < 200000; n++) inner = inner.appendChild(document.createElement('div')); inner.offsetTop")

        assertEquals(Rendering.Failed(RenderFailure.CRASHED), render(deep))
        assertEquals("next", written(render(script("out.textContent = 'next'"))))
    }

    @Test
    fun aKilledReaderFailsTheCallOnlyAndAtOnce() = runBlocking {
        val (rendering, millis) = timed {
            runBlocking {
                val running = async(Dispatchers.IO) { renderer.render(script("setInterval(() => out.textContent = Math.random(), 50)")) }
                while (requests.isEmpty() && readerPid() == null) kotlinx.coroutines.delay(20)
                kotlinx.coroutines.delay(1_500)
                Process.killProcess(readerPid()!!)
                running.await()
            }
        }

        assertEquals(Rendering.Failed(RenderFailure.CRASHED), rendering)
        assertTrue("$millis ms", millis < 5_000)
        assertEquals("next", written(render(script("out.textContent = 'next'"))))
    }

    @Test
    fun aPageStaysOnItsAddressAndItsDialogsDoNotHoldIt() {
        val html = script(
            "alert('a'); const answer = confirm('b') + ',' + prompt('c') + ',' + window.open('${web.url("fetch.example.com")}');" +
                "location.href = '${web.url("data.example.com", "/data")}'; setTimeout(() => out.textContent = answer + ' at ' + location.host, 500)",
        )

        assertEquals("false,null,null at page.example.com:${web.server.port}", written(render(html)))
        assertFalse("$requests", requests.any { it.second in setOf("data", "fetch") })
    }

    @Test
    fun aPageThatLiesAboutItsHtmlGivesNoTextAndCrashesNothing() {
        val lie = script("Object.defineProperty(document.documentElement, 'outerHTML', {get: () => ({slice: () => ({not: 'text'})})}); out.textContent = 'x'")

        assertEquals("", (render(lie) as Rendering.Page).page.body.decodeToString())
    }

    @Test
    fun aPageDoesNotLearnThePhonesModel() {
        val told = written(
            render(
                script(
                    "const data = navigator.userAgentData; (data ? data.getHighEntropyValues(['model', 'platformVersion']) : Promise.resolve({}))" +
                        ".then(more => out.textContent = navigator.userAgent + ' ' + JSON.stringify(more))",
                ),
            ),
        )

        assertTrue(told, "Linux; Android" in told)
        for (value in listOf(Build.MODEL, Build.DEVICE, Build.ID)) assertFalse(told, value in told)
    }

    private companion object {
        val SITES = listOf(
            "page", "data", "fetch", "xhr", "post", "beacon", "ping", "form", "eventsource", "iframe", "script", "style", "image", "prefetch",
            "redirect", "redirected", "worker", "serviceworker",
        )
    }
}
