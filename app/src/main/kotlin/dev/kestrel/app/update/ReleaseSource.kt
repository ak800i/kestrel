package dev.kestrel.app.update

import dev.kestrel.privacy.network.BlockedRequestException
import dev.kestrel.privacy.network.await
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/** What GitHub said about the newest release. */
internal sealed interface ReleaseAnswer {
    /** [etag] is GitHub's mark of this answer, with which the next question costs nothing while nothing changed. */
    data class Newest(val release: Release, val etag: String?) : ReleaseAnswer

    data object NotChanged : ReleaseAnswer

    /** GitHub answers no more questions from this address until [until], on the wall clock. */
    data class Limited(val until: Long) : ReleaseAnswer

    data object NoConnection : ReleaseAnswer

    /** An answer that names no release that Kestrel can read. */
    data object Failed : ReleaseAnswer
}

/**
 * Asks GitHub's API at [address] for the newest release (D57), which is neither a draft nor a pre-release, without a
 * sign-in. The question holds nothing of the owner or the phone: [decorate] adds only Kestrel's name and version and the
 * update's tag.
 */
internal class ReleaseSource(
    private val calls: Call.Factory,
    private val address: HttpUrl,
    private val abis: List<String>,
    private val clock: () -> Long,
    private val decorate: (Request.Builder) -> Request.Builder,
) {
    suspend fun newest(etag: String?): ReleaseAnswer {
        val request = Request.Builder().url(address).header("Accept", "application/vnd.github+json").apply { if (etag != null) header("If-None-Match", etag) }
        return try {
            withTimeoutOrNull(TIME_LIMIT) { calls.newCall(decorate(request).build()).await(::read) } ?: ReleaseAnswer.NoConnection
        } catch (e: BlockedRequestException) {
            ReleaseAnswer.Failed
        } catch (e: IOException) {
            ReleaseAnswer.NoConnection
        }
    }

    private fun read(response: Response): ReleaseAnswer = when {
        response.code == 304 -> ReleaseAnswer.NotChanged
        isLimited(response) -> ReleaseAnswer.Limited(limitedUntil(response))
        response.code == 200 -> {
            val source = response.body.source()
            val text = if (source.request(MAX_BYTES + 1)) null else source.readUtf8()
            text?.let { readRelease(it, abis) }?.let { ReleaseAnswer.Newest(it, response.header("ETag")) } ?: ReleaseAnswer.Failed
        }
        else -> ReleaseAnswer.Failed
    }

    // GitHub refuses with 403 or 429, and only the headers tell a limit from another 403.
    private fun isLimited(response: Response): Boolean =
        response.code == 429 || (response.code == 403 && (response.header("Retry-After") != null || response.header("X-RateLimit-Remaining") == "0"))

    // GitHub's limit counts by the hour; the bounds keep a wrong header or clock from stopping the checks for long.
    private fun limitedUntil(response: Response): Long {
        val now = clock()
        val until = response.header("Retry-After")?.toLongOrNull()?.let { now + it.coerceIn(0, DAY_SECONDS) * 1000 }
            ?: response.header("X-RateLimit-Reset")?.toLongOrNull()?.coerceIn(0, Long.MAX_VALUE / 1000)?.let { it * 1000 }
            ?: (now + 1.hours.inWholeMilliseconds)
        return until.coerceIn(now, now + 1.days.inWholeMilliseconds)
    }

    private companion object {
        val TIME_LIMIT = 30.seconds
        const val MAX_BYTES = 1_000_000L
        val DAY_SECONDS = 1.days.inWholeSeconds
    }
}
