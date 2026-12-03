package dev.kestrel.build.audit

import org.junit.Assert.assertEquals
import org.junit.Test

/** The release audit of the debug source set's classes (plan 8E; design spec, section 16.1). */
class DebugClassesTest {
    private val forbidden = DebugClasses.parse("# The debug source set's packages.\ndev/kestrel/app/debug/\n")

    // A release build's classes may hold no class of a debug package, such as an evaluation session's learning switch.
    @Test
    fun aClassOfADebugPackageIsFound() {
        val classes = listOf("dev/kestrel/app/AppGraph.class", "dev/kestrel/app/debug/EvaluationSessions.class", "dev/kestrel/app/debugging/Other.class")

        assertEquals(listOf("dev/kestrel/app/debug/EvaluationSessions.class"), DebugClasses.found(classes, forbidden))
    }

    @Test
    fun aReleaseWithoutThemIsClean() {
        assertEquals(emptyList<String>(), DebugClasses.found(listOf("dev/kestrel/app/AppGraph.class"), forbidden))
    }
}
