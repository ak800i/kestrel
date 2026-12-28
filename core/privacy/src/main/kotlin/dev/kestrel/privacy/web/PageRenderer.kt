package dev.kestrel.privacy.web

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import kotlin.time.Duration.Companion.seconds

/**
 * Runs the scripts of a page whose text only they write, in a hidden WebView (design spec, D55 and section 13.1). The
 * WebView is in the process `:reader` ([ReaderService]), which has no network. This class is the main process's side: it
 * starts that process for one page, answers its requests through [client] within [PageParts]' limits, reads the result
 * as untrusted, and ends the process. The round's web lease must be open.
 */
class PageRenderer internal constructor(context: Context, private val client: WebClient, private val service: Class<out ReaderService>) {
    constructor(context: Context, client: WebClient) : this(context, client, ReaderService::class.java)

    private val context = context.applicationContext
    private val onePage = Mutex()

    /** Renders [page], which [client] fetched, for the task [taskId], within 15 s. One page is rendered at a time. */
    suspend fun render(page: WebAnswer.Page, taskId: String? = null): Rendering = onePage.withLock {
        withContext(Dispatchers.IO) {
            withTimeoutOrNull(TIME_LIMIT) { withReader { read(it, page, taskId) } } ?: Rendering.TimedOut
        }
    }

    private suspend fun read(reader: IPageReader, page: WebAnswer.Page, taskId: String?): Rendering {
        // The page's requests: all of them end with the page, and none of their failures ends it.
        val requests = CoroutineScope(currentCoroutineContext() + SupervisorJob(currentCoroutineContext().job))
        val (result, end) = ParcelFileDescriptor.createPipe()
        try {
            result.use {
                end.use {
                    sharedBytes(page.body).use { html -> reader.read(page.address, page.charset?.name(), html, end, PageHost(requests, client, taskId)) }
                }
                return RenderResult.read(result.readAll(RenderResult.MAX_BYTES), page)
            }
        } catch (e: RemoteException) {
            return Rendering.Failed(RenderFailure.CRASHED)
        } catch (e: ErrnoException) {
            return Rendering.Failed(RenderFailure.CRASHED)
        } finally {
            requests.cancel()
        }
    }

    /** Runs [use] with the reader in a new process, and ends the process, whatever happened. */
    private suspend fun withReader(use: suspend (IPageReader) -> Rendering): Rendering {
        while (endReader()) delay(ENDING)
        val link = Link()
        try {
            val starts = context.bindService(Intent(context, service), Context.BIND_AUTO_CREATE, Dispatchers.IO.asExecutor(), link)
            val reader = if (starts) link.reader.await() else null
            return if (reader == null) Rendering.Failed(RenderFailure.CRASHED) else use(reader)
        } finally {
            context.unbindService(link)
            endReader()
        }
    }

    /** Ends the reader's process, also one that hangs or that an earlier process of Kestrel's left. False when there is none. */
    private fun endReader(): Boolean {
        val name = context.packageManager.getServiceInfo(ComponentName(context, service), PackageManager.ComponentInfoFlags.of(0)).processName
        val running = context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().filter { it.processName == name }
        running.forEach { Process.killProcess(it.pid) }
        return running.isNotEmpty()
    }

    private class Link : ServiceConnection {
        /** Null when the process ended before it answered. */
        val reader = CompletableDeferred<IPageReader?>()

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            reader.complete(IPageReader.Stub.asInterface(service))
        }

        override fun onServiceDisconnected(name: ComponentName) {
            reader.complete(null)
        }

        override fun onBindingDied(name: ComponentName) {
            reader.complete(null)
        }
    }

    companion object {
        /** A page with scripts and fewer characters of text than this is worth rendering. */
        const val ENOUGH_TEXT = 200

        private val TIME_LIMIT = 15.seconds
        private const val ENDING = 20L
    }
}

/** What `:reader` can call for one page: it answers while [requests] is active, and does nothing afterwards. */
internal class PageHost(private val requests: CoroutineScope, client: WebClient, taskId: String?) : IPageHost.Stub() {
    private val parts = PageParts { address, maxBytes -> client.getPart(address, taskId, maxBytes) }

    override fun get(address: String?, sink: IPartSink?) {
        if (address == null || sink == null) return
        requests.launch {
            try {
                val part = parts.get(address)
                sharedBytes(part.body).use { sink.answer(part.status, part.mediaType, part.charset, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The process ended or does not take its answers, or the memory is short. The page waits until its own
                // limit; nothing that it causes may reach Kestrel's crash handler.
            }
        }
    }
}

/**
 * Reads at most [limit] bytes until the other process closes its end or ends. It never blocks for long, so a process that
 * writes nothing holds no thread after the caller's time limit.
 */
private suspend fun ParcelFileDescriptor.readAll(limit: Int): ByteArray {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(1 shl 16)
    val input = StructPollfd().also {
        it.fd = fileDescriptor
        it.events = OsConstants.POLLIN.toShort()
    }
    while (bytes.size() < limit) {
        currentCoroutineContext().ensureActive()
        if (Os.poll(arrayOf(input), 100) == 0) continue
        val count = Os.read(fileDescriptor, buffer, 0, minOf(buffer.size, limit - bytes.size()))
        if (count <= 0) break
        bytes.write(buffer, 0, count)
    }
    return bytes.toByteArray()
}
