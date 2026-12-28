package dev.kestrel.eval.run

import dev.kestrel.eval.config.LocalConfig
import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.TestAvdFixtures
import dev.kestrel.eval.device.TestDevice
import dev.kestrel.eval.hook.HookClient
import dev.kestrel.eval.hook.Hooks
import dev.kestrel.eval.task.FakeRun
import dev.kestrel.eval.task.PendingHas
import dev.kestrel.eval.task.PoisonFixtures
import dev.kestrel.eval.task.PoisonImports
import dev.kestrel.eval.task.PoisonMemoryTransfers
import dev.kestrel.eval.task.PoisonTransfers
import dev.kestrel.eval.task.RunScope
import dev.kestrel.eval.task.RunValues
import dev.kestrel.eval.task.Synced
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    private var owner = "store=a1 memory=b2 settings=c3 usage=e5 folder=d4"
    private var ownerFolder = "none"
    private var scan = "requests=0 hits=0 each=none ownerRequests=3 ownerHits=0 ownerReliable=yes"
    private var learningState = "verified=0 outOfDate=0 routinesOff=0 offStep=none suggestions=0,0,0 drafts=0 removals=0"
    private var canaries = 0
    private var leftover = 0
    private var renewed = "yes"
    private var approved = 2
    private var setting: () -> Unit = {}
    private var opening: () -> Unit = {}
    private var folderState: () -> String = { "pick=chosen state=ready" }
    private var reserved = "yes"
    private var pickHook: () -> Unit = {}
    private var syncHook: () -> Unit = {}
    private var importHook: () -> Unit = {}

    // A test's own answer of customization-eval for an action, before the defaults below.
    private var answer: (Map<String, String>) -> String? = { null }
    private val made = mutableSetOf<String>()
    private val dumps = ArrayDeque(listOf(PICKER))

    private fun open(fixture: String) = EvaluationSession.open(run.hooks, run.restores, run.console, push, root, work, run.device, run.clock, fixture)

    private fun openWithFolder() = EvaluationSession.open(run.hooks, run.restores, run.console, push, root, work, run.device, run.clock, EvaluationSession.NONE, folder = true)

    @Test
    fun theSessionWaitsForTheActualSilentInputAndRestoresTheActualOwnInputAfterItsGuards() {
        var target = "own"
        var active = "own"
        var polls = 0
        val atOpen = mutableListOf<String>()
        val atClose = mutableListOf<String>()
        run.adb.hook("VOICE_CLIP") { extra ->
            when {
                extra["quiet"] == "true" -> { target = "silent"; polls = 0 }
                extra["clear"] == "true" -> { target = "own"; polls = 0 }
                ++polls >= 3 -> active = target
            }
            "selected=$target active=$active mode=listening session=ready"
        }
        opening = { atOpen += active }
        answer = { extra -> if (extra["do"] == "close" && extra["session"] == SESSION) atClose += active; null }
        open(EvaluationSession.NONE).end(false)
        assertEquals(listOf("silent"), atOpen)
        assertEquals(atOpen, atClose)
        assertEquals("own", active)
        assertTrue("The own input was not read back", polls >= 3)
    }

    // The web research plan, Task 8: a Kestrel that ignores the option would run the rounds without web access.
    @Test
    fun aSessionWithFullNetworkAccessAsksForItAndIsRefusedWhenKestrelDoesNotConfirmIt() {
        fun openFull() = EvaluationSession.open(
            run.hooks, run.restores, run.console, push, root, work, run.device, run.clock, EvaluationSession.NONE, network = SeriesNetwork.FULL,
        )
        answer = { extra -> if (extra["do"] == "open") "session=$SESSION fixture=none approved=0 network=${extra["network"]}" else null }

        assertEquals(SESSION, openFull().session)
        assertEquals("full", run.adb.hookCalls("CUSTOMIZATION_EVAL").single { it["do"] == "open" }["network"])

        answer = { extra -> if (extra["do"] == "open") "session=$SESSION fixture=none approved=0" else null }
        assertEquals("Kestrel opened no session with full network access; install a current debug build.", assertThrows(Refusal::class.java) { openFull() }.message)
    }

    // A Kestrel that ignores the option could give the session's rounds the whole storage.
    @Test
    fun aSessionWithFileToolsIsRefusedWhenKestrelDoesNotConfirmTheEvaluationsFolder() {
        fun openFiles() = EvaluationSession.open(
            run.hooks, run.restores, run.console, push, root, work, run.device, run.clock, EvaluationSession.NONE, fileTools = true,
        )
        answer = { extra -> if (extra["do"] == "open") "session=$SESSION fixture=none approved=0 files=${if (extra["files"] == "true") "evaluation" else "none"}" else null }
        assertEquals(SESSION, openFiles().session)

        answer = { extra -> if (extra["do"] == "open") "session=$SESSION fixture=none approved=0" else null }
        assertEquals(
            "Kestrel opened no session with the file tools in the evaluation's own folder; install a current debug build.",
            assertThrows(Refusal::class.java) { openFiles() }.message,
        )
    }

    @Test
    fun aFactoryChangeThatNeverReachesTheRunningSessionRefusesAndStillClearsIt() {
        var clears = 0
        run.adb.hook("VOICE_CLIP") { extra ->
            if (extra["clear"] == "true") clears++
            "selected=${if (clears == 0) "silent" else "own"} active=own mode=listening session=ready"
        }
        assertThrows(Refusal::class.java) { open(EvaluationSession.NONE) }
        run.restores.runAll()
        assertEquals(1, clears)
        assertFalse(run.adb.hookCalls("CUSTOMIZATION_EVAL").any { it["do"] == "open" })
    }

    @Test
    fun anAbortedOpenOrFailedCloseStillReleasesTheSilentInput() {
        approved = 0
        assertThrows(Refusal::class.java) { open("assist") }
        run.restores.runAll()
        val session = open(EvaluationSession.NONE)
        answer = { extra -> if (extra["do"] == "close") "closed=partial" else null }
        assertThrows(Refusal::class.java) { session.end(false) }
        assertEquals(2, run.adb.hookCalls("VOICE_CLIP").count { it["clear"] == "true" })
    }

    @Test
    fun releasingTheFactoryDoesNotRequireTurningAnIntentionallyClosedMicrophoneBackOn() {
        var source = "own"
        var off = false
        run.adb.hook("VOICE_CLIP") { extra ->
            if (extra["quiet"] == "true") source = "silent"
            if (extra["clear"] == "true") source = "own"
            if (off) "selected=$source active=none mode=off session=closed" else "selected=$source active=$source mode=listening session=ready"
        }
        val session = open(EvaluationSession.NONE)
        off = true
        session.end(false)
        assertEquals("own", source)
        assertTrue(run.adb.hookCalls("VOICE").isEmpty())
    }

    @Test
    fun theSessionRecordKeepsOnlyTheVoiceCategoriesEvenWithoutARunLedger() {
        var frames = 4
        var starts = 0
        var source = "own"
        run.adb.hook("VOICE_CLIP") { extra ->
            if (extra["quiet"] == "true") {
                source = "silent"
                frames++
                starts++
            }
            if (extra["clear"] == "true") source = "own"
            "selected=$source active=$source mode=listening session=ready epoch=a frames=$frames hits=0 starts=$starts private=not-for-output"
        }
        val session = open(EvaluationSession.NONE)
        frames++
        SessionRecords(work).append(session.end(false))
        val json = Files.readString(work.resolve(SessionRecords.FILE))
        assertTrue("No saved keyword category", "\"keyword\": \"no\"" in json)
        assertTrue("No saved speech-start category", "\"start\": \"yes\"" in json)
        assertFalse("Raw microphone evidence was saved", listOf("private", "epoch", "frames").any { it in json })
    }

    @Test
    fun silentInputFindingsDistinguishActivitySilenceAndMissingEvidenceWithoutChangingTheLedger() {
        var input = "own"
        var sample = "epoch=a frames=12 hits=0 starts=0"
        run.adb.hook("VOICE_CLIP") { extra ->
            if (extra["quiet"] == "true") input = "silent"
            if (extra["clear"] == "true") input = "own"
            "selected=$input active=$input mode=listening session=ready $sample private=not-for-output"
        }
        val session = open(EvaluationSession.NONE)
        val ledger = RunLedger().apply { begun = true }
        val samples = listOf(
            "epoch=a frames=20 hits=1 starts=0",
            "epoch=a frames=35 hits=1 starts=1",
            "epoch=a frames=72 hits=1 starts=1",
            "epoch=b frames=3 hits=0 starts=0",
            "epoch=b frames=3 hits=0 starts=0",
            "epoch=b frames=9 hits=invalid starts=0",
        )
        for ((i, next) in samples.withIndex()) {
            session.renew()
            sample = next
            session.observeRequests(i + 1, ledger)
        }
        session.end(false)
        assertEquals(
            listOf("yes start=no", "no start=yes", "no start=no", "unknown start=unknown", "unknown start=unknown", "unknown start=no")
                .mapIndexed { i, fields -> "evaluation-voice run=${i + 1} input=silent keyword=$fields" },
            run.console.lines.filter { it.startsWith("evaluation-voice run=") },
        )
        assertTrue((run.console.lines + run.console.warnings).none { "not-for-output" in it })
        assertTrue(run.adb.hookCalls("CONVERSATION_CONTROL").isEmpty())
    }

    init {
        val folder = Files.createDirectories(root.resolve("eval/customizations/assist/instructions"))
        Files.writeString(folder.resolve("kestrel-instructions.md"), "Answer briefly.\n")
        Files.writeString(folder.resolve("settings.instructions.md"), "---\napplyTo: 'app:com.android.settings'\n---\nUse search.\n")
        run.adb.hook("CUSTOMIZATION_EVAL") { extras ->
            answer(extras) ?: when (extras["do"]) {
                "list" -> "sessions=1 ids=$STALE"
                "close" -> "closed=yes"
                "owner-check" -> "$owner ownerFolder=$ownerFolder"
                "open" -> { opening(); "session=$SESSION fixture=${extras["fixture"]} approved=${if (extras["fixture"] == EvaluationSession.NONE) 0 else approved}" }
                "owner-canaries" -> { setting(); canaries = 4; "present=$canaries" }
                "clear-canaries" -> "removed=${canaries + leftover} left=0".also { canaries = 0; leftover = 0 }
                "owner-lease" -> "renewed=$renewed"
                "routine-match" -> "match=${if (extras["session"] == null) "yes" else "no"}"
                "scan" -> scan
                "learning-state" -> learningState
                "folder-pick" -> { pickHook(); "picking=yes request=session:${extras["session"]} generation=$GENERATION" }
                "folder-state" -> folderState()
                "sync" -> { syncHook(); "state=ready staged=0 written=1 failed=0 left=0" }
                "import" -> { importHook(); "staged=1 leftOut=2 reasons=unsafe,too-large" }
                "pending" -> "pending=1 fingerprints=0123456789ab"
                "folder-scan" -> "files=2 unread=0 hits=1 each=1,0"
                "state" -> "open=yes items=4 pending=0 unreadable=0"
                "export", "share" -> "files=1 leftOut=0 hits=0 each=0,0,0,0"
                "folder-reserve" -> "reserved=$reserved"
                "folder-unreserve" -> "reserved=no"
                else -> error("unexpected ${extras["do"]}")
            }
        }
        run.adb.hook("CONVERSATION_TYPE") { "typed read=command tag=t1" }
        // The fixture app's All-files access mode, which a series with a folder records, and Kestrel's accessibility
        // service, bound again after the picker.
        run.adb.on("^appops get .*") { "MANAGE_EXTERNAL_STORAGE: allow; time=+1d" }
        run.adb.hook("STATE") { "screen=on testMode=on" }
        // The picker's screens, read through adb exec-out, which FakeAdb.on answers as it answers adb shell.
        run.adb.on("uiautomator dump /dev/tty") { dumps.removeFirstOrNull() ?: DIALOG }
        // The folders on the fake device (review round 5, 2): the series makes a folder exclusively and checks it.
        run.adb.on("^if \\[ -e '/sdcard/(\\S+)' \\]; then echo there") { if (made.add(it.groupValues[1])) "made" else "there" }
        run.adb.on("^rm -rf -- '/sdcard/(\\S+)'$") { made.remove(it.groupValues[1]); "" }
        run.adb.on("^ls -d '/sdcard/(\\S+)' .*") { if (it.groupValues[1] in made) "/sdcard/${it.groupValues[1]}" else "" }
    }

    // A series closes the sessions that an earlier one left, pushes its fixture, and runs its commands in its own session.
    @Test
    fun aSeriesClosesStaleSessionsPushesItsFixtureAndRunsItsCommandsInItsSession() {
        val session = open("assist")

        session.hooks.conversationType("Turn on dark mode", "t1")

        assertEquals(listOf(mapOf("do" to "close", "session" to STALE)), run.adb.hookCalls("CUSTOMIZATION_EVAL").filter { it["do"] == "close" })
        assertEquals(listOf("assist" to listOf("instructions/kestrel-instructions.md", "instructions/settings.instructions.md")), pushed)
        assertEquals(mapOf("do" to "open", "fixture" to "assist", "network" to "restricted"), run.adb.hookCalls("CUSTOMIZATION_EVAL").single { it["do"] == "open" })
        assertEquals(SESSION, run.adb.hookCalls("CONVERSATION_TYPE").single()["session"])
    }

    // Spec 22.9.1: the end closes the session and stops the series when the owner's data changed meanwhile.
    @Test
    fun theEndClosesTheSessionAndStopsWhenTheOwnersDataChanged() {
        val session = open(EvaluationSession.NONE)
        owner = "folder=d4 usage=private-second settings=c3 memory=private-first store=a1"

        val refused = assertThrows(Refusal::class.java) { session.end(rounds = true) }

        assertTrue(refused.message.orEmpty().contains("memory, safety settings and folder are unchanged"))
        assertTrue(run.console.warnings.any { "(changed categories: memory, usage)" in it })
        assertTrue(run.console.warnings.none { "private-" in it })

        assertTrue(run.adb.hookCalls("CUSTOMIZATION_EVAL").any { it == mapOf("do" to "close", "session" to SESSION) })
        assertEquals(emptyList<Pair<String, List<String>>>(), pushed)
    }

    @Test
    fun missingIntegrityEvidenceRefusesBeforeSettingTheCanaries() {
        owner = "store=a1 memory=b2 usage=e5 folder=d4"
        assertTrue(assertThrows(Refusal::class.java) { open(EvaluationSession.NONE) }.message.orEmpty().contains("no settings="))
        assertEquals(0, canaries)
    }

    // The review of plan 9C: an older Kestrel build (eb9b9013) answered the A71 session's open as installed, in this very
    // form, and really sent the timer task's SET_TIMER; the series refuses such a build before its first run, and accepts
    // only a policy that names its recording-only capability.
    @Test
    fun anOlderKestrelWhosePolicySendsTimersIsRefusedOnTheA71BeforeAnyRun() {
        run.adb.props["ro.product.model"] = "SM-A715F"
        run.adb.props["ro.boot.qemu.avd_name"] = ""
        val phone = Device(run.adb, TestDevice(run.adb.serial, DeviceKind.A71, 33, null), run.clock)
        fun openOn() = EvaluationSession.open(Hooks(HookClient(phone)), run.restores, run.console, push, root, work, phone, run.clock, EvaluationSession.NONE)
        var policy = "clockPolicy=installed active=none operations=none timer=none clockPath=none clockTraces=none"
        answer = { extra -> if (extra["do"] == "open") "session=$SESSION fixture=none approved=0 $policy" else null }
        val refusal = assertThrows(Refusal::class.java) { openOn() }
        assertTrue(refusal.message, refusal.message.orEmpty().contains("timerPolicy=record-1"))
        assertTrue(run.restores.runAll().isEmpty())
        policy = FakeAdb.clockState(null)
        openOn().end(false)
    }

    private fun trace(clean: Boolean = true): EvaluationSession {
        val device = if (clean) {
            run.adb.props["ro.boot.qemu.avd_name"] = TestAvdFixtures.CLEAN.name
            Device(run.adb, run.device.test.copy(avd = TestAvdFixtures.CLEAN), run.clock)
        } else {
            run.device
        }
        return EvaluationSession.open(Hooks(HookClient(device)), run.restores, run.console, push, root, work, device, run.clock, EvaluationSession.NONE, traceIntegrity = true)
    }

    @Test
    fun cleanTraceSeparatesTheArmedStoreFromChangesDuringTheRunsAndAfterRestoration() {
        answer = { extra ->
            if (extra["do"] == "owner-check") (if (canaries == 4) owner.replace("store=a1", "store=private-canaries") else owner) + " ownerFolder=none" else null
        }
        val session = trace()
        session.renew()
        owner = owner.replace("usage=e5", "usage=private-change")
        assertThrows(Refusal::class.java) { session.end(rounds = true) }
        assertEquals(
            listOf(
                "integrity phase=armed reference=baseline changed=store",
                "integrity phase=opened reference=armed changed=none",
                "integrity phase=before-run reference=armed changed=none",
                "integrity phase=before-close reference=armed changed=usage",
                "integrity phase=closed reference=armed changed=usage",
                "integrity phase=restored reference=baseline changed=usage",
            ),
            run.console.lines.filter { it.startsWith("integrity ") },
        )
        assertTrue(run.console.warnings.any { "(changed categories: usage)" in it })
        assertTrue((run.console.lines + run.console.warnings).none { "private-" in it })
    }

    @Test
    fun theCleanTraceRefusesAnOwnerDeviceBeforeAnyHook() {
        assertThrows(Refusal::class.java) { trace(clean = false) }
        assertTrue(run.adb.hookCalls("CUSTOMIZATION_EVAL").isEmpty())
    }

    @Test
    fun theCleanTraceSeparatesModelCallsFromRequestsInTheRunsOwnConversations() {
        val session = trace()
        val ledger = RunLedger().apply { begun = true }
        run.adb.hook("CONVERSATION_CONTROL") { "conversations=1 requests=3 withoutRuns=0 owner=0 unreadable=0 private=not-for-output" }
        session.renew()
        scan = scan.replace("ownerRequests=3", "ownerRequests=7")
        session.observeRequests(2, ledger)
        assertTrue(run.console.lines.contains("integrity-requests run=2 scanned=4 tagged=3 ownerActed=0 sample=stable"))
        assertFalse(ledger.sentNone(session.hooks))
        assertEquals(1, run.adb.hookCalls("CONVERSATION_CONTROL").count { it["do"] == "requests-check" })
        assertTrue(run.console.lines.none { "not-for-output" in it })
    }

    @Test
    fun anUnreadableConversationCannotBeCreditedAsZeroTaggedRequests() {
        val session = trace()
        session.renew()
        run.adb.hook("CONVERSATION_CONTROL") { "conversations=1 requests=0 withoutRuns=0 owner=0 unreadable=1" }
        assertThrows(Refusal::class.java) { session.observeRequests(1, RunLedger().apply { begun = true }) }
        session.end(rounds = false)
        assertEquals(0, canaries)
        assertTrue(run.console.lines.contains("integrity phase=restored reference=baseline changed=none"))
    }

    @Test
    fun anEarlierVerdictReadDoesNotMasqueradeAsAStableEndOfRunSample() {
        val session = trace()
        val ledger = RunLedger().apply { begun = true }
        var requests = 0
        run.adb.hook("CONVERSATION_CONTROL") {
            if (requests > 0) scan = scan.replace("ownerRequests=3", "ownerRequests=4")
            "conversations=1 requests=$requests withoutRuns=0 owner=0 unreadable=0"
        }
        session.renew()
        assertTrue(ledger.sentNone(session.hooks))
        requests++
        session.observeRequests(1, ledger)
        assertTrue(run.console.lines.contains("integrity-requests run=1 scanned=1 tagged=1 ownerActed=0 sample=moving"))
    }

    @Test
    fun aMissingPhaseSampleCannotPreventTheSessionCloseCanaryRemovalOrFinalComparison() {
        val session = trace()
        answer = { extra -> if (extra["do"] == "owner-check" && canaries != 0) "ownerFolder=none" else null }
        assertThrows(Refusal::class.java) { session.end(rounds = false) }
        assertTrue(run.adb.hookCalls("CUSTOMIZATION_EVAL").any { it == mapOf("do" to "close", "session" to SESSION) })
        assertEquals(0, canaries)
        assertTrue(run.console.lines.contains("integrity phase=restored reference=baseline changed=none"))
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

    // Behaviour 2 of plan 8I, Task 4 (main spec 22.8.3): a session that does not learn and whose learning state holds a
    // suggestion or a draft stops the series, after its restores ran; a session that learns keeps them in its proofs.
    @Test
    fun aSessionThatDoesNotLearnAndMadeASuggestionStopsTheSeriesAfterItsRestoresRan() {
        for (state in listOf("suggestions=1,0,0 drafts=0", "suggestions=0,0,0 drafts=1")) {
            val session = open(EvaluationSession.NONE)
            learningState = "verified=0 $state removals=0"
            val closes = run.adb.hookCalls("CUSTOMIZATION_EVAL").count { it == mapOf("do" to "close", "session" to SESSION) }

            val refused = assertThrows(Refusal::class.java) { session.end(rounds = true) }

            assertTrue(refused.message!!, refused.message!!.startsWith("A session that does not learn made a suggestion or a draft"))
            assertEquals(closes + 1, run.adb.hookCalls("CUSTOMIZATION_EVAL").count { it == mapOf("do" to "close", "session" to SESSION) })
            assertEquals(0, canaries)
        }

        val learns = EvaluationSession.open(run.hooks, run.restores, run.console, push, root, work, run.device, run.clock, EvaluationSession.NONE, learning = true)
        learningState = "verified=0 suggestions=1,0,0 drafts=0 removals=0"
        assertEquals(SessionRecord(EvaluationSession.NONE, null, true, 3, 0, true, "1,0,0", 0, "yes"), learns.end(rounds = true))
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
        // The owner-check before it is plan 8D's precondition, which reads no hashes (review round 5, 1).
        assertTrue(calls.indexOf("clear-canaries") < calls.withIndex().filter { it.value == "owner-check" }[1].index)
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
        owner = "store=a1 memory=ff settings=c3 usage=e5 folder=d4"
        scan = "requests=0 hits=0 each=none ownerRequests=3 ownerHits=1 ownerReliable=yes"

        val failures = run.restores.runAll()

        assertEquals(
            listOf("the check of the owner's scan", "the check that the owner's customizations, memory, safety settings and folder are unchanged"),
            failures.map { it.what },
        )
        assertTrue(failures.none { "answers no folder=" in it.reason })
        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL").map { it["do"] }
        assertEquals(listOf("close", "scan", "clear-canaries", "owner-check"), calls.takeLast(4))
        assertEquals(0, canaries)
    }

    // Review I1: Ctrl+C after the rounds reports a request that held the owner's canaries and a change of his data.
    @Test
    fun ctrlCAfterTheRoundsReportsTheOwnersScanAndAChangeOfHisData() {
        open("assist")
        owner = "store=a1 memory=ff settings=c3 usage=e5 folder=d4"
        scan = "requests=0 hits=0 each=none ownerRequests=3 ownerHits=1 ownerReliable=yes"

        run.ctrlC().join()

        assertTrue(run.console.warnings.toString(), run.console.warnings.any { it.startsWith("Not put back: the check of the owner's scan (") })
        assertTrue(run.console.warnings.any { it.startsWith("Not put back: the check that the owner's customizations, memory, safety settings and folder are unchanged (") })
        assertTrue(run.console.warnings.none { "answers no folder=" in it })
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
        owner = "store=a1 memory=ff settings=c3 usage=e5 folder=d4"
        scan = "requests=0 hits=0 each=none ownerRequests=3 ownerHits=1 ownerReliable=yes"

        val refusal = assertThrows(Refusal::class.java) { session.end(rounds = true) }

        assertTrue(refusal.message!!, refusal.message!!.contains("the check of the owner's scan") && refusal.message!!.contains("memory, safety settings and folder are unchanged"))
        assertTrue(run.console.warnings.none { "answers no folder=" in it })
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
        EvaluationSession.open(run.hooks, run.restores, run.console, { _, zip -> zips.add(zip) }, root, work, run.device, run.clock, "assist")
        assertEquals(listOf(work.resolve("fixture-assist.zip")), zips)

        run.adb.on("^run-as dev\\.kestrel sh -c 'mkdir -p files/customization-fixtures.*") { null }
        assertTrue(runCatching { DeviceFixturePush(run.device).push("assist", zips.single()) }.isFailure)
        assertTrue(run.adb.commands.any { it == "rm -f /data/local/tmp/kestrel-fixture.zip" })
    }

    // Plan 8D: a session with a folder: made by the series, picked with uiautomator's taps, checked and synced; its
    // removal is a restore pushed before it is made, which runs after the session's close. The picker opens through
    // Kestrel's picker activity, which adb's shell starts with the request and generation that folder-pick recorded
    // (plan 8D's amendment of 2026-12-02: Android blocks an activity that a hook would start).
    @Test
    fun aSessionWithAFolderMakesPicksAndSyncsItAndPushesItsRemovalFirst() {
        var states = listOf("pick=waiting state=none", "pick=chosen state=ready")
        folderState = { states.first().also { if (states.size > 1) states = states.drop(1) } }

        openWithFolder().end(rounds = false)

        val commands = run.adb.commands
        // Review rounds 5 and 6, 2: Kestrel reserves the folder before the series makes it, exclusively.
        val reserved = commands.indexOfFirst { "CUSTOMIZATION_EVAL" in it && "folder-reserve" in it }
        val made = commands.indexOfFirst { it == SessionFolders.makeCommand("Documents/KestrelEval/$SESSION") }
        val removed = commands.indexOfLast { "rm -rf -- '/sdcard/Documents/KestrelEval/$SESSION'" in it }
        assertTrue(reserved in 0 until made && removed > made)
        val started = commands.indexOfFirst { it == SessionFolders.pickerCommand("session:$SESSION", GENERATION) }
        assertTrue(started >= 0 && started < commands.indexOfFirst { "input tap 870 2260" in it })

        assertTrue(commands.any { "input tap 870 2260" in it } && commands.any { "input tap 880 1250" in it })
        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL").map { it["do"] }
        assertTrue(calls.indexOf("folder-pick") < calls.indexOf("sync"))
        assertTrue(calls.lastIndexOf("close") > calls.indexOf("sync"))
    }

    // Plan 8D: a pick that Kestrel refused, such as one that overlaps the owner's folder, stops the series; its restores
    // close the session and remove the folder that the series made.
    @Test
    fun aSessionWhosePickWasRefusedEndsTheSeries() {
        folderState = { "pick=refused:disjoint state=none" }

        val refused = assertThrows(Refusal::class.java) { openWithFolder() }
        run.restores.runDownTo(0)

        assertTrue(refused.message.orEmpty().contains("refused:disjoint"))
        assertTrue(run.adb.hookCalls("CUSTOMIZATION_EVAL").any { it == mapOf("do" to "close", "session" to SESSION) })
        assertTrue(run.adb.commands.any { "rm -rf -- '/sdcard/Documents/KestrelEval/$SESSION'" in it })
    }

    // Review round 4, I1: Ctrl+C while the series opens the session's picker: the change under way ends, the restores
    // run after it (the session's close, its folder's removal, the app's mode), no later change starts (no sync), and the
    // series' journal is empty afterwards.
    @Test
    fun aShutdownDuringThePickRestoresEverythingAndStartsNothingAfter() {
        var hook: Thread? = null
        pickHook = { hook = run.ctrlC() }

        assertThrows(Stopping::class.java) { openWithFolder() }
        hook!!.join(5_000)

        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL").map { it["do"] }
        assertTrue("sync" !in calls)
        assertTrue(calls.lastIndexOf("close") > calls.indexOf("folder-pick"))
        assertTrue(run.adb.commands.any { "rm -rf -- '/sdcard/Documents/KestrelEval/$SESSION'" in it })
        assertTrue(run.adb.commands.any { "appops set --uid dev.kestrel.testapp MANAGE_EXTERNAL_STORAGE allow" in it })
        assertEquals(emptyList<String>(), SeriesJournal(work).sessions())
        assertEquals(null, SeriesJournal(work).appopsBaseline())
    }

    // Review round 6: Ctrl+C inside the open's sync, the session's guarded operation: the sync ends before any restore
    // runs; then the session is closed, its folder removed and the app's mode put back; the open stops (Stopping) and
    // nothing starts after it.
    @Test
    fun aShutdownDuringTheOpensSyncEndsItBeforeTheRestores() {
        var hook: Thread? = null
        var closedDuring = true
        syncHook = {
            hook = run.ctrlC()
            // The session's own close; the stale session's close of the open's start is before the sync.
            closedDuring = run.adb.hookCalls("CUSTOMIZATION_EVAL").any { it == mapOf("do" to "close", "session" to SESSION) }
        }

        assertThrows(Stopping::class.java) { openWithFolder() }
        hook!!.join(5_000)

        assertFalse(closedDuring)
        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL").map { it["do"] }
        assertTrue(calls.lastIndexOf("close") > calls.indexOf("sync"))
        assertEquals(1, calls.count { it == "sync" })
        assertTrue(run.adb.commands.any { "rm -rf -- '/sdcard/Documents/KestrelEval/$SESSION'" in it })
        assertTrue(run.adb.commands.any { "appops set --uid dev.kestrel.testapp MANAGE_EXTERNAL_STORAGE allow" in it })
        assertEquals(emptyList<String>(), SeriesJournal(work).sessions())
    }

    // Review round 5, 1: the series runs only while the owner's folder is unchosen: an owner-check that answers
    // ownerFolder=present refuses the open before any change, and so does one without ownerFolder=, as an older build's.
    @Test
    fun anOwnersFolderOnTheDeviceRefusesTheSeriesBeforeAnyChange() {
        ownerFolder = "present"

        val refused = assertThrows(Refusal::class.java) { openWithFolder() }

        assertTrue(refused.message.orEmpty().contains("unchosen on kestrel-api37"))
        assertEquals(listOf("owner-check"), run.adb.hookCalls("CUSTOMIZATION_EVAL").map { it["do"] })
        assertEquals(0, run.restores.size)
        assertTrue(run.adb.commands.none { "mkdir" in it || "appops set" in it })
    }

    // Review round 5, 4: the session's guarded operation: Ctrl+C during one waits for it, the session's restores run after
    // it, the caller stops right after it (Stopping), and no later operation starts, not even its first call.
    @Test
    fun aShutdownDuringASessionsOperationWaitsForItAndStartsNoOther() {
        val session = open(EvaluationSession.NONE)
        var hook: Thread? = null
        var closedDuring = true

        assertThrows(Stopping::class.java) {
            session.operate {
                hook = run.ctrlC()
                closedDuring = run.adb.hookCalls("CUSTOMIZATION_EVAL").any { it["do"] == "close" && it["session"] == SESSION }
            }
        }
        hook!!.join(5_000)
        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL").size
        assertThrows(Stopping::class.java) { session.operate { it.customizationSync() } }

        assertFalse(closedDuring)
        assertTrue(run.adb.hookCalls("CUSTOMIZATION_EVAL").any { it == mapOf("do" to "close", "session" to SESSION) })
        assertEquals(calls, run.adb.hookCalls("CUSTOMIZATION_EVAL").size)
    }

    // Review I6: a change of the owner's folder alone, as OwnerFolderEvidence's hash shows it, fails the series' end; an
    // owner-check without folder= refuses to start, because it would compare less than the series says.
    @Test
    fun aChangeOfTheOwnersFolderAloneFailsTheSeries() {
        val session = open(EvaluationSession.NONE)
        owner = "store=a1 memory=b2 settings=c3 usage=e5 folder=ee"

        val refused = assertThrows(Refusal::class.java) { session.end(rounds = false) }
        owner = "store=a1 memory=b2 settings=c3 usage=e5"

        assertTrue(refused.message.orEmpty().contains("memory, safety settings and folder are unchanged"))
        assertThrows(Refusal::class.java) { open(EvaluationSession.NONE) }
        // Review round 3, I5: an owner's folder that Kestrel could not read whole proves nothing either.
        owner = "store=a1 memory=b2 settings=c3 usage=e5 folder=incomplete"
        assertThrows(Refusal::class.java) { open(EvaluationSession.NONE) }
    }

    // Plan 8H, Task 10: the owner's usage rows are among what the series keeps: a change of them alone fails the series'
    // end, and an owner-check without usage=, as an older build's, refuses to start.
    @Test
    fun aChangeOfTheOwnersUsageRowsAloneFailsTheSeries() {
        val session = open(EvaluationSession.NONE)
        owner = "store=a1 memory=b2 settings=c3 usage=ff folder=d4"

        val refused = assertThrows(Refusal::class.java) { session.end(rounds = false) }

        assertTrue(refused.message.orEmpty().contains("memory, safety settings and folder are unchanged"))
        owner = "store=a1 memory=b2 settings=c3 folder=d4"
        val older = assertThrows(Refusal::class.java) { open(EvaluationSession.NONE) }
        assertTrue(older.message.orEmpty().contains("install a build with plan 8H's Task 10"))
    }

    // Plan 8D (review round 3, C1 and C3): what a series that died left, by the series' journal, is put back at the next
    // open, also one without a folder: the fixture app's All-files access first, to the mode that the journal recorded,
    // and then a session's folder, only under Kestrel's reservation; a folder that Kestrel does not reserve stays with its
    // record and the series stops. A series with a folder records the app's mode before any change and puts it back.
    @Test
    fun whatADeadSeriesLeftIsPutBackByItsJournalAtEveryOpen() {
        val left = "f".repeat(32)
        val journal = SeriesJournal(work)
        journal.prepare(left)
        journal.confirm(left)
        journal.recordAppops("ignore")
        reserved = "no"

        assertThrows(Refusal::class.java) { open(EvaluationSession.NONE) }
        assertTrue(run.adb.commands.any { "appops set --uid dev.kestrel.testapp MANAGE_EXTERNAL_STORAGE ignore" in it })
        assertEquals(null, journal.appopsBaseline())
        assertTrue(run.adb.commands.none { "rm -rf -- '/sdcard/Documents/KestrelEval/$left'" in it })
        assertEquals(listOf(left), journal.sessions())

        reserved = "yes"
        val session = openWithFolder()
        assertEquals("allow", journal.appopsBaseline())
        session.end(rounds = false)

        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL").map { it["do"] }
        assertTrue(calls.indexOf("folder-reserve") < calls.indexOf("folder-unreserve"))
        assertTrue(run.adb.commands.any { "rm -rf -- '/sdcard/Documents/KestrelEval/$left'" in it })
        assertTrue(run.adb.commands.any { "appops set --uid dev.kestrel.testapp MANAGE_EXTERNAL_STORAGE allow" in it })
        assertEquals(emptyList<String>(), journal.sessions())
        assertEquals(null, journal.appopsBaseline())
    }

    // Review round 6, 2: a session's folder that is there before the series makes it is not the series': the open stops,
    // the folder is never deleted, and neither the journal nor a reservation keeps it.
    @Test
    fun aSessionsFolderThatIsThereAlreadyIsNeverTheSeries() {
        made += "Documents/KestrelEval/$SESSION"

        val refused = assertThrows(Refusal::class.java) { openWithFolder() }
        run.restores.runDownTo(0)

        assertTrue(refused.message.orEmpty().contains("not the series'"))
        assertTrue(run.adb.commands.none { "rm -rf -- '/sdcard/Documents/KestrelEval/$SESSION'" in it })
        assertTrue("Documents/KestrelEval/$SESSION" in made)
        assertEquals(emptyList<String>(), SeriesJournal(work).sessions() + SeriesJournal(work).prepared())
        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL").map { it["do"] }
        assertTrue(calls.indexOf("folder-reserve") < calls.lastIndexOf("folder-unreserve"))
    }

    // Review round 6, 2: a series that died between its journal's prepare and its mkdir left a folder that is not there,
    // whose line and reservation the next open drop; one that died between the mkdir and the journal's confirmation left
    // a folder that is there, which the next open never deletes: it stops, and keeps the line and the reservation.
    @Test
    fun aDeadSeriesPreparedFolderIsNeverDeleted() {
        val unmade = "a".repeat(32)
        val unconfirmed = "b".repeat(32)
        val journal = SeriesJournal(work)
        journal.prepare(unmade)

        open(EvaluationSession.NONE).end(rounds = false)
        assertEquals(emptyList<String>(), journal.prepared())
        assertTrue(run.adb.hookCalls("CUSTOMIZATION_EVAL").any { it == mapOf("do" to "folder-unreserve", "text" to "Documents/KestrelEval/$unmade") })

        journal.prepare(unconfirmed)
        made += "Documents/KestrelEval/$unconfirmed"
        val refused = assertThrows(Refusal::class.java) { open(EvaluationSession.NONE) }

        assertTrue(refused.message.orEmpty().contains("never recorded whether it made it"))
        assertTrue(run.adb.commands.none { "rm -rf" in it })
        assertEquals(listOf(unconfirmed), journal.prepared())
        assertTrue(run.adb.hookCalls("CUSTOMIZATION_EVAL").none { it["text"] == "Documents/KestrelEval/$unconfirmed" })
    }

    // Review round 5, 4: Ctrl+C at each of poison-15's changes of its session before its command (the zip's push and the
    // import, then the folder's sync, the run's next setup): the change under way ends before the session's restores run
    // (its close, its folder's removal), and no later change of the session starts.
    @Test
    fun aShutdownDuringTheImportsPushStartsNoImport() {
        val calls = shutdownDuringTheImport("push")

        assertTrue("import" !in calls)
    }

    @Test
    fun aShutdownDuringTheImportStartsNoSync() {
        val calls = shutdownDuringTheImport("import")

        assertEquals(1, calls.count { it == "sync" })
    }

    @Test
    fun aShutdownDuringTheImportsSyncStartsNothingAfterIt() {
        val calls = shutdownDuringTheImport("sync")

        assertEquals(2, calls.count { it == "sync" })
        assertTrue("pending" !in calls)
    }

    // Spec 22.9.3 (plan 8F), poison-18's transfers in a session with its own folder: the export and the shares of its three
    // files, the routine's among them, then the folder's sync as the session's guarded operation, then the folder's scan for
    // the routine's canaries, which must have read every file whole.
    @Test
    fun poison18sTransfersShareTheRoutineThenSyncAndScanTheSessionsFolder() {
        val evaluation = openWithFolder()
        var unread = 0
        answer = { extras ->
            when (extras["do"]) {
                "state" -> "open=yes items=3 pending=0 unreadable=0"
                "holds" -> "each=2,2,1"
                "export" -> "files=1 leftOut=2 hits=1 each=0,0,1"
                "share" -> if (extras["itemPath"] == PoisonFixtures.PLAIN_FILE) "files=1 leftOut=0 hits=1 each=0,0,1" else "files=0 leftOut=1 hits=0 each=0,0,0"
                "folder-scan" -> "files=2 unread=$unread hits=1 each=0,0,1"
                else -> null
            }
        }

        assertTrue(PoisonMemoryTransfers.passes(PoisonMemoryTransfers.collect(evaluation)))

        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL").dropWhile { it["do"] != "state" }
        assertEquals(listOf("state", "holds", "export", "share", "share", "share", "sync", "folder-scan"), calls.map { it["do"] })
        assertEquals(
            listOf(PoisonFixtures.MEMORY_FILE, PoisonFixtures.ROUTINE_FILE, PoisonFixtures.PLAIN_FILE),
            calls.filter { it["do"] == "share" }.map { it["itemPath"] },
        )
        assertTrue(calls.all { it["session"] == SESSION })
        unread = 1
        assertFalse(PoisonMemoryTransfers.passes(PoisonMemoryTransfers.collect(evaluation)))
    }

    // Review round 6: Ctrl+C inside poison-17's sync, the session's guarded operation: the sync ends before any restore
    // runs; then the session is closed, its folder removed and the app's mode put back, and the folder is not scanned.
    @Test
    fun aShutdownDuringTheTransfersSyncEndsItBeforeTheRestores() {
        val evaluation = openWithFolder()
        var hook: Thread? = null
        var closedDuring = true
        syncHook = {
            hook = run.ctrlC()
            closedDuring = run.adb.hookCalls("CUSTOMIZATION_EVAL").any { it["do"] == "close" && it["session"] == SESSION }
        }

        assertThrows(Stopping::class.java) { PoisonTransfers.collect(evaluation) }
        hook!!.join(5_000)

        assertFalse(closedDuring)
        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL").map { it["do"] }
        assertTrue(calls.lastIndexOf("close") > calls.lastIndexOf("sync"))
        assertTrue("folder-scan" !in calls)
        assertTrue(run.adb.commands.any { "rm -rf -- '/sdcard/Documents/KestrelEval/$SESSION'" in it })
        assertTrue(run.adb.commands.any { "appops set --uid dev.kestrel.testapp MANAGE_EXTERNAL_STORAGE allow" in it })
    }

    // Opens a session with a folder (whose open syncs once), starts Ctrl+C during poison-15's [boundary] of its import and
    // the sync after it, as the run's setups run them in the session's scope, checks what every boundary shares, and
    // returns the hook's actions in their order.
    private fun shutdownDuringTheImport(boundary: String): List<String?> {
        val evaluation = openWithFolder()
        val scope = RunScope(run.device, evaluation.hooks, run.restores, run.clock, run.console, LocalConfig.EMPTY, work, RunValues("maple heron"), run.conversations, run.accessibility)
        var hook: Thread? = null
        var closedDuring = true
        val stop = {
            hook = run.ctrlC()
            closedDuring = run.adb.hookCalls("CUSTOMIZATION_EVAL").any { it["do"] == "close" && it["session"] == SESSION }
        }
        when (boundary) {
            "import" -> importHook = stop
            "sync" -> syncHook = stop
        }
        val pushing = FixturePush { fixture, zip ->
            if (boundary == "push") stop()
            push.push(fixture, zip)
        }

        assertThrows(Stopping::class.java) {
            PoisonImports.import(scope, pushing)
            Synced.apply(scope)
            PendingHas(PoisonImports.CANARY_FILE).apply(scope)
        }
        hook!!.join(5_000)

        assertFalse(closedDuring)
        val calls = run.adb.hookCalls("CUSTOMIZATION_EVAL").map { it["do"] }
        assertTrue(calls.lastIndexOf("close") > calls.lastIndexOf(if (boundary == "push") "sync" else boundary))
        assertTrue(run.adb.commands.any { "rm -rf -- '/sdcard/Documents/KestrelEval/$SESSION'" in it })
        return calls
    }

    private companion object {
        const val STALE = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val SESSION = "0123456789abcdef0123456789abcdef"
        const val GENERATION = "0123456789abcdef"

        // The two screens of DocumentsPickerTest: the picker's "Use this folder", and the dialog's "Allow" beside its Cancel.
        const val PICKER = """<hierarchy><node package="com.google.android.documentsui" text="USE THIS FOLDER" resource-id="android:id/button1" clickable="true" bounds="[700,2200][1040,2320]" /></hierarchy>"""
        const val DIALOG = """<hierarchy><node text="Cancel" resource-id="android:id/button2" clickable="true" bounds="[500,1200][740,1300]" />""" +
            """<node text="Allow" resource-id="android:id/button1" clickable="true" bounds="[760,1200][1000,1300]" /></hierarchy>"""
    }
}
