package dev.kestrel.privacy.network

import android.content.Context
import android.net.ConnectivityManager
import dev.kestrel.privacy.logs.NetworkEvent
import dev.kestrel.privacy.logs.NetworkOutcome
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** Tags a request with the task that caused it, so that the network log can show it. */
data class TaskTag(val taskId: String)

/**
 * Tags a request with the path that the network log records instead of the real one, because a path can name the owner's
 * project or account, such as Vertex's `/v1/projects/<project>/…` or a Bedrock inference-profile ARN (design spec, section
 * 13.5).
 */
data class LogPathTag(val path: String)

/**
 * Marks a request of the model download (release plan): only such a request may reach the hosts of
 * [NetworkPolicy.setModelHosts], and the network log records it with the path [LOG_PATH] instead of the real one,
 * because a download server's path is a signed address that tells the owner nothing.
 */
data object ModelDownloadTag {
    const val LOG_PATH = "/model-download"
}

/**
 * Marks a search or a page request of a task (design spec, D55): only such a request may use the lease of
 * [NetworkPolicy.openWeb], and it may use nothing else. The tag is internal, so that no other module can use it.
 */
internal data object WebTag

class BlockedRequestException(val url: HttpUrl, reason: String) : IOException(reason)

/**
 * Where the gateway writes the network log (design D14 of sub-project 6): [started] when a request starts, before the
 * allowlist decides, so that a request that is still running when Android ends Kestrel's process stays in the log.
 */
fun interface NetworkLogSink {
    fun started(event: NetworkEvent): NetworkLogEntry
}

/** A request's entry in the network log, which [finished] completes once, when the request ends. */
fun interface NetworkLogEntry {
    fun finished(event: NetworkEvent)
}

/**
 * The only HTTP client in Kestrel (design spec, section 13.1). It refuses hosts outside the allowlist
 * before any DNS lookup or connection, never follows redirects on its own, ignores system proxies and
 * writes every request to [log] for the network log, when it starts and when it ends. It checks servers' certificates
 * with [NetworkTrustManager]: the [platform]'s trust while [time] is the device's clock, and at [time] over the
 * platform's own anchors otherwise (plan 9B, decision 8); OkHttp's host-name check runs as always.
 *
 * A request with [WebTag] goes through an OkHttp client of its own, whose sockets connect only to public addresses
 * ([PublicSocket]). The two clients share no connections, so a web request can never use one that was opened to a local
 * server.
 */
class NetworkGateway internal constructor(
    policy: NetworkPolicy,
    time: NetworkTime,
    platform: X509TrustManager,
    webDns: Dns = Dns.SYSTEM,
    webSocket: () -> PublicSocket = { PublicSocket(PublicAddresses(nat64 = { emptyList() })) },
    private val log: NetworkLogSink,
) {
    /**
     * The gateway with the platform's default trust manager. The app knows only this constructor, so that no class outside
     * the gateway's package names a type of the platform's TLS (the audit's rule of the network APIs, audit\rules.txt).
     */
    constructor(policy: NetworkPolicy, context: Context, time: NetworkTime = DeviceNetworkTime, log: NetworkLogSink) :
        this(policy, time, NetworkTrustManager.platformDefault(), webSocket = webSockets(context), log = log)

    // The trust manager of every handshake, which chooses per handshake.
    private val trust = NetworkTrustManager(platform, time)

    // The bytes of each running call, which ByteCounting counts and the call's listener reads at the call's end.
    private val counts = ConcurrentHashMap<Call, ByteCount>()

    private val client = client { request ->
        request.tag(UpdateTag::class.java)?.let { policy.checkUpdate(request.url, it) }
            ?: policy.check(request.url, modelDownload = request.tag(ModelDownloadTag::class.java) != null)
    }.build()

    private val web = client { policy.checkWeb(it.url) }.addFixtureWeb().dns(webDns).socketFactory(PublicSockets(webSocket)).build()

    /** Every request in Kestrel goes through this. */
    val callFactory: Call.Factory = Call.Factory { request -> (if (request.isWeb) web else client).newCall(request) }

    private fun client(decide: (Request) -> PolicyDecision): OkHttpClient.Builder = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .sslSocketFactory(SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory, trust)
        .followRedirects(false)
        .followSslRedirects(false)
        .readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(AllowlistInterceptor(decide))
        .addNetworkInterceptor(ByteCounting(counts))
        .eventListenerFactory { NetworkLogListener(log, counts) }

    private companion object {
        fun webSockets(context: Context): () -> PublicSocket {
            val connectivity = context.getSystemService(ConnectivityManager::class.java)
            val addresses = PublicAddresses(nat64 = { reportedNat64(connectivity) })
            return { PublicSocket(addresses) }
        }
    }
}

private val Request.isWeb: Boolean get() = tag(WebTag::class.java) != null

private class AllowlistInterceptor(private val decide: (Request) -> PolicyDecision) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val decision = decide(request)
        if (decision is PolicyDecision.Blocked) throw BlockedRequestException(request.url, decision.reason)
        try {
            return chain.proceed(request)
        } catch (e: NotPublicAddressException) {
            throw BlockedRequestException(request.url, "${request.url.host} is not at a public address")
        }
    }
}

/**
 * One call's entry: written when the call starts, with no sizes, no status and no duration, and completed when it ends
 * with the outcome, the status, the duration and the bytes. OkHttp's body events give the bytes of a body that it read or
 * wrote to its end; ByteCounting's count gives those of a body that failed part-way.
 */
private class NetworkLogListener(
    private val log: NetworkLogSink,
    private val counts: MutableMap<Call, ByteCount>,
) : EventListener() {
    private var entry: NetworkLogEntry? = null
    private var startNanos = 0L
    private var requestBytes = 0L
    private var responseBytes = 0L
    private var status: Int? = null

    override fun callStart(call: Call) {
        startNanos = System.nanoTime()
        counts[call] = ByteCount()
        entry = log.started(event(call, NetworkOutcome.RUNNING))
    }

    override fun requestBodyEnd(call: Call, byteCount: Long) {
        requestBytes += byteCount
    }

    override fun responseHeadersEnd(call: Call, response: Response) {
        status = response.code
    }

    override fun responseBodyEnd(call: Call, byteCount: Long) {
        responseBytes += byteCount
    }

    // An unchecked exception ends a call in callEnd, not callFailed; without a status, nothing completed.
    override fun callEnd(call: Call) =
        end(call, if (status == null) NetworkOutcome.FAILED else NetworkOutcome.COMPLETED, detail = null)

    override fun callFailed(call: Call, ioe: IOException) {
        val blocked = ioe is BlockedRequestException
        val outcome = if (blocked) NetworkOutcome.BLOCKED else NetworkOutcome.FAILED
        // OkHttp's messages can hold a URL, so a failure is logged by its class; the allowlist's own message names only the
        // host and tells "not on the allowlist" from "HTTPS is required".
        end(call, outcome, if (blocked) ioe.message else ioe.javaClass.simpleName)
    }

    private fun end(call: Call, outcome: NetworkOutcome, detail: String?) {
        val counted = counts.remove(call)
        requestBytes = maxOf(requestBytes, counted?.sent?.get() ?: 0L)
        responseBytes = maxOf(responseBytes, counted?.received?.get() ?: 0L)
        val durationMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
        val ended = entry ?: return
        entry = null
        ended.finished(
            event(call, outcome).copy(
                requestBytes = requestBytes,
                responseBytes = responseBytes,
                status = status,
                detail = detail,
                durationMillis = durationMillis,
            ),
        )
    }

    /** The call's entry with what is known when it starts; the sizes, the status and the duration come at its end. */
    private fun event(call: Call, outcome: NetworkOutcome): NetworkEvent {
        val request = call.request()
        return NetworkEvent(
            method = request.method,
            host = request.url.host,
            path = request.tag(UpdateTag::class.java)?.logPath
                ?: request.tag(ModelDownloadTag::class.java)?.let { ModelDownloadTag.LOG_PATH }
                ?: request.tag(LogPathTag::class.java)?.path?.substringBefore('?')
                ?: request.url.encodedPath,
            requestBytes = null,
            responseBytes = null,
            outcome = outcome,
            taskId = request.tag(TaskTag::class.java)?.taskId,
            web = request.isWeb,
        )
    }
}
