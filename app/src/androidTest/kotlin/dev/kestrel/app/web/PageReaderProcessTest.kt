package dev.kestrel.app.web

import android.app.ActivityManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.web.PageRenderer
import dev.kestrel.privacy.web.Rendering
import dev.kestrel.privacy.web.WebAnswer
import dev.kestrel.privacy.web.WebClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The hidden page reader's process inside Kestrel's own app, with the app's manifest and [KestrelApplication] (design spec,
 * D55 and section 7.2). The page is made up and asks for nothing, so no request leaves Kestrel.
 */
@RunWith(AndroidJUnit4::class)
class PageReaderProcessTest {
    @get:Rule
    val screen = ScreenServiceRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph = (context.applicationContext as KestrelApplication).graph
    private val renderer = PageRenderer(context, WebClient(graph.network, "test"))

    /** Renders a page that stays busy until the reader's limit, and runs [during] with the reader's process while it does. */
    private fun rendering(during: suspend (pid: Int) -> Unit): Rendering = runBlocking {
        val html = "<!doctype html><p id=\"out\">text</p><script>setInterval(() => document.getElementById('out').textContent += ' more', 50)</script>"
        val page = WebAnswer.Page("https://page.example.com/", "text/html", Charsets.UTF_8, html.encodeToByteArray(), cut = false)
        val result = async(Dispatchers.IO) { renderer.render(page) }
        val pid = withTimeout(10_000) {
            var found: Int? = null
            while (found == null) {
                delay(20)
                found = context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().firstOrNull { it.processName == "dev.kestrel:reader" }?.pid
            }
            found
        }
        // The page's WebView is up by then.
        delay(3_000)
        during(pid)
        result.await()
    }

    /** The files that the process [pid] holds open or has mapped. */
    private fun filesOf(pid: Int): Set<String> =
        File("/proc/$pid/fd").listFiles().orEmpty().mapNotNull { runCatching { it.canonicalPath }.getOrNull() }.toSet() +
            File("/proc/$pid/maps").readLines().map { it.substringAfterLast(' ') }

    @Test
    fun nothingOfKestrelsStartsInTheReadersProcess() {
        val own = listOf(KestrelDatabase.FILE_NAME, "libsherpa", "libonnxruntime", "/files/")
        fun ownIn(files: Set<String>) = own.filter { part -> files.any { part in it } }
        var inReader: Set<String> = emptySet()
        val main = filesOf(android.os.Process.myPid())

        val rendering = rendering { inReader = filesOf(it) }

        assertTrue("$rendering", rendering is Rendering.Page)
        assertTrue("the reader's WebView is not in its files", inReader.any { "webview" in it.lowercase() })
        assertTrue("Kestrel's own process has its database open", KestrelDatabase.FILE_NAME in ownIn(main))
        assertEquals(emptyList<String>(), ownIn(inReader))
    }

    @Test
    fun noWindowAppearsWhileAPageIsRendered() {
        fun windows() = screen.automation.windows.map { it.id to it.title?.toString() }.toSet()
        fun kestrels() = screen.shell("dumpsys window windows").lines().filter { "Window{" in it && "dev.kestrel" in it }.map { it.substringAfter("Window{").substringBefore('}') }.toSet()
        val before = windows() to kestrels()
        var during: Pair<Set<Pair<Int, String?>>, Set<String>>? = null

        rendering { during = windows() to kestrels() }

        assertEquals(before, during)
    }
}
