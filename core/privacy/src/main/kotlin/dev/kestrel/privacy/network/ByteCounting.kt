package dev.kestrel.privacy.network

import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.ForwardingSink
import okio.ForwardingSource
import okio.buffer
import java.util.concurrent.atomic.AtomicLong

/** The bytes of one call's request body that went to the server and of its response body that came back. */
internal class ByteCount {
    val sent = AtomicLong()
    val received = AtomicLong()
}

/**
 * A network interceptor that counts a call's body bytes as they pass, into the call's [ByteCount] in [counts], so that a
 * request that fails part-way still logs the bytes that it sent and received until then (design spec, section 13.5;
 * design D14 of sub-project 6). It counts the bytes on the wire, before OkHttp unzips a response, as OkHttp's own body
 * events do. A duplex body, which Kestrel never sends, passes uncounted.
 */
internal class ByteCounting(private val counts: Map<Call, ByteCount>) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val count = counts[chain.call()] ?: return chain.proceed(chain.request())
        val request = chain.request()
        val body = request.body
        val counted = if (body == null || body.isDuplex()) {
            request
        } else {
            request.newBuilder().method(request.method, CountingRequestBody(body, count.sent)).build()
        }
        val response = chain.proceed(counted)
        return response.newBuilder().body(CountingResponseBody(response.body, count.received)).build()
    }
}

private class CountingRequestBody(private val body: RequestBody, private val sent: AtomicLong) : RequestBody() {
    override fun contentType(): MediaType? = body.contentType()

    override fun contentLength(): Long = body.contentLength()

    override fun isOneShot(): Boolean = body.isOneShot()

    override fun writeTo(sink: BufferedSink) {
        // A segment at a time, so that a write that fails still leaves the count of the segments before it.
        val counting = object : ForwardingSink(sink) {
            override fun write(source: Buffer, byteCount: Long) {
                var left = byteCount
                while (left > 0) {
                    val part = minOf(left, SEGMENT)
                    super.write(source, part)
                    sent.addAndGet(part)
                    left -= part
                }
            }
        }.buffer()
        body.writeTo(counting)
        counting.emit()
    }

    private companion object {
        const val SEGMENT = 8_192L
    }
}

private class CountingResponseBody(private val body: ResponseBody, private val received: AtomicLong) : ResponseBody() {
    private val source: BufferedSource = object : ForwardingSource(body.source()) {
        override fun read(sink: Buffer, byteCount: Long): Long {
            val read = super.read(sink, byteCount)
            if (read > 0) received.addAndGet(read)
            return read
        }
    }.buffer()

    override fun contentType(): MediaType? = body.contentType()

    override fun contentLength(): Long = body.contentLength()

    override fun source(): BufferedSource = source
}
