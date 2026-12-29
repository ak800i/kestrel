package dev.kestrel.privacy.network

import dev.kestrel.privacy.logs.NetworkEvent
import dev.kestrel.privacy.logs.NetworkOutcome
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSink
import okio.GzipSink
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class NetworkGatewayTest {
    private val server = MockWebServer()

    // The entries that the gateway writes when a request starts, and the events that complete them when it ends.
    private val starts = CopyOnWriteArrayList<NetworkEvent>()
    private val events = CopyOnWriteArrayList<NetworkEvent>()
    private val policy = NetworkPolicy()
    private val gateway = NetworkGateway(policy, DeviceNetworkTime, NetworkTrustManager.platformDefault()) { start ->
        starts += start
        NetworkLogEntry { events += it }
    }

    @Before
    fun startServer() {
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        server.close()
    }

    private fun serverUrl(path: String): HttpUrl = server.url(path).newBuilder().host("127.0.0.1").build()

    private fun execute(request: Request): Pair<Int, String> =
        gateway.callFactory.newCall(request).execute().use { it.code to it.body.string() }

    @Test
    fun logsAllowedRequestsWithoutTheQuery() {
        policy.setLocalServers(listOf("127.0.0.1"))
        server.enqueue(MockResponse.Builder().body("hello").build())

        val request = Request.Builder().url(serverUrl("/v1/models?key=secret")).tag(TaskTag::class.java, TaskTag("task-1")).build()

        assertEquals(200 to "hello", execute(request))
        assertEquals(
            NetworkEvent("GET", "127.0.0.1", "/v1/models", null, null, outcome = NetworkOutcome.RUNNING, taskId = "task-1"),
            starts.single(),
        )
        val end = events.single()
        assertEquals(
            NetworkEvent(
                method = "GET",
                host = "127.0.0.1",
                path = "/v1/models",
                requestBytes = 0,
                responseBytes = 5,
                status = 200,
                outcome = NetworkOutcome.COMPLETED,
                taskId = "task-1",
            ),
            end.copy(durationMillis = null),
        )
        assertTrue(end.durationMillis!! >= 0)
    }

    @Test
    fun aStreamingResponseHasItsStartEntryUntilItsLastByte() {
        policy.setLocalServers(listOf("127.0.0.1"))
        val stream = "data: {\"delta\":\"Hel\"}\n\ndata: {\"delta\":\"lo\"}\n\n"
        server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(stream).bodyDelay(300, TimeUnit.MILLISECONDS).build(),
        )

        gateway.callFactory.newCall(Request.Builder().url(serverUrl("/v1/chat")).post("{}".toRequestBody()).build()).execute().use { response ->
            assertEquals(NetworkOutcome.RUNNING, starts.single().outcome)
            assertTrue(events.isEmpty())

            assertEquals(stream, response.body.string())
        }

        val end = events.single()
        assertEquals(NetworkOutcome.COMPLETED, end.outcome)
        assertEquals(2L to stream.length.toLong(), end.requestBytes to end.responseBytes)
        assertTrue(end.durationMillis!! >= 300)
    }

    @Test
    fun aResponseCutPartWayLogsTheBytesReceivedUntilThen() {
        policy.setLocalServers(listOf("127.0.0.1"))
        val body = Buffer().write(ByteArray(BIG) { 'k'.code.toByte() })
        server.enqueue(MockResponse.Builder().body(body).onResponseBody(SocketEffect.CloseSocket()).build())

        assertThrows(IOException::class.java) { execute(Request.Builder().url(serverUrl("/model.onnx")).build()) }

        val end = events.single()
        assertEquals(NetworkOutcome.FAILED, end.outcome)
        assertEquals(200, end.status)
        assertTrue("received ${end.responseBytes}", end.responseBytes!! in 1 until BIG)
    }

    @Test
    fun aRequestBodyCutPartWayLogsTheBytesSentUntilThen() {
        policy.setLocalServers(listOf("127.0.0.1"))
        server.enqueue(MockResponse.Builder().onRequestBody(SocketEffect.CloseSocket()).build())
        // Half of it reaches the server before the cut, and the other half is more than any socket's buffers hold.
        val body = object : RequestBody() {
            override fun contentType(): MediaType? = null

            override fun contentLength(): Long = HUGE

            override fun writeTo(sink: BufferedSink) {
                val chunk = ByteArray(64 * 1024) { 'k'.code.toByte() }
                var left = HUGE
                while (left > 0) {
                    val part = minOf(left, chunk.size.toLong()).toInt()
                    sink.write(chunk, 0, part)
                    left -= part
                }
            }
        }

        assertThrows(IOException::class.java) { execute(Request.Builder().url(serverUrl("/upload")).post(body).build()) }

        val end = events.single()
        assertEquals(NetworkOutcome.FAILED, end.outcome)
        assertTrue("sent ${end.requestBytes}", end.requestBytes!! in 1 until HUGE)
    }

    @Test
    fun countsRequestBodyBytes() {
        policy.setLocalServers(listOf("127.0.0.1"))
        server.enqueue(MockResponse.Builder().body("ok").build())

        execute(Request.Builder().url(serverUrl("/v1/chat")).post("hello".toRequestBody()).build())

        assertEquals(5L, events.single().requestBytes)
    }

    // The bytes that came over the network, before OkHttp unzipped them for the caller.
    @Test
    fun aGzippedResponseCountsItsCompressedBytes() {
        policy.setLocalServers(listOf("127.0.0.1"))
        val text = "kestrel ".repeat(1_000)
        val zipped = Buffer().also { buffer -> GzipSink(buffer).buffer().use { it.writeUtf8(text) } }
        val zippedSize = zipped.size
        server.enqueue(MockResponse.Builder().addHeader("Content-Encoding", "gzip").body(zipped).build())

        assertEquals(200 to text, execute(Request.Builder().url(serverUrl("/v1/models")).build()))

        assertEquals(zippedSize, events.single().responseBytes)
        assertTrue(zippedSize < text.length)
    }

    @Test
    fun blocksHostsOutsideTheAllowlistBeforeConnecting() {
        val request = Request.Builder().url("https://tracker.example.net/collect".toHttpUrl()).build()

        val error = assertThrows(BlockedRequestException::class.java) { execute(request) }

        assertEquals("tracker.example.net is not on the allowlist", error.message)
        assertEquals(NetworkEvent("GET", "tracker.example.net", "/collect", null, null, outcome = NetworkOutcome.RUNNING), starts.single())
        val event = events.single()
        assertEquals(NetworkOutcome.BLOCKED, event.outcome)
        assertEquals("tracker.example.net is not on the allowlist", event.detail)
    }

    @Test
    fun blocksPlainHttpUnlessTheServerIsALocalServer() {
        server.enqueue(MockResponse.Builder().body("never sent").build())

        assertThrows(BlockedRequestException::class.java) { execute(Request.Builder().url(serverUrl("/")).build()) }

        assertEquals(0, server.requestCount)
    }

    @Test
    fun doesNotFollowRedirects() {
        policy.setLocalServers(listOf("127.0.0.1"))
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", serverUrl("/elsewhere").toString()).build())

        val (code, _) = execute(Request.Builder().url(serverUrl("/start")).build())

        assertEquals(302, code)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun logsTheTaggedPathWithoutItsQueryInsteadOfTheRealOne() {
        policy.setLocalServers(listOf("127.0.0.1"))
        server.enqueue(MockResponse.Builder().body("ok").build())
        val request = Request.Builder()
            .url(serverUrl("/v1/projects/test-project/locations/global/publishers/google/models/m:streamGenerateContent?alt=sse"))
            .tag(LogPathTag::class.java, LogPathTag("/v1/projects/{project}/locations/global/publishers/google/models/m:streamGenerateContent?alt=sse"))
            .build()

        execute(request)

        assertEquals("/v1/projects/{project}/locations/global/publishers/google/models/m:streamGenerateContent", events.single().path)
    }

    @Test
    fun aFailedRequestIsLoggedByTheClassOfItsExceptionNotByItsMessage() {
        policy.setLocalServers(listOf("127.0.0.1"))
        val url = serverUrl("/v1/models?key=secret")
        server.close()

        assertThrows(IOException::class.java) { execute(Request.Builder().url(url).build()) }

        val event = events.single()
        assertEquals(NetworkOutcome.FAILED, event.outcome)
        assertEquals("ConnectException", event.detail)
    }

    @Test
    fun aCallThatAnUncheckedExceptionEndsWithoutAStatusIsLoggedAsFailed() {
        policy.setLocalServers(listOf("127.0.0.1"))
        // OkHttp asks for the length before it connects; an unchecked exception ends the call in callEnd, not callFailed.
        val body = object : RequestBody() {
            override fun contentType() = null

            override fun contentLength(): Long = throw IllegalStateException("test")

            override fun writeTo(sink: BufferedSink) = Unit
        }

        assertThrows(IllegalStateException::class.java) { execute(Request.Builder().url(serverUrl("/v1/chat")).post(body).build()) }

        val event = events.single()
        assertEquals(NetworkOutcome.FAILED, event.outcome)
        assertEquals(null, event.status)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aModelDownloadIsLoggedWithAFixedPath() {
        policy.setLocalServers(listOf("127.0.0.1"))
        server.enqueue(MockResponse.Builder().body("model").build())

        val request = Request.Builder()
            .url(serverUrl("/xet-bridge-us/abc?signature=secret"))
            .tag(ModelDownloadTag::class.java, ModelDownloadTag)
            .build()

        assertEquals(200 to "model", execute(request))
        assertEquals(ModelDownloadTag.LOG_PATH, events.single().path)
    }

    // D57: a redirect of the update to any other host ends there, also to one that the allowlist holds.
    @Test
    fun anUpdatesRequestCannotReachAProfilesHostAndIsLoggedWithAFixedPath() {
        policy.setLocalServers(listOf("127.0.0.1"))

        val request = Request.Builder().url(serverUrl("/asset?signature=secret")).tag(UpdateTag::class.java, UpdateTag.DOWNLOAD).build()
        val error = assertThrows(BlockedRequestException::class.java) { execute(request) }

        assertEquals("127.0.0.1 is not a host of Kestrel's updates", error.message)
        assertEquals("/update-download" to NetworkOutcome.BLOCKED, events.single().let { it.path to it.outcome })
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aRequestWithoutTheModelDownloadTagCannotReachAModelHost() {
        policy.setModelHosts(listOf("models.example.org"))

        val error = assertThrows(BlockedRequestException::class.java) {
            execute(Request.Builder().url("https://models.example.org/a.onnx".toHttpUrl()).build())
        }

        assertEquals("models.example.org is not on the allowlist", error.message)
        assertEquals(NetworkOutcome.BLOCKED, events.single().outcome)
    }

    @Test
    fun theGatewayLetsOnlyATaggedRequestReachAModelHost() {
        policy.setModelHosts(listOf("127.0.0.1"))
        // A model host that takes each connection and closes it, so that a request that the allowlist lets through ends in
        // its TLS handshake.
        val connections = AtomicInteger()
        val host = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val accepting = thread {
            while (!host.isClosed) {
                try {
                    val connection = host.accept()
                    connections.incrementAndGet()
                    connection.close()
                } catch (e: IOException) {
                    break
                }
            }
        }
        val url = "https://127.0.0.1:${host.localPort}/a.onnx".toHttpUrl()
        try {
            val tagged = Request.Builder().url(url).tag(ModelDownloadTag::class.java, ModelDownloadTag).build()
            val failure = assertThrows(IOException::class.java) { execute(tagged) }

            assertFalse(failure is BlockedRequestException)
            assertEquals(1, connections.get())
            assertEquals(NetworkOutcome.FAILED, events.single().outcome)

            val blocked = assertThrows(BlockedRequestException::class.java) { execute(Request.Builder().url(url).build()) }

            assertEquals("127.0.0.1 is not on the allowlist", blocked.message)
            assertEquals(1, connections.get())
            assertEquals(NetworkOutcome.BLOCKED, events.last().outcome)
        } finally {
            host.close()
            accepting.join()
        }
    }

    private companion object {
        // A body far larger than the sockets' buffers, so that it is cut while it is still being received.
        const val BIG = 8 * 1024 * 1024

        // A request body that the server cuts after half of it, whose other half no socket's buffers hold.
        const val HUGE = 64L * 1024 * 1024
    }
}
