package dev.kestrel.privacy.web

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import android.webkit.WebView
import dev.kestrel.privacy.network.ProcessNetwork
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The hidden page reader's process, `:reader` (design spec, D55 and section 13.1), which the manifest denies `INTERNET`.
 * It loads a page only after Android refused it a socket, and one page only: [PageRenderer], in the main process, ends the
 * process after each page.
 */
internal open class ReaderService : Service() {
    private val used = AtomicBoolean()

    override fun onCreate() {
        super.onCreate()
        WebView.setDataDirectorySuffix("reader")
    }

    override fun onBind(intent: Intent): IBinder = object : IPageReader.Stub() {
        override fun read(address: String, charset: String?, page: SharedMemory?, result: ParcelFileDescriptor, host: IPageHost) {
            val html = page.takeBytes()
            if (!used.compareAndSet(false, true)) return result.close()
            if (!ProcessNetwork.isDenied()) return write(RenderResult.NETWORK_NOT_DENIED, "", result)
            Handler(Looper.getMainLooper()).post {
                HiddenPage(this@ReaderService, address, charset, html, host) { outcome, text -> write(outcome, text, result) }.start()
            }
        }
    }

    // On a thread of its own, because a pipe holds only a part of a page until the main process reads it.
    private fun write(outcome: RenderResult, html: String, result: ParcelFileDescriptor) {
        thread(name = "page-result") {
            try {
                outcome.write(html, ParcelFileDescriptor.AutoCloseOutputStream(result))
            } catch (e: IOException) {
                // The main process stopped waiting, and ends this process.
            }
        }
    }
}
