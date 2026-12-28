package dev.kestrel.privacy.web

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class RenderResultTest {
    private fun original(cut: Boolean = false) = WebAnswer.Page("https://a.example.com/x", "application/xhtml+xml", Charsets.ISO_8859_1, ByteArray(1), cut)

    private fun written(result: RenderResult, html: String) = ByteArrayOutputStream().also { result.write(html, it) }.toByteArray()

    private fun page(bytes: ByteArray, original: WebAnswer.Page = original()) = (RenderResult.read(bytes, original) as Rendering.Page).page

    @Test
    fun aRenderedPageIsHtmlInUtf8AtTheAddressThatKestrelFetched() {
        val page = page(written(RenderResult.AT_REST, "<p>здраво</p>"))

        assertEquals(listOf("https://a.example.com/x", true, Charsets.UTF_8, "<p>здраво</p>", false), listOf(page.address, page.isHtml, page.charset, page.body.decodeToString(), page.cut))
    }

    @Test
    fun aPageThatIsBusyTooLongOrCutBeforeIsMarkedAsCut() {
        assertEquals(true, page(written(RenderResult.STILL_BUSY, "x")).cut)
        assertEquals(true, page(written(RenderResult.AT_REST, "x"), original(cut = true)).cut)
        val whole = "k".repeat(WebClient.MAX_BODY_BYTES.toInt())
        assertEquals(whole.length to false, page(written(RenderResult.AT_REST, whole)).run { body.size to cut })
        assertEquals(whole.length to true, page(written(RenderResult.AT_REST, whole + "k").copyOf(RenderResult.MAX_BYTES)).run { body.size to cut })
    }

    @Test
    fun aFailureSaysWhyAndIgnoresAnyText() {
        val failures = mapOf(
            RenderResult.NETWORK_NOT_DENIED to RenderFailure.NETWORK_NOT_DENIED,
            RenderResult.STORAGE_NOT_CLEARED to RenderFailure.STORAGE_NOT_CLEARED,
            RenderResult.NO_WEB_VIEW to RenderFailure.NO_WEB_VIEW,
            RenderResult.RENDERER_GONE to RenderFailure.CRASHED,
        )
        for ((result, reason) in failures) assertEquals(Rendering.Failed(reason), RenderResult.read(written(result, "text"), original()))
        assertEquals(Rendering.TimedOut, RenderResult.read(written(RenderResult.TIMED_OUT, "text"), original()))
    }

    @Test
    fun aProcessThatEndedOrWritesSomethingElseCountsAsCrashed() {
        for (bytes in listOf(byteArrayOf(), byteArrayOf(0), "<html>".encodeToByteArray(), byteArrayOf(-1, 1))) {
            assertEquals(Rendering.Failed(RenderFailure.CRASHED), RenderResult.read(bytes, original()))
        }
    }
}
