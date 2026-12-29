package dev.kestrel.privacy.network

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException

/** Runs the call and reads its response on OkHttp's thread; cancelling the coroutine cancels the call. */
suspend fun <T> Call.await(read: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onResponse(call: Call, response: Response) = continuation.resumeWith(runCatching { response.use(read) })

            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
        },
    )
}
