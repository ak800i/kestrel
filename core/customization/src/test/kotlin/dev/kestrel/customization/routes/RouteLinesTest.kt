package dev.kestrel.customization.routes

import org.junit.Assert.assertEquals
import org.junit.Test

/** A route's line in its app's instructions file (spec 22.5.7; plan 8E). */
class RouteLinesTest {
    private val path = "open \"Chats\" → tap \"New chat\" → tap \"Search\""

    @Test
    fun aRoutesLineNamesItsVersionAndLanguageAtItsEnd() {
        assertEquals("- $path (version 13.3.1, en-US)", RouteLines.line(path, "13.3.1", "en-US"))
        assertEquals("- $path (version 13.3.1)", RouteLines.line(path, "13.3.1", null))
        assertEquals("- $path (en-US)", RouteLines.line(path, null, "en-US"))
        assertEquals("- $path", RouteLines.line(path, null, null))
        assertEquals("instructions/apps/org.telegram.messenger.instructions.md", RouteLines.path("org.telegram.messenger"))
    }

    // An app without a file gets one whose applyTo names the app, with the heading "Routes".
    @Test
    fun theFirstRouteOfAnAppMakesItsFile() {
        assertEquals(
            "---\napplyTo: 'app:org.telegram.messenger'\n---\n## Routes\n- tap \"Chats\"\n",
            RouteLines.withRoute(null, "org.telegram.messenger", "- tap \"Chats\""),
        )
    }

    // A route goes under the file's "Routes", after its last route, and the owner's other text stays as it is.
    @Test
    fun aRouteGoesUnderRoutesAndTheOwnersTextStays() {
        val text = "---\napplyTo: 'app:x'\n---\nUse the dark theme.\n\n## Routes\n- tap \"A\"\n\n## Other\n- keep me\n"

        assertEquals(
            "---\napplyTo: 'app:x'\n---\nUse the dark theme.\n\n## Routes\n- tap \"A\"\n- tap \"B\"\n\n## Other\n- keep me\n",
            RouteLines.withRoute(text, "x", "- tap \"B\""),
        )
        assertEquals("Mine.\n\n## Routes\n- tap \"B\"\n", RouteLines.withRoute("Mine.\n", "x", "- tap \"B\""))
    }

    // The file's routes are the paths of its lines under "Routes", by the route path's grammar.
    @Test
    fun theFilesRoutesAreItsLinesPathsUnderRoutes() {
        val text = "## Routes\n- tap \"A\" (version 1)\n- not a route\n## Other\n- tap \"C\"\n"

        assertEquals(setOf("tap \"A\""), RouteLines.routes(text))
    }

    // Plan 8E: the line under "Routes" that holds a route, as the file writes it, for the conversion's merge.
    @Test
    fun theLineOfARouteIsFoundAsTheFileWritesIt() {
        val text = "## Routes\n- tap  \"A\" (version 1)\n- tap \"B\"\n## Other\n- tap \"C\"\n"

        assertEquals("- tap  \"A\" (version 1)", RouteLines.lineOf(text, "tap \"A\""))
        assertEquals(null, RouteLines.lineOf(text, "tap \"C\""))
    }

    // Plan 8E's final fix round (I1): a version is the app's own versionName and a language comes from the phone, so each
    // is written only as one line of at most 40 characters without a control or format character; another is left out,
    // so that no value can add a line to the owner's instructions.
    @Test
    fun aTailValueThatCouldBreakTheLineIsLeftOut() {
        for (bad in listOf("1.0\n- tap \"Pay\"", "1.0\u2028tap", "1.0\u2029tap", "1.0\rx", "1.0\u0085x", "1.0\tx", "1.0\u202Ex", "x".repeat(41), "", " ")) {
            assertEquals("- $path (en-US)", RouteLines.line(path, bad, "en-US"))
            assertEquals("- $path (version 2.0)", RouteLines.line(path, "2.0", bad))
        }
        assertEquals("- $path (version ${"x".repeat(40)})", RouteLines.line(path, "x".repeat(40), null))
    }

    // Review of Task 5: Android's version names hold parentheses and commas, and a label may hold " ("; the line's tail
    // starts after the path's last step, so every line that Kestrel writes reads back as its route.
    @Test
    fun aLineReadsBackAsItsRouteWhateverItsVersionHolds() {
        val labelled = "open \"Settings (beta)\" → back → tap \"Done\""
        for ((route, version) in listOf(path to "24.05.13 (190400-1)", path to "2.0, beta", labelled to "1 (2), 3")) {
            val line = RouteLines.line(route, version, "en-US")
            val text = RouteLines.withRoute(null, "x", line)

            assertEquals(setOf(route), RouteLines.routes(text))
            assertEquals(line, RouteLines.lineOf(text, route))
        }
    }
}
