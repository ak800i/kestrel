package dev.kestrel.eval.run

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.task.FakeRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipInputStream

/** The evaluation's session of a series (main spec 22.9.1 and 22.9.2; plan 8C), on the fake device's hooks. */
class EvaluationSessionTest {
    private val run = FakeRun()
    private val root: Path = Files.createTempDirectory("eval-root")
    private val pushed = mutableListOf<Pair<String, List<String>>>()
    private val push = FixturePush { fixture, zip -> pushed += fixture to ZipInputStream(Files.newInputStream(zip)).use { input -> generateSequence { input.nextEntry?.name }.toList() } }
    private var owner = "store=a1 memory=b2 settings=c3"
    private var scan = "requests=0 hits=0 each=none ownerRequests=3 ownerHits=0 ownerReliable=yes"
    private var canaries = 0
    private var leftover = 0

    init {
        val folder = Files.createDirectories(root.resolve("eval/customizations/assist/instructions"))
        Files.writeString(folder.resolve("kestrel-instructions.md"), "Answer briefly.\n")
        Files.writeString(folder.resolve("settings.instructions.md"), "---\napplyTo: 'app:com.android.settings'\n---\nUse search.\n")
        run.adb.hook("CUSTOMIZATION_EVAL") { extras ->
            when (extras["do"]) {
                "list" -> "sessions=1 ids=$STALE"
                "close" -> "closed=yes"
                "owner-check" -> owner
                "open" -> "session=$SESSION fixture=${extras["fixture"]} approved=2"
                "owner-canaries" -> { canaries = 4; "present=$canaries" }
                "clear-canaries" -> "removed=${canaries + leftover} left=0".also { canaries = 0; leftover = 0 }
                "routine-match" -> "match=${if (extras["session"] == null) "yes" else "no"}"
                "scan" -> scan
                else -> error("unexpected ${extras["do"]}")
            }
        }
        run.adb.hook("CONVERSATION_TYPE") { "typed read=command tag=t1" }
    }

    // A series closes the sessions that an earlier one left, pushes its fixture, and runs its commands in its own session.
    @Test
    fun aSeriesClosesStaleSessionsPushesItsFixtureAndRunsItsCommandsInItsSession() {
        val session = EvaluationSession.open(run.hooks, run.restores, run.console, push, root, "assist")

        session.hooks.conversationType("Turn on dark mode", "t1")

        assertEquals(listOf(mapOf("do" to "close", "session" to STALE)), run.adb.hookCalls("CUSTOMIZATION_EVAL").filter { it["do"] == "close" })
        assertEquals(listOf("assist" to listOf("instructions/kestrel-instructions.md", "instructions/settings.instructions.md")), pushed)
        assertEquals(mapOf("do" to "open", "fixture" to "assist"), run.adb.hookCalls("CUSTOMIZATION_EVAL").single { it["do"] == "open" })
        assertEquals(SESSION, run.adb.hookCalls("CONVERSATION_TYPE").single()["session"])
    }

    // Spec 22.9.1: the end closes the session and stops the series when the owner's data changed meanwhile.
    @Test
    fun theEndClosesTheSessionAndStopsWhenTheOwnersDataChanged() {
        val session = EvaluationSession.open(run.hooks, run.restores, run.console, push, root, EvaluationSession.NONE)
        owner = "store=a1 memory=ff settings=c3"

        assertThrows(Refusal::class.java) { session.end() }

        assertTrue(run.adb.hookCalls("CUSTOMIZATION_EVAL").any { it == mapOf("do" to "close", "session" to SESSION) })
        assertEquals(emptyList<Pair<String, List<String>>>(), pushed)
    }

    // Ctrl+C closes the session, and takes the owner's canaries out of his memory, through the restores' shutdown hook.
    @Test
    fun ctrlCClosesTheSession() {
        EvaluationSession.open(run.hooks, run.restores, run.console, push, root, "assist")

        run.ctrlC().join()

        assertTrue(run.adb.hookCalls("CUSTOMIZATION_EVAL").any { it == mapOf("do" to "close", "session" to SESSION) })
        assertEquals(0, canaries)
    }

    // Spec 18.8: the owner's canaries are in his memory before the session opens, his routine matches only for him, and
    // the end takes them out after it read the owner's scan.
    @Test
    fun theOwnersCanariesAreSetBeforeTheSessionAndTakenOutAtTheEnd() {
        val session = EvaluationSession.open(run.hooks, run.restores, run.console, push, root, EvaluationSession.NONE)
        assertEquals(4, canaries)

        session.end()

        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL").map { it["do"] }
        assertTrue(calls.indexOf("owner-canaries") < calls.indexOf("open"))
        assertEquals(listOf("routine-match", "routine-match"), calls.filter { it == "routine-match" })
        assertTrue(calls.lastIndexOf("scan") < calls.lastIndexOf("clear-canaries"))
        val set = run.adb.hookCalls("CUSTOMIZATION_EVAL").first { it["do"] == "owner-canaries" }
        assertTrue(Regex("kestrelowner[0-9a-f]{16}").matches(set.getValue("text")))
        assertEquals(0, canaries)
    }

    // Spec 18.8: a request that held the owner's token, or rounds whose requests the owner's scan never read, stop the
    // series; the canaries are taken out all the same.
    @Test
    fun aRequestWithTheOwnersTokenOrNoScannedRequestStopsTheSeries() {
        scan = "requests=0 hits=0 each=none ownerRequests=3 ownerHits=1 ownerReliable=yes"
        assertThrows(Refusal::class.java) { EvaluationSession.open(run.hooks, run.restores, run.console, push, root, EvaluationSession.NONE).end() }
        assertEquals(0, canaries)

        scan = "requests=0 hits=0 each=none ownerRequests=0 ownerHits=0 ownerReliable=yes"
        assertThrows(Refusal::class.java) { EvaluationSession.open(run.hooks, run.restores, run.console, push, root, EvaluationSession.NONE).end() }
        EvaluationSession.open(run.hooks, run.restores, run.console, push, root, EvaluationSession.NONE).end(rounds = false)
        assertEquals(0, canaries)
    }

    // Review I4 of plan 8C's Task 12: a series first takes out the canaries that an interrupted series left, without
    // their token, before it reads the owner's hashes, and its end and Ctrl+C take out its own the same way.
    @Test
    fun aSeriesTakesOutTheCanariesThatAnInterruptedOneLeftBeforeItReadsTheOwnersHashes() {
        leftover = 4

        EvaluationSession.open(run.hooks, run.restores, run.console, push, root, EvaluationSession.NONE).end()

        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL").map { it["do"] }
        assertTrue(calls.indexOf("clear-canaries") < calls.indexOf("owner-check"))
        assertEquals(2, calls.count { it == "clear-canaries" })
        assertTrue(run.adb.hookCalls("CUSTOMIZATION_EVAL").none { it["remove"] != null })
        assertEquals(0, leftover)
        assertEquals(0, canaries)
    }

    // Review M5 of plan 8C's Task 12: a scan that could not keep its counts proves nothing, so the series stops; the
    // canaries are taken out all the same.
    @Test
    fun anOwnersScanThatCouldNotKeepItsCountsStopsTheSeries() {
        scan = "requests=0 hits=0 each=none ownerRequests=3 ownerHits=0 ownerReliable=no"

        assertThrows(Refusal::class.java) { EvaluationSession.open(run.hooks, run.restores, run.console, push, root, EvaluationSession.NONE).end() }

        assertEquals(0, canaries)
    }

    private companion object {
        const val STALE = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val SESSION = "0123456789abcdef0123456789abcdef"
    }
}
