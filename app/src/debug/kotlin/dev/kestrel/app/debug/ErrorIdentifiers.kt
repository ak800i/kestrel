package dev.kestrel.app.debug

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

/**
 * The call factory of provider-live's agent case (plan 9A, Task 2): it passes every call to [inner], and keeps the
 * identifiers of the newest error reply, a reply whose status is not 2xx, for [take]: its JSON's `error.type`,
 * `error.param` and `error.code`, each only when it is an identifier ([IDENTIFIER]), so that no part of the error's
 * message, nor any other text of the provider, is kept (spec 14.2). The body is peeked, so the caller reads it whole.
 */
internal class ErrorIdentifiers(private val inner: Call.Factory) : Call.Factory {
    private val newest = AtomicReference<Map<String, String>>(emptyMap())

    /** The identifiers of the newest error reply since the last take, or none. */
    fun take(): Map<String, String> = newest.getAndSet(emptyMap())

    override fun newCall(request: Request): Call = Observed(inner.newCall(request))

    private fun observe(response: Response) {
        if (response.isSuccessful) return
        // An exception must not leave the callback, or the caller would wait for its reply for ever.
        val text = try {
            response.peekBody(PEEK_BYTES).string()
        } catch (e: IOException) {
            return
        }
        newest.set(of(text))
    }

    private inner class Observed(private val call: Call) : Call by call {
        override fun execute(): Response = call.execute().also(::observe)

        override fun enqueue(responseCallback: Callback) {
            call.enqueue(
                object : Callback {
                    override fun onResponse(call: Call, response: Response) {
                        observe(response)
                        responseCallback.onResponse(this@Observed, response)
                    }

                    override fun onFailure(call: Call, e: IOException) = responseCallback.onFailure(this@Observed, e)
                },
            )
        }

        override fun clone(): Call = Observed(call.clone())
    }

    companion object {
        private val IDENTIFIER = Regex("^[a-z0-9_.]{1,64}$")
        private val FIELDS = listOf("type", "param", "code")
        private const val PEEK_BYTES = 16_384L
        private val json = Json { isLenient = true }

        /** The identifiers of an error reply's body [text], in the order type, param, code. */
        fun of(text: String): Map<String, String> {
            val error = try {
                (json.parseToJsonElement(text) as? JsonObject)?.get("error") as? JsonObject
            } catch (e: SerializationException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            } ?: return emptyMap()
            return FIELDS.mapNotNull { field ->
                (error[field] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf(IDENTIFIER::matches)?.let { field to it }
            }.toMap()
        }
    }
}
