package dev.kestrel.privacy.web

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.os.SharedMemory
import android.os.SystemClock
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewFeature
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * One page in a hidden WebView (design spec, D55): the page at [address] with the HTML [html], whose scripts run and whose
 * requests only [host] answers. It gives [done] the result once, after the WebView is gone and its storage is cleared. It
 * keeps the page on its own address and gives it no power of Kestrel's, but it does not lock the network: the process
 * that [ReaderService] runs in does. Every function runs on the main thread, except the requests' answers.
 */
@SuppressLint("SetJavaScriptEnabled")
internal class HiddenPage(
    private val context: Context,
    private val address: String,
    private val charset: String?,
    private val html: ByteArray,
    private val host: IPageHost,
    private val done: (RenderResult, String) -> Unit,
) {
    // A WebView that is in no window never runs what View.post gets.
    private val main = Handler(Looper.getMainLooper())
    private val deadline = SystemClock.elapsedRealtime() + LIMIT
    private val pageGiven = AtomicBoolean()
    private val inFlight = AtomicInteger()
    private var web: WebView? = null
    private var ended = false
    private var lastSeen = ""
    private var restingSince = 0L

    fun start() {
        if (WebView.getCurrentWebViewPackage() == null) return done(RenderResult.NO_WEB_VIEW, "")
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) return done(RenderResult.STORAGE_NOT_CLEARED, "")
        // A page that a script keeps busy, or storage that is never cleared.
        main.postDelayed({ end(if (web == null) RenderResult.STORAGE_NOT_CLEARED else RenderResult.TIMED_OUT) }, LIMIT + READ_LIMIT)
        clearStorage { if (!ended) load() }
    }

    private fun clearStorage(then: () -> Unit) = WebStorageCompat.deleteBrowsingData(WebStorage.getInstance(), context.mainExecutor, then)

    private fun load() {
        CookieManager.getInstance().setAcceptCookie(false)
        ServiceWorkerController.getInstance().apply {
            serviceWorkerWebSettings.blockNetworkLoads = true
            serviceWorkerWebSettings.allowFileAccess = false
            serviceWorkerWebSettings.allowContentAccess = false
            setServiceWorkerClient(
                object : ServiceWorkerClient() {
                    override fun shouldInterceptRequest(request: WebResourceRequest) = answer(request)
                },
            )
        }
        val view = WebView(context)
        web = view
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            blockNetworkLoads = true
            loadsImagesAutomatically = false
            allowFileAccess = false
            allowContentAccess = false
            safeBrowsingEnabled = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            setGeolocationEnabled(false)
            setSupportMultipleWindows(false)
            // The page may know the engine, but not the phone's model.
            userAgentString = userAgentString.replaceFirst(Regex("\\([^)]*\\)"), "(Linux; Android)")
        }
        view.webViewClient = Client()
        view.webChromeClient = Dialogs()
        // Pages that load as they scroll need a size.
        view.measure(View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, WIDTH, HEIGHT)
        view.loadUrl(address)
        restingSince = SystemClock.elapsedRealtime()
        main.postDelayed(::look, LOOK_EVERY)
    }

    /**
     * Reads how much the page holds. The page is at rest when that did not change and no request ran for a while, which is
     * longer for a page that still has little text. A clock that only changes its digits does not keep a page from resting.
     */
    private fun look() {
        val view = web ?: return
        view.evaluateJavascript(MEASURE) { seen ->
            if (web !== view) return@evaluateJavascript
            val now = SystemClock.elapsedRealtime()
            if (seen != lastSeen || inFlight.get() > 0) {
                lastSeen = seen
                restingSince = now
            }
            val text = seen.trim('"').substringBefore(' ').toIntOrNull() ?: 0
            when {
                now - restingSince >= (if (text >= PageRenderer.ENOUGH_TEXT) REST else LONG_REST) -> take(RenderResult.AT_REST)
                now >= deadline -> take(RenderResult.STILL_BUSY)
                else -> main.postDelayed(::look, LOOK_EVERY)
            }
        }
    }

    private fun take(result: RenderResult) {
        web?.evaluateJavascript(TAKE) { json -> end(result, textOf(json)) }
    }

    /** The string that [json] holds. A page can change what its own functions give, so this can be anything. */
    private fun textOf(json: String): String = try {
        Json.decodeFromString<String>(json)
    } catch (e: SerializationException) {
        ""
    }

    private fun end(result: RenderResult, text: String = "") {
        if (ended) return
        ended = true
        main.removeCallbacksAndMessages(null)
        web?.destroy()
        web = null
        var told = false
        val tell = {
            if (!told) {
                told = true
                done(result, text)
            }
        }
        // The next page clears the storage again before it loads, so this one need not wait for long.
        main.postDelayed(tell, CLEAR_LIMIT)
        clearStorage(tell)
    }

    /** Answers a request of the page or of its service worker, on a thread of the WebView's. */
    private fun answer(request: WebResourceRequest): WebResourceResponse {
        val headers = mapOf(
            // Without cookies or a sign-in, a page can read nothing that it could not fetch by itself.
            "Access-Control-Allow-Origin" to (request.requestHeaders["Origin"] ?: "*"),
            "Access-Control-Allow-Credentials" to "true",
            "Cache-Control" to "no-store",
            "Content-Security-Policy" to NOT_LOADED,
        )
        fun response(status: Int, type: String?, charset: String?, body: ByteArray, more: Map<String, String> = emptyMap()) =
            WebResourceResponse(type, charset, status, if (status == 200) "OK" else "Refused", headers + more, ByteArrayInputStream(body))
        val url = request.url
        allowedPreflight(request)?.let { return response(204, null, null, ByteArray(0), it) }
        if (request.method != "GET" || url.scheme != "https") return response(if (request.isForMainFrame) STAY else 403, null, null, ByteArray(0))
        if (request.isForMainFrame) {
            return if (pageGiven.compareAndSet(false, true)) response(200, "text/html", charset, html) else response(STAY, null, null, ByteArray(0))
        }
        inFlight.incrementAndGet()
        try {
            val part = ask(url.toString())
            return response(part.status, part.mediaType, part.charset, part.body)
        } finally {
            inFlight.decrementAndGet()
        }
    }

    /**
     * The headers that let the page send another site a GET with headers of its own, such as `Content-Type: application/json`,
     * when [request] is WebView's question for one (an `OPTIONS` "preflight"); otherwise null. The question stays here: the
     * main process hears only of the GET, and no site gets the page's headers. The names are repeated, because `*` names no
     * header in a request with credentials.
     */
    private fun allowedPreflight(request: WebResourceRequest): Map<String, String>? {
        fun asked(name: String) = request.requestHeaders.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        if (request.method != "OPTIONS" || request.isForMainFrame || request.url.scheme != "https") return null
        if (asked("Access-Control-Request-Method") != "GET") return null
        return mapOf("Access-Control-Allow-Methods" to "GET") +
            asked("Access-Control-Request-Headers")?.let { mapOf("Access-Control-Allow-Headers" to it) }.orEmpty()
    }

    private fun ask(url: String): Part {
        val answer = CompletableFuture<Part>()
        val sink = object : IPartSink.Stub() {
            override fun answer(status: Int, mediaType: String?, charset: String?, body: SharedMemory?) {
                answer.complete(Part(status, mediaType, charset, body.takeBytes()))
            }
        }
        return try {
            host.get(url, sink)
            answer.get(maxOf(0, deadline - SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS)
        } catch (e: RemoteException) {
            // Kestrel's main process is gone, or the address is too long for one Binder call.
            Part(502)
        } catch (e: TimeoutException) {
            Part(504)
        }
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = answer(request)

        // A frame may load another page of the web; the page itself stays, and no address opens an app.
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            request.isForMainFrame || request.url.scheme != "https"

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            end(RenderResult.RENDERER_GONE)
            return true
        }
    }

    /** Refuses every dialog and permission, and keeps the page's messages out of Android's log. */
    private class Dialogs : WebChromeClient() {
        override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean = refuse(result)

        override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean = refuse(result)

        override fun onJsBeforeUnload(view: WebView, url: String, message: String, result: JsResult): Boolean = refuse(result)

        override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult): Boolean = refuse(result)

        override fun onPermissionRequest(request: PermissionRequest) = request.deny()

        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) = callback.invoke(origin, false, false)

        override fun onConsoleMessage(message: ConsoleMessage): Boolean = true

        private fun refuse(result: JsResult): Boolean {
            result.cancel()
            return true
        }
    }

    private companion object {
        /** When a page that never comes to rest is read as it is. */
        const val LIMIT = 12_000L

        /** How long a page may take to give its text, or its storage to be cleared, after [LIMIT]. */
        const val READ_LIMIT = 1_000L
        const val CLEAR_LIMIT = 500L
        const val LOOK_EVERY = 200L
        const val REST = 1_000L
        const val LONG_REST = 3_000L
        const val WIDTH = 1080
        const val HEIGHT = 2000

        /** "No Content": the WebView then stays on the page that it shows. */
        const val STAY = 204
        const val NOT_LOADED = "img-src 'none'; media-src 'none'; font-src 'none'; object-src 'none'"
        const val MEASURE = "(document.body ? document.body.innerText.length : 0) + ' ' + document.getElementsByTagName('*').length"
        val TAKE = "document.documentElement ? document.documentElement.outerHTML.slice(0, ${RenderResult.MAX_BYTES}) : null"
    }
}
