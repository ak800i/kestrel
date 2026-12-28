package dev.kestrel.privacy.web

import dev.kestrel.privacy.network.BlockedRequestException
import dev.kestrel.privacy.network.NetworkGateway
import dev.kestrel.privacy.network.TaskTag
import dev.kestrel.privacy.network.WebTag
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.charset.Charset
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What a web request gave. Only a [Page] holds an address or a text of the web. */
sealed interface WebAnswer {
    /**
     * A text page. [address] is where the redirects ended, [charset] the one that the server named, if any, and [cut]
     * says that the page is longer than [body].
     */
    class Page(val address: String, val isHtml: Boolean, val charset: Charset?, val body: ByteArray, val cut: Boolean) : WebAnswer

    /** Something that is not text, such as a PDF, with its size when the server said it. Its body was not read. */
    data class NotText(val mediaType: String?, val bytes: Long?) : WebAnswer

    /** An answer without a page, such as 403 or 429. */
    data class Status(val code: Int) : WebAnswer

    /** Kestrel's own rules refused the address or a redirect. */
    data class Blocked(val reason: String) : WebAnswer

    data object TimedOut : WebAnswer

    /** The host is unknown, or the connection failed or broke. [error] is the exception's class. */
    data class Failed(val error: String) : WebAnswer
}

/** A key that goes to [host] alone, in the header [header]. A redirect of its request is refused. */
class WebKey(val host: String, val header: String, val value: String) {
    init {
        // OkHttp's own message for a refused header can hold its value.
        require(value.isNotEmpty() && value.all { it in '!'..'~' }) { "The key holds a character that a header cannot hold" }
    }
}

/**
 * Fetches one page for a task (design spec, D55): a `GET` over HTTPS to a public host, which [NetworkGateway] allows only
 * while a lease of `NetworkPolicy.openWeb` is open. It sends no cookie and no `Referer`, and names itself as Kestrel with
 * its [version]. It follows at most [MAX_REDIRECTS] redirects itself, so that the gateway checks and logs each of them as
 * a request of its own.
 */
class WebClient internal constructor(private val gateway: NetworkGateway, private val version: String, private val timeLimit: Duration) {
    constructor(gateway: NetworkGateway, version: String) : this(gateway, version, TIME_LIMIT)

    /** Fetches [address], with its redirects, within the time limit. Cancelling the caller closes the connection. */
    suspend fun get(address: String, taskId: String? = null, key: WebKey? = null): WebAnswer {
        val url = address.toHttpUrlOrNull() ?: return WebAnswer.Blocked("This is not a web address")
        require(key == null || key.host == url.host) { "The key belongs to another host" }
        return try {
            withTimeoutOrNull(timeLimit) { follow(url, taskId, key) } ?: WebAnswer.TimedOut
        } catch (e: BlockedRequestException) {
            WebAnswer.Blocked(e.message.orEmpty())
        } catch (e: InterruptedIOException) {
            WebAnswer.TimedOut
        } catch (e: IOException) {
            WebAnswer.Failed(e.javaClass.simpleName)
        }
    }

    private suspend fun follow(start: HttpUrl, taskId: String?, key: WebKey?): WebAnswer {
        var url = start
        repeat(MAX_REDIRECTS + 1) {
            when (val step = gateway.callFactory.newCall(request(url, taskId, key)).await(::read)) {
                is Step.Done -> return step.answer
                is Step.Redirect -> {
                    if (key != null) return WebAnswer.Blocked("${url.host} redirects a request that has a key")
                    url = step.target ?: return WebAnswer.Blocked("${url.host} redirects to something that is not a web page")
                }
            }
        }
        return WebAnswer.Blocked("${start.host} redirects more than $MAX_REDIRECTS times")
    }

    private fun request(url: HttpUrl, taskId: String?, key: WebKey?): Request = Request.Builder()
        .url(url)
        .header("User-Agent", "Kestrel/$version")
        .tag(WebTag::class.java, WebTag)
        .apply {
            if (taskId != null) tag(TaskTag::class.java, TaskTag(taskId))
            if (key != null) header(key.header, key.value)
        }
        .build()

    private fun read(response: Response): Step {
        val location = response.header("Location")
        if (response.isRedirect && location != null) return Step.Redirect(response.request.url.resolve(location))
        return Step.Done(if (response.isSuccessful) page(response) else WebAnswer.Status(response.code))
    }

    private fun page(response: Response): WebAnswer {
        val type = response.body.contentType()
        val name = type?.run { "${this.type}/$subtype" }
        val isHtml = name in HTML
        if (!isHtml && !isText(type)) return WebAnswer.NotText(name, response.body.contentLength().takeIf { it >= 0 })
        val source = response.body.source()
        // Counts the bytes after OkHttp unzipped them, and unzips no more than these.
        val cut = source.request(MAX_BODY_BYTES + 1)
        val body = source.readByteArray(minOf(source.buffer.size, MAX_BODY_BYTES))
        return WebAnswer.Page(response.request.url.toString(), isHtml, type?.charset(), body, cut)
    }

    private fun isText(type: MediaType?): Boolean = when (type?.type) {
        "text" -> type.subtype in TEXT
        "application" -> type.subtype.substringAfterLast('+') in DATA
        else -> false
    }

    private sealed interface Step {
        class Done(val answer: WebAnswer) : Step

        /** [target] is null when the redirect leads to no web address, such as an app's link. */
        class Redirect(val target: HttpUrl?) : Step
    }

    companion object {
        const val MAX_REDIRECTS = 5

        /** 2 MB, after decompression. */
        const val MAX_BODY_BYTES = 2_000_000L

        private val TIME_LIMIT = 20.seconds
        private val HTML = setOf("text/html", "application/xhtml+xml")
        private val TEXT = setOf("plain", "markdown", "x-markdown", "xml")

        // Also the types that build on them, such as "rss+xml" and "ld+json".
        private val DATA = setOf("json", "xml")
    }
}

/** Runs the call and reads its response on OkHttp's thread; cancelling the coroutine cancels the call. */
private suspend fun <T> Call.await(read: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onResponse(call: Call, response: Response) = continuation.resumeWith(runCatching { response.use(read) })

            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
        },
    )
}
