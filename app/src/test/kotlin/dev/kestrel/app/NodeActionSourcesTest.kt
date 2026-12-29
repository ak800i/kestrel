package dev.kestrel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Kestrel's one way to act on another app's screen (design spec, section 14.1): only `OwnActions` performs an action on an
 * accessibility node, and only `GestureRunner` dispatches a gesture, because the touch watcher would take any other click
 * or gesture of Kestrel's for the owner's touch and pause the task. The JVM tests run in the module's folder, `app`.
 */
class NodeActionSourcesTest {
    @Test
    fun onlyOwnActionsActsOnANodeAndOnlyGestureRunnerDispatchesAGesture() {
        val modules = File("../core").listFiles().orEmpty().map { File(it, "src") } + File("src")
        val sources = modules.flatMap { listOf(File(it, "main"), File(it, "debug")) }
            .flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") } }
        assertTrue("Kestrel's sources were not found", sources.size > 100)

        fun callers(call: Regex) = sources.filter { call.containsMatchIn(withoutComments(it.readText())) }.map { it.name }

        assertEquals(listOf("OwnActions.kt"), callers(Regex("""\bperformAction\b""")))
        assertEquals(listOf("GestureRunner.kt"), callers(Regex("""\bdispatchGesture\b""")))
    }
}
