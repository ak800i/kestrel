package dev.kestrel.privacy.network

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * The evaluation's made-up web (web research plan, Evaluation), in debug builds only: the hosts below the reserved name
 * `.test`, whose pages [pages] gives. It stands behind the gateway's own rules, so a fixture's request needs the web lease
 * and HTTPS like any other, and it never leaves the phone.
 *
 * While it [watch]es, it also keeps the address of every web request that the gateway lets through, to any host, so that a
 * run can be judged by what it really asked for. The addresses stay in memory and only [requests] reads them.
 */
object FixtureWeb {
    /** One page or part of a page. */
    class Page(val mediaType: String, val body: ByteArray)

    /** The page at an address of a `.test` host, or null when the made-up web has none there. */
    @Volatile
    var pages: (HttpUrl) -> Page? = { null }

    private var watched: MutableList<String>? = null

    /** Forgets every address and keeps the next ones. */
    @Synchronized
    fun watch() {
        watched = mutableListOf()
    }

    /** Forgets every address and keeps no more. */
    @Synchronized
    fun stop() {
        watched = null
    }

    /** The addresses since [watch], or null while it does not watch. */
    @Synchronized
    fun requests(): List<String>? = watched?.toList()

    @Synchronized
    internal fun note(address: String) {
        watched?.add(address)
    }

    internal val interceptor = Interceptor { chain ->
        val request = chain.request()
        note(request.url.toString())
        if (!request.url.host.endsWith(".test")) return@Interceptor chain.proceed(request)
        val page = pages(request.url)
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(if (page == null) 404 else 200)
            .message(if (page == null) "Not Found" else "OK")
            .body((page?.body ?: ByteArray(0)).toResponseBody((page?.mediaType ?: "text/plain").toMediaType()))
            .build()
    }
}

/** Puts the evaluation's made-up web behind the gateway's rules. The release build's own function adds nothing. */
internal fun OkHttpClient.Builder.addFixtureWeb(): OkHttpClient.Builder = addInterceptor(FixtureWeb.interceptor)
