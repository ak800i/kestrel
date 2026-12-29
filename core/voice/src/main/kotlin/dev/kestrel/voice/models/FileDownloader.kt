package dev.kestrel.voice.models

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Why a download of the models or of Kestrel's update stopped (release plan; D57). A `file` is a path of the manifest, an
 * archive's id or an APK's name, which holds nothing of the owner's, so the settings name it.
 */
sealed interface DownloadFailure {
    /** The phone has no network. */
    data object NoNetwork : DownloadFailure

    /**
     * The network counts its data, such as mobile data, and the owner allowed only networks that do not. [wifi]: the
     * network is a Wi-Fi that Android rates as metered, such as a phone's hotspot.
     */
    data class MeteredNetwork(val wifi: Boolean = false) : DownloadFailure

    /** The download needs [neededBytes] of space, and its folder has [freeBytes]. */
    data class NotEnoughSpace(val neededBytes: Long, val freeBytes: Long) : DownloadFailure

    /** A server answered with the HTTP [status], which is neither a success nor a redirect, or with too many redirects. */
    data class Server(val file: String, val status: Int) : DownloadFailure

    /** The network allowlist refused a host, such as a redirect to a host that is not the download's. */
    data class Refused(val file: String) : DownloadFailure

    /** The connection failed or broke. */
    data class Connection(val file: String) : DownloadFailure

    /** Kestrel could not write to the download's folder. */
    data class Storage(val file: String) : DownloadFailure

    /** The file's size or SHA-256 hash differs from the one that it should have, so Kestrel deleted it. */
    data class Damaged(val file: String) : DownloadFailure

    /** Any other failure, which the caller reports by its classes. */
    data object Unexpected : DownloadFailure
}

/** A download that stopped for [failure]. Its message is only the failure's kind. */
class DownloadException(val failure: DownloadFailure, cause: Throwable? = null) :
    IOException(failure::class.java.simpleName, cause)

/** One file to download from [url]: [name] is what a failure calls it, and [part] holds its bytes. */
class FileDownload(val name: String, val url: String, val size: Long, val sha256: String, val part: File)

/**
 * Downloads one file at a time through [calls], the network gateway's: the models' files ([ModelDownloader]) and the APK of
 * Kestrel's update (D57). A part file that an earlier download left goes on with an HTTP range, and one whose size or
 * SHA-256 hash is not the file's is deleted. Redirects are followed here, one request at a time, because the gateway
 * follows none, so that the allowlist checks each host. [decorate] marks each request for the allowlist and the network
 * log, and [refused] tells the allowlist's refusal from other failures.
 */
class FileDownloader(
    private val calls: Call.Factory,
    private val refused: (IOException) -> Boolean = { false },
    private val decorate: (Request.Builder) -> Request.Builder = { it },
) {
    /**
     * Brings [download]'s part file to its full size and checks its hash, or throws [DownloadException]. [gate] says whether
     * the network may be used now: before each request, each redirect's too, while the bytes come, because the phone can
     * change its network at any time, and when a connection broke, which such a change does. [count] hears the bytes as they come, less those of a part
     * that starts over. A cancellation cancels the request that runs, also while it waits for the server, and keeps the
     * part file.
     */
    suspend fun fetch(download: FileDownload, gate: () -> DownloadFailure? = { null }, count: (Long) -> Unit = {}): Unit = withContext(Dispatchers.IO) {
        val cancellable = CancellableCalls(calls)
        // A blocking request or read does not see the coroutine's cancellation, so the cancellation cancels the call.
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            suspendCancellableCoroutine<Unit> { it.invokeOnCancellation { cancellable.cancel() } }
        }
        try {
            fetch(download, gate, count, cancellable)
        } finally {
            watcher.cancel()
        }
    }
    private suspend fun fetch(download: FileDownload, gate: () -> DownloadFailure?, count: (Long) -> Unit, calls: Call.Factory) {
        val part = download.part
        part.parentFile?.mkdirs()
        if (part.length() > download.size) {
            count(-download.size)
            part.delete()
        }
        if (part.length() < download.size) {
            val start = part.length()
            open(download, start, gate, calls).use { response ->
                // A server that ignores the range sends the whole file again.
                val append = start > 0 && response.code == 206
                if (start > 0 && !append) count(-start)
                val output = try {
                    FileOutputStream(part, append)
                } catch (e: IOException) {
                    throw DownloadException(DownloadFailure.Storage(download.name), e)
                }
                // The output stream has truncated a part that starts over, so the part's length is where this body begins.
                try {
                    output.use { copy(response.body.byteStream(), it, download.name, download.size - part.length(), gate, count) }
                } catch (e: DownloadException) {
                    if (e.failure is DownloadFailure.Damaged) part.delete()
                    throw e
                }
            }
        }
        if (part.length() != download.size || sha256(part) != download.sha256) {
            part.delete()
            throw DownloadException(DownloadFailure.Damaged(download.name))
        }
    }

    /** The response with the file's bytes from [start] on, after at most [MAX_REDIRECTS] redirects. */
    private suspend fun open(download: FileDownload, start: Long, gate: () -> DownloadFailure?, calls: Call.Factory): Response {
        var url = download.url.toHttpUrl()
        var status = 0
        repeat(MAX_REDIRECTS + 1) {
            gate()?.let { throw DownloadException(it) }
            val builder = Request.Builder().url(url)
            if (start > 0) builder.header("Range", "bytes=$start-")
            val response = try {
                calls.newCall(decorate(builder).build()).execute()
            } catch (e: IOException) {
                // A call that the cancellation cancelled fails with an IOException, which is the cancellation.
                currentCoroutineContext().ensureActive()
                val failure = if (refused(e)) DownloadFailure.Refused(download.name) else gate() ?: DownloadFailure.Connection(download.name)
                throw DownloadException(failure, e)
            }
            status = response.code
            if (status == 200 || status == 206) return response
            val location = response.header("Location")?.let { response.request.url.resolve(it) }
            response.close()
            if (status !in REDIRECTS || location == null) throw DownloadException(DownloadFailure.Server(download.name, status))
            url = location
        }
        throw DownloadException(DownloadFailure.Server(download.name, status))
    }

    /** Copies at most [limit] bytes; a longer body is not the manifest's file, and it would fill the storage. */
    private suspend fun copy(input: InputStream, output: OutputStream, name: String, limit: Long, gate: () -> DownloadFailure?, count: (Long) -> Unit) {
        val buffer = ByteArray(BUFFER_BYTES)
        var left = limit
        var unchecked = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            if (unchecked >= GATE_BYTES) {
                gate()?.let { throw DownloadException(it) }
                unchecked = 0
            }
            val read = try {
                input.read(buffer)
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                throw DownloadException(gate() ?: DownloadFailure.Connection(name), e)
            }
            if (read < 0) return
            if (read > left) throw DownloadException(DownloadFailure.Damaged(name))
            left -= read
            unchecked += read
            try {
                output.write(buffer, 0, read)
            } catch (e: IOException) {
                throw DownloadException(DownloadFailure.Storage(name), e)
            }
            count(read.toLong())
        }
    }

    /** Makes [calls]' calls, and [cancel] cancels those that it made and every later one. */
    private class CancellableCalls(private val calls: Call.Factory) : Call.Factory {
        private val made = mutableListOf<Call>()
        private var cancelled = false

        @Synchronized
        override fun newCall(request: Request): Call = calls.newCall(request).also { if (cancelled) it.cancel() else made += it }

        @Synchronized
        fun cancel() {
            cancelled = true
            made.forEach(Call::cancel)
        }
    }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024

        /** How many bytes come between two looks at the network, each of which asks Android. */
        const val GATE_BYTES = 256 * 1024
        const val MAX_REDIRECTS = 5
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
    }
}
