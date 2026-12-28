package dev.kestrel.privacy.web

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** The answer to one request of a page that is rendered. Only an answer with the status 200 has a [body]. */
internal class Part(val status: Int, val mediaType: String? = null, val charset: String? = null, val body: ByteArray = ByteArray(0))

/**
 * What one page may load while it is rendered (design spec, D55). It runs in the main process and decides about every
 * address that `:reader` asks for: `:reader` runs the page's scripts, so nothing that it says is trusted. [fetch] gets the
 * address and the most bytes that it may read.
 */
internal class PageParts(private val fetch: suspend (address: String, maxBytes: Long) -> WebAnswer) {
    private val asked = AtomicInteger()
    private val bytes = AtomicLong()
    private val slots = Semaphore(PARALLEL)

    suspend fun get(address: String): Part {
        if (address.length > MAX_ADDRESS || asked.updateAndGet { minOf(it + 1, MAX_PARTS + 1) } > MAX_PARTS) return REFUSED
        return slots.withPermit {
            val left = MAX_PAGE_BYTES - bytes.get()
            if (left <= 0) REFUSED else part(fetch(address, minOf(MAX_PART_BYTES, left)))
        }
    }

    private fun part(answer: WebAnswer): Part = when (answer) {
        is WebAnswer.Page ->
            // Half a script is no script. Parts that ran side by side can pass the page's limit together.
            if (answer.cut || bytes.addAndGet(answer.body.size.toLong()) > MAX_PAGE_BYTES) {
                Part(413)
            } else {
                Part(200, answer.mediaType, answer.charset?.name(), answer.body)
            }
        is WebAnswer.Status -> Part(if (answer.code in 400..599) answer.code else 502)
        is WebAnswer.NotText -> Part(415)
        is WebAnswer.Blocked -> REFUSED
        is WebAnswer.Failed -> Part(502)
        WebAnswer.TimedOut -> Part(504)
    }

    companion object {
        const val MAX_ADDRESS = 8_192
        const val MAX_PARTS = 60
        const val MAX_PART_BYTES = 4_000_000L
        const val MAX_PAGE_BYTES = 10_000_000L
        const val PARALLEL = 4
        private val REFUSED = Part(403)
    }
}
