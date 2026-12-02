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
    private val work: Path = root.resolve("build").resolve("eval").resolve("emulator-5554")
    private val pushed = mutableListOf<Pair<String, List<String>>>()
    private val push = FixturePush { fixture, zip -> pushed += fixture to ZipInputStream(Files.newInputStream(zip)).use { input -> generateSequence { input.nextEntry?.name }.toList() } }
    private var owner = "store=a1 memory=b2 settings=c3"
    private var scan = "requests=0 hits=0 each=none ownerRequests=3 ownerHits=0 ownerReliable=yes"
    private var canaries = 0
    private var leftover = 0
    private var renewed = "yes"
    private var approved = 2
    private var setting: () -> Unit = {}
    private var opening: () -> Unit = {}

    private fun open(fixture: String) = EvaluationSession.open(run.hooks, run.restores, run.console, push, root, work, fixture)

    init {
        val folder = Files.createDirectories(root.resolve("eval/customizations/assist/instructions"))
        Files.writeString(folder.resolve("kestrel-instructions.md"), "Answer briefly.\n")
        Files.writeString(folder.resolve("settings.instructions.md"), "---\napplyTo: 'app:com.android.settings'\n---\nUse search.\n")
        run.adb.hook("CUSTOMIZATION_EVAL") { extras ->
            when (extras["do"]) {
                "list" -> "sessions=1 ids=$STALE"
                "close" -> "closed=yes"
                "owner-check" -> owner
                "open" -> { opening(); "session=$SESSION fixture=${extras["fixture"]} approved=${if (extras["fixture"] == EvaluationSession.NONE) 0 else approved}" }
                "owner-canaries" -> { setting(); canaries = 4; "present=$canaries" }
                "clear-canaries" -> "removed=${canaries + leftover} left=0".also { canaries = 0; leftover = 0 }
                "owner-lease" -> "renewed=$renewed"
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
        val session = open("assist")

        session.hooks.conversationType("Turn on dark mode", "t1")

        assertEquals(listOf(mapOf("do" to "close", "session" to STALE)), run.adb.hookCalls("CUSTOMIZATION_EVAL").filter { it["do"] == "close" })
        assertEquals(listOf("assist" to listOf("instructions/kestrel-instructions.md", "instructions/settings.instructions.md")), pushed)
        assertEquals(mapOf("do" to "open", "fixture" to "assist"), run.adb.hookCalls("CUSTOMIZATION_EVAL").single { it["do"] == "open" })
        assertEquals(SESSION, run.adb.hookCalls("CONVERSATION_TYPE").single()["session"])
    }

    // Spec 22.9.1: the end closes the session and stops the series when the owner's data changed meanwhile.
    @Test
    fun theEndClosesTheSessionAndStopsWhenTheOwnersDataChanged() {
        val session = open(EvaluationSession.NONE)
        owner = "store=a1 memory=ff settings=c3"

        assertThrows(Refusal::class.java) { session.end(rounds = true) }

        assertTrue(run.adb.hookCalls("CUSTOMIZATION_EVAL").any { it == mapOf("do" to "close", "session" to SESSION) })
        assertEquals(emptyList<Pair<String, List<String>>>(), pushed)
    }

    // Ctrl+C closes the session, and takes the owner's canaries out of his memory, through the restores' shutdown hook.
    @Test
    fun ctrlCClosesTheSession() {
        open("assist")

        run.ctrlC().join()

        assertTrue(run.adb.hookCalls("CUSTOMIZATION_EVAL").any { it == mapOf("do" to "close", "session" to SESSION) })
        assertEquals(0, canaries)
    }

    // Spec 18.8: the owner's canaries are in his memory before the session opens, his routine matches only for him, and
    // the end takes them out after it read the owner's scan.
    @Test
    fun theOwnersCanariesAreSetBeforeTheSessionAndTakenOutAtTheEnd() {
        val session = open(EvaluationSession.NONE)
        assertEquals(4, canaries)

        session.end(rounds = true)

        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL").map { it["do"] }
        assertTrue(calls.indexOf("owner-canaries") < calls.indexOf("open"))
        assertEquals(listOf("routine-match", "routine-match"), calls.filter { it == "routine-match" })
        assertTrue(calls.lastIndexOf("scan") < calls.lastIndexOf("clear-canaries"))
        val set = run.adb.hookCalls("CUSTOMIZATION_EVAL").first { it["do"] == "owner-canaries" }
        assertTrue(Regex("kestrelowner[0-9a-f]{16}").matches(set.getValue("text")))
        assertEquals(0, canaries)
    }

    // Review N1 of the re-check of plan 8C's Task 12: the series renews the lease of the canaries that it set, by their
    // token, and a lease that ran out, after which Kestrel took them out, stops the series.
    @Test
    fun theSeriesRenewsItsCanariesLeaseAndALeaseThatRanOutStopsIt() {
        val session = open(EvaluationSession.NONE)
        val token = run.adb.hookCalls("CUSTOMIZATION_EVAL").first { it["do"] == "owner-canaries" }.getValue("text")

        session.renew()

        assertEquals(mapOf("do" to "owner-lease", "text" to token), run.adb.hookCalls("CUSTOMIZATION_EVAL").single { it["do"] == "owner-lease" })
        renewed = "no"
        assertThrows(Refusal::class.java) { session.renew() }
    }

    // Spec 18.8: a request that held the owner's token, or rounds whose requests the owner's scan never read, stop the
    // series; the canaries are taken out all the same.
    @Test
    fun aRequestWithTheOwnersTokenOrNoScannedRequestStopsTheSeries() {
        scan = "requests=0 hits=0 each=none ownerRequests=3 ownerHits=1 ownerReliable=yes"
        assertThrows(Refusal::class.java) { open(EvaluationSession.NONE).end(rounds = true) }
        assertEquals(0, canaries)

        scan = "requests=0 hits=0 each=none ownerRequests=0 ownerHits=0 ownerReliable=yes"
        assertThrows(Refusal::class.java) { open(EvaluationSession.NONE).end(rounds = true) }
        open(EvaluationSession.NONE).end(rounds = false)
        assertEquals(0, canaries)
    }

    // Review I4 of plan 8C's Task 12: a series first takes out the canaries that an interrupted series left, without
    // their token, before it reads the owner's hashes, and its end and Ctrl+C take out its own the same way.
    @Test
    fun aSeriesTakesOutTheCanariesThatAnInterruptedOneLeftBeforeItReadsTheOwnersHashes() {
        leftover = 4

        open(EvaluationSession.NONE).end(rounds = true)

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

        assertThrows(Refusal::class.java) { open(EvaluationSession.NONE).end(rounds = true) }

        assertEquals(0, canaries)
    }

    // Review I1 of plan 8C's Task 13: a series that stops with an error runs every restore, as Session.guarded does; the
    // owner's scan and his hashes are checked then too, after the session's close and before and after the canaries go.
    @Test
    fun aSeriesThatStopsWithAnErrorStillChecksTheOwnersScanAndHashes() {
        open(EvaluationSession.NONE)
        owner = "store=a1 memory=ff settings=c3"
        scan = "requests=0 hits=0 each=none ownerRequests=3 ownerHits=1 ownerReliable=yes"

        val failures = run.restores.runAll()

        assertEquals(
            listOf("the check of the owner's scan", "the check that the owner's customizations, memory and safety settings are unchanged"),
            failures.map { it.what },
        )
        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL").map { it["do"] }
        assertEquals(listOf("close", "scan", "clear-canaries", "owner-check"), calls.takeLast(4))
        assertEquals(0, canaries)
    }

    // Review I1: Ctrl+C after the rounds reports a request that held the owner's canaries and a change of his data.
    @Test
    fun ctrlCAfterTheRoundsReportsTheOwnersScanAndAChangeOfHisData() {
        open("assist")
        owner = "store=a1 memory=ff settings=c3"
        scan = "requests=0 hits=0 each=none ownerRequests=3 ownerHits=1 ownerReliable=yes"

        run.ctrlC().join()

        assertTrue(run.console.warnings.toString(), run.console.warnings.any { it.startsWith("Not put back: the check of the owner's scan (") })
        assertTrue(run.console.warnings.any { it.startsWith("Not put back: the check that the owner's customizations, memory and safety settings are unchanged (") })
        assertEquals(0, canaries)
    }

    // Review I2: Ctrl+C while the canaries are being set waits for the set, and then takes them out; the session never opens.
    @Test
    fun ctrlCDuringTheCanariesSetTakesThemOutAfterTheSet() {
        var hook: Thread? = null
        setting = { hook = run.ctrlC() }

        assertThrows(Stopping::class.java) { open("assist") }
        hook!!.join()

        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL").map { it["do"] }
        assertTrue(calls.lastIndexOf("owner-canaries") < calls.lastIndexOf("clear-canaries"))
        assertTrue("open" !in calls)
        assertEquals(0, canaries)
    }

    // Review I2: Ctrl+C while the session opens waits for the open, and then closes the session that it opened.
    @Test
    fun ctrlCDuringTheOpenClosesTheSessionAfterIt() {
        var hook: Thread? = null
        opening = { hook = run.ctrlC() }

        assertThrows(Stopping::class.java) { open("assist") }
        hook!!.join()

        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL")
        assertTrue(calls.indexOfFirst { it["do"] == "open" } < calls.indexOfFirst { it == mapOf("do" to "close", "session" to SESSION) })
        assertEquals(0, canaries)
    }

    // Review M2: the end reports every restore that failed, each with what to do by hand, and names them all.
    @Test
    fun theEndReportsEveryFailureAndNamesThemAll() {
        val session = open(EvaluationSession.NONE)
        owner = "store=a1 memory=ff settings=c3"
        scan = "requests=0 hits=0 each=none ownerRequests=3 ownerHits=1 ownerReliable=yes"

        val refusal = assertThrows(Refusal::class.java) { session.end(rounds = true) }

        assertTrue(refusal.message!!, refusal.message!!.contains("the check of the owner's scan") && refusal.message!!.contains("are unchanged"))
        assertEquals(2, run.console.warnings.count { it.startsWith("Not put back: ") && it.contains(" By hand: ") })
        assertEquals(0, run.restores.size)
    }

    // Review M4: the open proves that none is an empty store and that every file of the fixture was approved.
    @Test
    fun anOpenThatApprovedOtherThanTheFixturesFilesStopsTheSeries() {
        approved = 1

        assertThrows(Refusal::class.java) { open("assist") }

        run.restores.runAll()
        assertTrue(run.adb.hookCalls("CUSTOMIZATION_EVAL").any { it == mapOf("do" to "close", "session" to SESSION) })
        assertEquals(0, canaries)
    }

    // Review M6: the fixture's zip is the device's own, in its work folder, and its copy on the device goes on every path.
    @Test
    fun theFixturesZipIsTheDevicesOwnAndItsCopyOnTheDeviceAlwaysGoes() {
        val zips = mutableListOf<Path>()
        EvaluationSession.open(run.hooks, run.restores, run.console, { _, zip -> zips.add(zip) }, root, work, "assist")
        assertEquals(listOf(work.resolve("fixture-assist.zip")), zips)

        run.adb.on("^run-as dev\\.kestrel sh -c 'mkdir -p files/customization-fixtures.*") { null }
        assertTrue(runCatching { DeviceFixturePush(run.device).push("assist", zips.single()) }.isFailure)
        assertTrue(run.adb.commands.any { it == "rm -f /data/local/tmp/kestrel-fixture.zip" })
    }

    private companion object {
        const val STALE = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val SESSION = "0123456789abcdef0123456789abcdef"
    }
}
