package dev.kestrel.privacy.web

import java.io.OutputStream

/** What came of rendering a page. */
sealed interface Rendering {
    /** The page as its scripts left it, in UTF-8. It is cut when it was too long or never came to rest. */
    class Page(val page: WebAnswer.Page) : Rendering

    data object TimedOut : Rendering

    data class Failed(val reason: RenderFailure) : Rendering
}

enum class RenderFailure {
    /** Android let the process `:reader` open a socket, so no page may run there. */
    NETWORK_NOT_DENIED,

    /** The WebView's storage could not be cleared, or this WebView cannot do it. */
    STORAGE_NOT_CLEARED,

    /** The phone has no WebView that starts. */
    NO_WEB_VIEW,

    /** The page's renderer or the process `:reader` ended, or the process did not start. */
    CRASHED,
}

/**
 * The result that `:reader` writes into the pipe: one byte for the outcome, and the page's HTML after it. The main process
 * reads it as untrusted, so [read] takes any bytes.
 */
internal enum class RenderResult(private val wire: Byte, private val failure: RenderFailure? = null) {
    AT_REST(1),
    STILL_BUSY(2),
    TIMED_OUT(3),
    NETWORK_NOT_DENIED(4, RenderFailure.NETWORK_NOT_DENIED),
    STORAGE_NOT_CLEARED(5, RenderFailure.STORAGE_NOT_CLEARED),
    NO_WEB_VIEW(6, RenderFailure.NO_WEB_VIEW),
    RENDERER_GONE(7, RenderFailure.CRASHED),
    ;

    fun write(html: String, to: OutputStream) = to.use {
        it.write(wire.toInt())
        it.write(html.encodeToByteArray())
    }

    companion object {
        /** Enough bytes to tell that a page is longer than allowed. */
        const val MAX_BYTES = 1 + WebClient.MAX_BODY_BYTES.toInt() + 1

        /** The rendering of [original] that [bytes] tell. A `:reader` that ended wrote nothing. */
        fun read(bytes: ByteArray, original: WebAnswer.Page): Rendering {
            val result = entries.firstOrNull { it.wire == bytes.firstOrNull() } ?: return Rendering.Failed(RenderFailure.CRASHED)
            if (result.failure != null) return Rendering.Failed(result.failure)
            if (result == TIMED_OUT) return Rendering.TimedOut
            val length = minOf(bytes.size - 1, WebClient.MAX_BODY_BYTES.toInt())
            val cut = original.cut || result == STILL_BUSY || length < bytes.size - 1
            return Rendering.Page(WebAnswer.Page(original.address, "text/html", Charsets.UTF_8, bytes.copyOfRange(1, 1 + length), cut))
        }
    }
}
