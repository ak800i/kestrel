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

private val HTML = setOf("text/html", "application/xhtml+xml")

/** What a web request gave. Only a [Page] holds an address or a text of the web. */
sealed interface WebAnswer {
    /**
     * A text page. [address] is where the redirects ended, [mediaType] and [charset] are what the server named, without a
     * charset when it named none, and [cut] says that the page is longer than [body].
     */
    class Page(val address: String, val mediaType: String, val charset: Charset?, val body: ByteArray, val cut: Boolean) : WebAnswer {
        val isHtml: Boolean get() = mediaType in HTML
    }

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

/**
 * Fetches one page for a task (design spec, D55): a `GET` over HTTPS to a public host, which [NetworkGateway] allows only
 * while a lease of `NetworkPolicy.openWeb` is open. It sends no cookie, no `Referer` and no credential, and names itself as
 * Kestrel with its [version]. It follows at most [MAX_REDIRECTS] redirects itself, so that the gateway checks and logs each of them as
 * a request of its own.
 */
class WebClient internal constructor(private val gateway: NetworkGateway, private val version: String, private val timeLimit: Duration) {
    constructor(gateway: NetworkGateway, version: String) : this(gateway, version, TIME_LIMIT)

    /** Fetches [address], with its redirects, within the time limit. Cancelling the caller closes the connection. */
    suspend fun get(address: String, taskId: String? = null): WebAnswer = get(address, taskId, Wanted(MAX_BODY_BYTES))

    /** Fetches a part that a page asked for while it is rendered: as [get], at most [maxBytes], and also a script or a style sheet. */
    internal suspend fun getPart(address: String, taskId: String?, maxBytes: Long): WebAnswer = get(address, taskId, Wanted(maxBytes, PARTS))

    private suspend fun get(address: String, taskId: String?, wanted: Wanted): WebAnswer {
        val url = address.toHttpUrlOrNull() ?: return WebAnswer.Blocked("This is not a web address")
        return try {
            withTimeoutOrNull(timeLimit) { follow(url, taskId, wanted) } ?: WebAnswer.TimedOut
        } catch (e: BlockedRequestException) {
            WebAnswer.Blocked(e.message.orEmpty())
        } catch (e: InterruptedIOException) {
            WebAnswer.TimedOut
        } catch (e: IOException) {
            WebAnswer.Failed(e.javaClass.simpleName)
        }
    }

    private suspend fun follow(start: HttpUrl, taskId: String?, wanted: Wanted): WebAnswer {
        var url = start
        repeat(MAX_REDIRECTS + 1) {
            when (val step = gateway.callFactory.newCall(request(url, taskId)).await { read(it, wanted) }) {
                is Step.Done -> return step.answer
                is Step.Redirect ->
                    url = step.target ?: return WebAnswer.Blocked("${url.host} redirects to something that is not a web page")
            }
        }
        return WebAnswer.Blocked("${start.host} redirects more than $MAX_REDIRECTS times")
    }

    private fun request(url: HttpUrl, taskId: String?): Request = Request.Builder()
        .url(url)
        .header("User-Agent", "Kestrel/$version")
        .tag(WebTag::class.java, WebTag)
        .apply { if (taskId != null) tag(TaskTag::class.java, TaskTag(taskId)) }
        .build()

    private fun read(response: Response, wanted: Wanted): Step {
        val location = response.header("Location")
        if (response.isRedirect && location != null) return Step.Redirect(response.request.url.resolve(location))
        return Step.Done(if (response.isSuccessful) page(response, wanted) else WebAnswer.Status(response.code))
    }

    private fun page(response: Response, wanted: Wanted): WebAnswer {
        val type = response.body.contentType()
        val name = type?.run { "${this.type}/$subtype" }
        if (name == null || (name !in HTML && name !in wanted.alsoTypes && !isText(type))) {
            return WebAnswer.NotText(name, response.body.contentLength().takeIf { it >= 0 })
        }
        val source = response.body.source()
        // Counts the bytes after OkHttp unzipped them, and unzips no more than these.
        val cut = source.request(wanted.maxBytes + 1)
        val body = source.readByteArray(minOf(source.buffer.size, wanted.maxBytes))
        return WebAnswer.Page(response.request.url.toString(), name, type.charset(), body, cut)
    }

    private fun isText(type: MediaType?): Boolean = when (type?.type) {
        "text" -> type.subtype in TEXT
        "application" -> type.subtype.substringAfterLast('+') in DATA
        else -> false
    }

    /** The most bytes to read, and the types to read besides a page's own. */
    private class Wanted(val maxBytes: Long, val alsoTypes: Set<String> = emptySet())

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
        private val PARTS = setOf("text/css") + listOf("javascript", "x-javascript", "ecmascript").flatMap { listOf("text/$it", "application/$it") }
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
