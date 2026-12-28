package dev.kestrel.agent

import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.agent.guidance.InstructionFile
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.agent.guidance.ReplayOutcome
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.guidance.RunUse
import dev.kestrel.agent.loop.Limits
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.Gate
import dev.kestrel.agent.port.HandOverEnd
import dev.kestrel.agent.port.OcrLine
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.port.TaskLog
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.tools.Tools
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.SafetySettings
import dev.kestrel.screen.model.IntRect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What a run used and how it ended, for the learning loop (spec 22.8.2 and 22.6.2; plan 8H, Task 4, "Changes to the
 * design" 6, 7, 8, 11 and 23): the run's course where it ends, what a sent request held, and the recording at `Agent.end`.
 */
class RunUseTest {
    private val fail = call("fail", null, null, null, "reason" to "I stop here.")
    private val noEvidence = call("finish", null, null, null, "summary" to "Read it.", "evidence" to emptyList<Any>())
    private val unreachable = buildJsonObject { put("error", "Unreachable") }
    private val hmm = buildJsonObject { put("text", "Hmm.") }

    private fun finish(label: String, className: String? = null) = call(
        "finish", null, null, null, "summary" to "Read it.",
        "evidence" to listOf(mapOf("target" to listOfNotNull("label" to label, className?.let { "class" to it }).toMap())),
    )

    private fun tap(label: String, category: String = "reading") = call("tap", label, null, null, "reason" to "go on", "category" to category)

    private fun openApp(name: String) = call("open_app", null, null, null, "name" to name, "reason" to "open it")

    private fun Harness.use(): RunUse = guidance.uses.recorded.single()

    private suspend fun Harness.course(text: String, request: TaskRequest = TaskRequest(Harness.ID, text)): RunCourse {
        runCatching { run(request) }
        return use().course
    }

    private fun scoped(name: String, pattern: String) = FakeGuidance.file(name, Applies.Scoped(listOf(GuidanceScope.App(pattern))), "Notes for $name.\n")

    private fun paths(references: List<GuidanceReference>) = references.map { it.path }.toSet()

    private val anaChat get() = Screens.chat("Ana Petrović", "Hi")
    private val telegramChat = Screens.app("org.telegram.messenger", "Saved Messages", "Hello")
    private val darkTheme = Screens.settingsPage("Display", "Dark theme", false)

    // 1. Only a finish whose completion check passed is a verified run.
    @Test
    fun aFinishIsVerifiedOnlyAtTheFinishWhoseCheckPassed() = runTest {
        val passed = Harness(anaChat, listOf(noEvidence, finish("Hi")))
        assertEquals(EndReason.FINISHED, passed.run("Read Ana's chat").end)
        assertEquals(RunCourse.VERIFIED, passed.use().course)

        val refused = Harness(anaChat, listOf(noEvidence, unreachable))
        assertEquals(EndReason.PROVIDER, refused.run("Read Ana's chat").end)
        assertEquals(RunCourse.OUTSIDE, refused.use().course)
    }

    // 2. A routine's replay that finished the task counts the routine only: its standing block was made, but no request went.
    @Test
    fun aReplayThatFinishedTheTaskCountsOnlyTheRoutine() = runTest {
        val tea = Routine(
            name = "Tea",
            phrasings = listOf("start the 3 minute tea timer", "3 minute tea timer now", "time my tea for 3 minutes"),
            slots = emptyList(),
            steps = listOf(RoutineStep(Tools.SET_TIMER, arguments = buildJsonObject { put("seconds", 180); put("label", "tea") })),
        )
        val harness = Harness(Screens.chats(), listOf(fail)).apply {
            guidance.files = listOf(FakeGuidance.file("always", Applies.Always, "Be brief.\n"))
            guidance.memory = listOf(MemoryFile("memory/owner.md", "r-owner", "owner", Applies.Always, false, false, listOf(MemoryEntry.Note("I like green tea."), MemoryEntry.Fact("tea", "green"))))
            guidance.routines = listOf(FakeGuidance.pinned(tea))
            data.answer("set_timer", DataResult.Ok(emptyList()))
        }

        assertEquals(EndReason.FINISHED, harness.run("Start the 3 minute tea timer").end)

        assertTrue(harness.model.requests.isEmpty())
        val use = harness.use()
        assertEquals(RunCourse.REPLAYED, use.course)
        assertEquals(Triple("skills/tea/routine.json", "r-tea", ReplayOutcome.Replayed), use.routine!!.let { Triple(it.path, it.revision, it.outcome) })
        assertTrue(use.files.isEmpty())
        assertTrue(use.entries.isEmpty())
        assertTrue(use.skills.isEmpty())
    }

    // 3. The agent's own course failed: the model's fail, a finish that could not be verified, and stuck by the escalation.
    @Test
    fun theModelsFailAnUnverifiableFinishAndTheEscalationsStuckAreTheAgentsFailures() = runTest {
        assertEquals(RunCourse.AGENT_FAILED, Harness(Screens.chats(), listOf(fail)).course("Open Ana's chat"))

        val ocr = Harness(Screens.app("com.example.notes", "Notes"), listOf(call("look_closer", null, null, null, "reason" to "read it"), finish("Paid", "OCR")))
        ocr.eyes.lines = listOf(OcrLine("Paid", IntRect(40, 1500, 1040, 1600), 0.95))
        assertEquals(RunCourse.AGENT_FAILED, ocr.course("Check that the bill is paid"))
        assertEquals(EndReason.UNVERIFIED, ocr.reports.single().end)

        val declined = Harness(Screens.chat("Ana Petrović", "Hi"), List(6) { tap("Hi") })
        declined.owner.answers += Answer.No
        assertEquals(RunCourse.AGENT_FAILED, declined.course("Do something"))
        assertEquals(Limits.STUCK_QUESTION, declined.owner.asked.single().first)

        val refusedModel = ScriptedModel.INFO.copy(versatile = ScriptedModel.INFO.versatile.copy(unusable = "Choose the model by its own ID."))
        val endStuck = Harness(Screens.chats(), listOf(hmm, hmm), model = refusedModel)
        assertEquals(RunCourse.AGENT_FAILED, endStuck.course("Open Ana's chat"))
        assertEquals(EndReason.STUCK, endStuck.reports.single().end)
    }

    // 4. A provider's error, a model that the profile refuses and test mode's block are outside the agent's course.
    @Test
    fun aProvidersErrorAProfilesRefusalAndTestModesBlockAreOutside() = runTest {
        assertEquals(RunCourse.OUTSIDE, Harness(Screens.chats(), listOf(unreachable)).course("Open Ana's chat"))

        val refused = ScriptedModel.INFO.copy(lightweight = ScriptedModel.INFO.lightweight.copy(unusable = "Choose another model."))
        val noProfile = Harness(Screens.chats(), emptyList(), model = refused)
        assertEquals(RunCourse.OUTSIDE, noProfile.course("Open Ana's chat"))
        assertEquals(EndReason.MODEL_UNUSABLE, noProfile.reports.single().end)

        val testMode = Harness(
            Screens.chat("Ana Petrović", "Hi", typed = "I'm late"),
            listOf(tap("Send", "sending")),
            settings = AgentSettings(safety = SafetySettings(testMode = true), datamarking = false),
        )
        assertEquals(RunCourse.OUTSIDE, testMode.course("Send Ana a message that I'm late"))
        assertEquals(EndReason.TEST_MODE, testMode.reports.single().end)
    }

    // 5. The owner's stop and touch, a lock or a call before the finish, and Kestrel's screen or an agent-free app at the
    // finish are outside the agent's course.
    @Test
    fun theOwnersStopsAPauseAtTheFinishAndKestrelsScreenOrAnAgentFreeAppThereAreOutside() = runTest {
        val said = call("say", null, null, null, "text" to "Almost done.")
        fun finishing(onSay: Harness.() -> Unit, settings: AgentSettings? = null) =
            Harness(anaChat, listOf(said, finish("Hi")), settings = settings ?: AgentSettings(safety = SafetySettings(testMode = false), datamarking = false))
                .apply { owner.onSay = { onSay() } }

        val stopped = finishing({ throw TaskCancellation(EndReason.CANCELLED) })
        assertEquals(RunCourse.OUTSIDE, stopped.course("Read Ana's chat"))
        assertEquals(EndReason.CANCELLED, stopped.reports.single().end)

        val touched = finishing({ throw TaskCancellation(EndReason.INTERRUPTED, Interruption.TOUCH) })
        assertEquals(RunCourse.OUTSIDE, touched.course("Read Ana's chat"))

        val locked = Harness(anaChat, listOf(finish("Hi"))).apply { owner.gates += listOf(Gate.GO, Gate.RESUMED) }
        assertEquals(RunCourse.OUTSIDE, locked.course("Read Ana's chat"))
        assertEquals(EndReason.UNVERIFIED, locked.reports.single().end)

        val kestrel = finishing({ screen.current = Screens.app(AgentFreeApps.KESTREL, "Safety") })
        assertEquals(RunCourse.OUTSIDE, kestrel.course("Read Ana's chat"))
        assertEquals(EndReason.INTERRUPTED, kestrel.reports.single().end)

        val bank = AgentSettings(safety = SafetySettings(testMode = false), agentFree = AgentFreeApps(added = setOf("com.example.bank")), datamarking = false)
        val agentFree = finishing({ screen.current = Screens.app("com.example.bank", "Balance") }, bank)
        assertEquals(RunCourse.OUTSIDE, agentFree.course("Read Ana's chat"))
        assertEquals(EndReason.UNVERIFIED, agentFree.reports.single().end)
    }

    // 6. Play services' hand-over and a crashed app that stay, invalid calls and a pause at the limit are outside.
    @Test
    fun playServicesACrashedAppInvalidCallsAndAPauseAtTheLimitAreOutside() = runTest {
        val playServices = Harness(ScreenBuilder.screen(AgentFreeApps.PLAY_SERVICES) { text("Choose an account", 300) }, listOf(fail))
        playServices.owner.handOverEnds += List(3) { HandOverEnd.CONTINUED }
        assertEquals(RunCourse.OUTSIDE, playServices.course("Sign me in"))
        assertEquals(EndReason.STUCK, playServices.reports.single().end)

        val crashed = Harness(ScreenBuilder.screen("android", "Viber keeps stopping") { button("Close app", 300) }, listOf(fail))
        assertEquals(RunCourse.OUTSIDE, crashed.course("Open Ana's chat"))
        assertEquals(EndReason.STUCK, crashed.reports.single().end)

        val invalid = Harness(Screens.chats(), List(5) { hmm })
        assertEquals(RunCourse.OUTSIDE, invalid.course("Open Ana's chat"))
        assertEquals(EndReason.INVALID_CALLS, invalid.reports.single().end)

        val chats = Screens.chats()
        val atLimit = Harness(chats, List(4) { if (it % 2 == 0) tap("Ana Petrović") else tap("Navigate up") }).apply {
            screen.onTap("Ana Petrović", anaChat)
            screen.onTap("Navigate up", chats)
        }
        assertEquals(RunCourse.OUTSIDE, atLimit.course("Keep going", TaskRequest(Harness.ID, "Keep going", limits = GoalLimits(replies = 2))))
        assertEquals(EndReason.PAUSED_AT_LIMIT, atLimit.reports.single().end)
    }

    // 7. A scoped file is present only once a request that holds it went; a memory file's guidance is never a file.
    @Test
    fun aScopedFileIsPresentOnlyFromTheRequestAfterItsStep() = runTest {
        val telegram = scoped("telegram", "org.telegram.*")
        val telegramMemory = MemoryFile("memory/telegram.md", "r-memory", "telegram", Applies.Scoped(listOf(GuidanceScope.App("org.telegram.*"))), false, false, listOf(MemoryEntry.Note("Saved Messages is mine.")))
        fun harness(limits: GoalLimits) = Harness(Screens.chats(), listOf(tap("Ana Petrović"), fail)).apply {
            guidance.files = listOf(telegram)
            guidance.memory = listOf(telegramMemory)
            screen.onTap("Ana Petrović", telegramChat)
            owner.answers += Answer.No
        } to TaskRequest(Harness.ID, "Read my chats", limits = limits)

        val (followed, request) = harness(GoalLimits())
        followed.run(request)
        assertEquals(listOf(telegram.reference), followed.use().files)
        assertEquals(listOf("memory/telegram.md" to 0), followed.use().entries.map { it.path to it.index })

        val (ended, atLimit) = harness(GoalLimits(replies = 1))
        assertEquals(EndReason.STOPPED_AT_LIMIT, ended.run(atLimit).end)
        assertTrue(ended.use().files.isEmpty())
        assertTrue(ended.use().entries.isEmpty())
    }

    // 8. The entries that a sent request held or Kestrel's code resolved, each by its position in its file's entries.
    @Test
    fun theEntriesThatWerePresentAreThoseThatARequestHeldOrAnAliasResolved() = runTest {
        val facts = MemoryFile(
            "memory/facts.json", "r-facts", "facts", Applies.Always, false, true,
            listOf(MemoryEntry.Fact("gate code", "blue"), MemoryEntry.Fact("wifi", "kestrel-net"), MemoryEntry.Alias("mom", "contact Mama")),
        )
        val owner = MemoryFile("memory/owner.md", "r-owner", "owner", Applies.Always, false, false, listOf(MemoryEntry.Note("I like tea.")))
        val telegram = MemoryFile(
            "memory/telegram.md", "r-telegram", "telegram", Applies.Scoped(listOf(GuidanceScope.App("org.telegram.*"))), false, false,
            listOf(MemoryEntry.Fact("gate code", "red"), MemoryEntry.Note("Saved Messages is mine.")),
        )
        val viber = MemoryFile("memory/viber.md", "r-viber", "viber", Applies.Scoped(listOf(GuidanceScope.App("com.viber.voip"))), false, false, listOf(MemoryEntry.Note("Viber stickers are off.")))
        val harness = Harness(
            telegramChat,
            listOf(
                call("find_contact", null, null, null, "name" to "mom"),
                call("memory", null, null, null, "action" to "recall", "query" to "viber stickers"),
                fail,
            ),
        ).apply {
            guidance.memory = listOf(facts, owner, telegram, viber)
            data.answer("find_contact", DataResult.Ok(listOf(DataLine("contact 1", listOf(DataField("name", "Mama"))))))
        }

        harness.run("What is the gate code?")

        assertEquals(
            setOf(Triple("memory/facts.json", "r-facts", 0), Triple("memory/facts.json", "r-facts", 2), Triple("memory/owner.md", "r-owner", 0), Triple("memory/telegram.md", "r-telegram", 1), Triple("memory/viber.md", "r-viber", 0)),
            harness.use().entries.map { Triple(it.path, it.revision, it.index) }.toSet(),
        )
        assertEquals(5, harness.use().entries.size)
    }

    // 9. A skill loaded by name, one started with `/` and one of which only a linked file was loaded are present; one that
    // the index only lists is not.
    @Test
    fun theSkillsThatWereLoadedStartedOrHadAFileLoadedArePresentAndAListedOneIsNot() = runTest {
        val travel = FakeGuidance.skill("travel", "Trips and flights.", "Book the cheapest flight.")
        val own = FakeGuidance.skill("own", "The owner's own steps.", "Do it my way.", modelInvocable = false)
        val docs = FakeGuidance.skill("docs", "Documents.", "See the guide.", links = listOf("guide.md"))
        val listed = FakeGuidance.skill("listed", "Only listed.", "Never loaded.")
        val harness = Harness(Screens.chats(), listOf(call("skill", null, null, null, "name" to "travel"), call("skill", null, null, null, "name" to "docs", "file" to "guide.md"), fail)).apply {
            guidance.skills = listOf(travel, own, docs, listed)
            guidance.skillTexts = mapOf(FakeGuidance.linkRevision("docs", "guide.md") to "Read the guide.")
        }

        harness.run(TaskRequest(Harness.ID, "Do it", skill = "own"))

        assertTrue(harness.requestText(0).contains("listed"))
        assertEquals(
            setOf(GuidanceReference(travel.path, travel.revision), GuidanceReference(own.path, own.revision), GuidanceReference(docs.path, docs.revision)),
            harness.use().skills.toSet(),
        )
        assertEquals(3, harness.use().skills.size)
    }

    // 10. The apps in whose windows a tap, a typing, a scroll or a back acted, not an app that open_app only opened, nor a
    // data step's.
    @Test
    fun theActedAppsAreThoseWhereAStepActedOnTheScreen() = runTest {
        val chats = Screens.chats()
        val inbox = Screens.app(Screens.MAIL, "Inbox")
        var opened = 0
        val harness = Harness(
            inbox,
            listOf(
                call("back", null, null, null, "reason" to "leave the inbox"),
                tap("Dark theme", "ordinary_settings"),
                openApp("Kestrel fixtures"),
                call("scroll", null, null, null, "direction" to "down", "reason" to "see more", "category" to "reading"),
                tap("Ana Petrović"),
                call("type_text", "Type a message…", null, null, "text" to "Hi there", "reason" to "write it", "category" to "typing_request"),
                openApp("Telegram"),
                call("find_contact", null, null, null, "name" to "Ana"),
                fail,
            ),
        ).apply {
            screen.on({ action, _ -> action is ScreenAction.Global }) { darkTheme }
            screen.on({ action, _ -> action is ScreenAction.Launch }) { if (opened++ == 0) chats else telegramChat }
            screen.onTap("Ana Petrović", anaChat)
            data.answer("find_contact", DataResult.Ok(listOf(DataLine("contact 1", listOf(DataField("name", "Ana Petrović"))))))
        }

        harness.run("Tidy up my phone and write Hi there to Ana")

        assertEquals(listOf("find_contact"), harness.data.calls)
        assertEquals(setOf(Screens.MAIL, "com.android.settings", Screens.MESSENGER), harness.use().actedApps)
    }

    // 13. Spec 22.8.2's multi-app run: a run that loads a skill, acts in the messenger with its app file present, opens
    // Settings and acts there, and fails uses both app files, a third app's file that the request named, and the skill,
    // and acted in the messenger and Settings only.
    @Test
    fun aMultiAppRunThatFailsUsesItsAppFilesItsSkillAndTheAppsWhereItActed() = runTest {
        val messenger = scoped("messenger", Screens.MESSENGER)
        val settings = scoped("settings", "com.android.settings")
        val gmail = scoped("gmail", Screens.MAIL)
        val viber = scoped("viber", "com.viber.voip")
        val dark = FakeGuidance.skill("dark", "Dark theme everywhere.", "Turn on the dark theme.")
        val harness = Harness(
            Screens.chats(),
            listOf(call("skill", null, null, null, "name" to "dark"), tap("Ana Petrović"), openApp("Settings"), tap("Dark theme", "ordinary_settings"), fail),
        ).apply {
            guidance.files = listOf(messenger, settings, gmail, viber)
            guidance.skills = listOf(dark)
            screen.onTap("Ana Petrović", anaChat)
            screen.onOpen(darkTheme)
        }

        assertEquals(EndReason.FAILED_BY_MODEL, harness.run("Turn on the dark theme and tell Ana in Kestrel fixtures, not by Gmail").end)

        val use = harness.use()
        assertEquals(RunCourse.AGENT_FAILED, use.course)
        assertEquals(paths(listOf(messenger, settings, gmail).map(InstructionFile::reference)), paths(use.files))
        assertEquals(3, use.files.size)
        assertEquals(listOf(GuidanceReference(dark.path, dark.revision)), use.skills)
        assertEquals(setOf(Screens.MESSENGER, "com.android.settings"), use.actedApps)
        assertNull(use.routine)
    }

    // 14. Agent.end records one use on every path, a cancellation and Kestrel's error included; a recorder that throws
    // changes neither the report nor the end.
    @Test
    fun theEndRecordsOneUseOnEveryPathAndARecorderThatThrowsChangesNothing() = runTest {
        val failed = Harness(Screens.chats(), listOf(fail))
        failed.run("Open Ana's chat")
        assertEquals(RunCourse.AGENT_FAILED, failed.use().course)

        val touched = Harness(Screens.chats(), listOf(call("say", null, null, null, "text" to "Reading.")))
        touched.owner.onSay = { throw TaskCancellation(EndReason.INTERRUPTED, Interruption.TOUCH) }
        assertTrue(runCatching { touched.run("Read my chats") }.exceptionOrNull() is TaskCancellation)
        assertEquals(RunCourse.OUTSIDE, touched.use().course)

        val broken = Harness(Screens.chats(), listOf(tap("Ana Petrović")))
        broken.screen.outcome = { throw IllegalStateException("broken screen") }
        assertTrue(runCatching { broken.run("Open Ana's chat") }.exceptionOrNull() is IllegalStateException)
        assertEquals(EndReason.KESTREL_ERROR, broken.reports.single().end)
        assertEquals(RunCourse.OUTSIDE, broken.use().course)

        val throwing = Harness(Screens.chats(), listOf(fail))
        throwing.guidance.uses.onRecord = { throw IllegalStateException("The test's store failed") }
        val report = throwing.run("Open Ana's chat")
        assertEquals(EndReason.FAILED_BY_MODEL, report.end)
        assertEquals("I stop here.", report.detail)
        assertEquals(listOf("uses: java.lang.IllegalStateException"), throwing.log.texts(TaskLog.Kind.ERROR))
        assertEquals(TaskLog.Kind.END, throwing.log.entries.last().first)
    }

    // 15. A recorder that blocks its thread and never suspends does not hold back the report past the bound, which the
    // test's clock measures: the recording runs on a thread of its own, as Kestrel's does. The recorder's wait has a limit
    // of its own, so that a recording on the run's own thread fails the test instead of hanging it (Task 4's review, M2).
    @Test
    fun aRecorderThatNeverReturnsDoesNotHoldBackTheReportPastTheBound() = runTest {
        val harness = Harness(Screens.chats(), listOf(fail))
        val held = CountDownLatch(1)
        harness.guidance.uses.onRecord = { check(held.await(HELD_SECONDS, TimeUnit.SECONDS)) { "The recording held the run's own thread" } }
        try {
            val reports = mutableListOf<TaskReport>()
            Agent(harness.ports, harness.settings, UseRecordings(Dispatchers.IO)).run(TaskRequest(Harness.ID, "Open Ana's chat")) { reports += it }

            assertEquals(EndReason.FAILED_BY_MODEL, reports.single().end)
            assertEquals(Agent.RECORD_BOUND_MILLIS, testScheduler.currentTime)
            assertEquals(listOf("uses: ${Agent.TIMED_OUT}"), harness.log.texts(TaskLog.Kind.ERROR))
            assertEquals(TaskLog.Kind.END, harness.log.entries.last().first)
        } finally {
            held.countDown()
        }
    }

    // 16. A recording that suspends past the bound is cancelled there (Task 4's review, M1): nothing is recorded, the report
    // comes at the bound, and the log says that it timed out.
    @Test
    fun aRecordingPastTheBoundIsCancelledAndRecordsNothing() = runTest {
        val harness = Harness(Screens.chats(), listOf(fail))
        var cancelled = false
        harness.guidance.uses.onRecord = {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        val reports = mutableListOf<TaskReport>()

        Agent(harness.ports, harness.settings, UseRecordings(StandardTestDispatcher(testScheduler))).run(TaskRequest(Harness.ID, "Open Ana's chat")) { reports += it }
        runCurrent()

        assertEquals(EndReason.FAILED_BY_MODEL, reports.single().end)
        assertEquals(Agent.RECORD_BOUND_MILLIS, testScheduler.currentTime)
        assertTrue(cancelled)
        assertTrue(harness.guidance.uses.recorded.isEmpty())
        assertEquals(listOf("uses: ${Agent.TIMED_OUT}"), harness.log.texts(TaskLog.Kind.ERROR))
    }

    // 17. A recording that blocks its thread past the bound, as the store's write in its transaction does, is cancelled at
    // the bound but goes on until its write returns, and the app's recordings count it until then (gate 8H-3), so that the
    // device tests' OwnerStoreGuard does not put the owner's rows back while the write still runs.
    @Test
    fun aRecordingThatBlocksPastTheBoundRunsUntilItsWriteReturns() = runTest {
        val harness = Harness(Screens.chats(), listOf(fail))
        val entered = CountDownLatch(1)
        val held = CountDownLatch(1)
        harness.guidance.uses.onRecord = {
            entered.countDown()
            check(held.await(BLOCKED_SECONDS, TimeUnit.SECONDS)) { "The recording held the run's own thread" }
        }
        val recordings = UseRecordings(Dispatchers.IO)
        val reports = mutableListOf<TaskReport>()
        // The bound is the test's virtual time, which passes at once when nothing else is due, also while Dispatchers.IO has
        // not started the recording yet; its cancel then ends a recording that never began, which writes nothing. This
        // coroutine keeps the virtual clock where it is until the recording has entered its write, so that the bound passes
        // during the write, as on a phone; the run takes no virtual time before its recording (test 15).
        launch {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(BLOCKED_SECONDS)
            while (!entered.await(0, TimeUnit.MILLISECONDS)) {
                check(System.nanoTime() < deadline) { "The recording did not start" }
                yield()
            }
        }
        try {
            Agent(harness.ports, harness.settings, recordings).run(TaskRequest(Harness.ID, "Open Ana's chat")) { reports += it }

            assertEquals(EndReason.FAILED_BY_MODEL, reports.single().end)
            assertEquals(listOf("uses: ${Agent.TIMED_OUT}"), harness.log.texts(TaskLog.Kind.ERROR))
            assertEquals("The recording entered its write before the bound", 0L, entered.count)
            assertTrue(recordings.running)
        } finally {
            held.countDown()
        }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(ENDED_SECONDS)
        while (recordings.running && System.nanoTime() < deadline) Thread.sleep(10)
        assertFalse(recordings.running)
    }

    private companion object {
        // How long the blocking recorder of test 15 waits at most; far past the bound, which the test's clock measures.
        const val HELD_SECONDS = 30L

        // How long the blocked write of test 17 waits at most for its release, on the real clock, so that a recording on
        // the run's own thread fails the test instead of hanging it, and how long the test then waits for that write to end.
        const val BLOCKED_SECONDS = 30L
        const val ENDED_SECONDS = 10L
    }
}
