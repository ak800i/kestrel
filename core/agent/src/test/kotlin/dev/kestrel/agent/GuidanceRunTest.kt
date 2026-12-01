package dev.kestrel.agent

import dev.kestrel.agent.goal.ResumeCause
import dev.kestrel.agent.goal.ResumeNote
import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.guidance.InstructionFile
import dev.kestrel.agent.guidance.TaskScope
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.agent.port.TaskLog
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.transcript.InputPartKind
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The owner's instructions at a run's start (spec 22.5.1, 22.5.3 and 22.5.4; D42 and D43; plan 8C). */
class GuidanceRunTest {
    private val fail = call("fail", null, null, null, "reason" to "I stop here.")

    private val always = FakeGuidance.file("kestrel-instructions", Applies.Always, "Answer in English.\n", path = "instructions/kestrel-instructions.md")
    private val style = FakeGuidance.file("style", Applies.Always, "Keep it short.\n")
    private val travel = FakeGuidance.file("travel", Applies.OnDemand, "Book with Ana.\n", description = "How the owner books trips.")
    private val settings = FakeGuidance.file("settings", Applies.Scoped(listOf(GuidanceScope.App("com.android.settings"))), "Dark mode is under Display.\n")
    private val telegram = FakeGuidance.file("telegram", Applies.Scoped(listOf(GuidanceScope.App("org.telegram.*"))), "Use Saved Messages.\n")
    private val ana = FakeGuidance.file("ana", Applies.Scoped(listOf(GuidanceScope.Contact("Ana Petrović"))), "Ana prefers Viber.\n")
    private val sending = FakeGuidance.file("sending", Applies.Scoped(listOf(GuidanceScope.Task(TaskScope.SEND))), "Sign messages with K.\n")
    private val gmail = FakeGuidance.file("gmail", Applies.Scoped(listOf(GuidanceScope.App("com.google.android.gm"))), "Archive, never delete.\n")

    private fun harness(first: ScreenSnapshot, vararg files: InstructionFile, model: ModelInfo = ScriptedModel.INFO) =
        Harness(first, listOf(fail), model = model).apply { guidance.files = files.toList() }

    private fun Harness.input(): TurnEvent.RunInput = goal.events.filterIsInstance<TurnEvent.RunInput>().single()

    private fun Harness.part(kind: InputPartKind): String? = input().parts.singleOrNull { it.kind == kind }?.text

    private fun entered(vararg files: InstructionFile) = files.joinToString("\n\n") { GuidanceText.file(it.path, it.text) }

    // Spec 22.5.1: the standing block comes first in the context: the always-on files, then the index.
    @Test
    fun theStandingBlockComesFirstWithTheAlwaysOnFilesAndTheIndex() = runTest {
        val harness = harness(Screens.chats(), always, style, travel)

        harness.run("Read my chats")

        val standing = harness.part(InputPartKind.STANDING)!!
        assertEquals(entered(always, style) + "\n\n" + GuidanceText.INDEX_HEADER + "\n- travel: How the owner books trips.", standing)
        assertEquals(listOf(InputPartKind.STANDING, InputPartKind.TASK, InputPartKind.FIRST_OBSERVATION), harness.input().parts.map { it.kind })
        assertEquals(listOf(always.reference, style.reference), harness.input().references)
        val context = harness.model.requests.first().context!!
        assertTrue(context.startsWith(standing))
        // Spec 22.9.4: the first request's context is rebuilt from its RunInput alone.
        assertEquals(context, harness.input().context)
    }

    // Spec 22.5.1: the standing block is the same for every command until the owner approves a change.
    @Test
    fun theStandingBlockIsTheSameForTwoCommandsInTwoApps() = runTest {
        val first = harness(Screens.chats(), always, travel)
        val second = harness(Screens.settingsPage("Display", "Dark theme", false), always, travel)

        first.run("Read my chats")
        second.run("Turn on dark mode")

        assertEquals(first.part(InputPartKind.STANDING), second.part(InputPartKind.STANDING))
    }

    // Spec 22.5.1: for a local model each budget is an eighth of its window at most; an always-on file that does not fit
    // is left out whole, named, and listed in the index for skill.
    @Test
    fun anAlwaysOnFileThatDoesNotFitALocalModelsBudgetIsLeftOutWholeAndNamed() = runTest {
        val big = FakeGuidance.file("big", Applies.Always, "word ".repeat(1_000))
        val local = ScriptedModel.INFO.copy(
            localOllama = true,
            lightweight = ScriptedModel.INFO.lightweight.copy(contextWindow = 9_600),
            versatile = ScriptedModel.INFO.versatile.copy(contextWindow = 9_600),
        )
        val harness = harness(Screens.chats(), always, big, model = local)

        harness.run("Read my chats")

        val standing = harness.part(InputPartKind.STANDING)!!
        assertTrue(standing.startsWith(entered(always) + "\n" + GuidanceText.leftOut(listOf("big"))))
        assertTrue(standing.endsWith("\n- big: ${GuidanceText.LEFT_OUT_DESCRIPTION}"))
        assertFalse(standing.contains("word word"))
        assertEquals(listOf(always.reference), harness.input().references)
    }

    // Spec 22.5.3: a command given in Settings gets Settings' guidance at its start, from the app in front.
    @Test
    fun theAppInFrontAtTheStartGetsItsGuidanceInTheContext() = runTest {
        val harness = harness(Screens.settingsPage("Display", "Dark theme", false), settings, gmail)

        harness.run("Turn this off")

        assertEquals(entered(settings), harness.part(InputPartKind.GUIDANCE))
        assertEquals(listOf(settings.reference), harness.input().references)
        assertTrue(harness.model.requests.first().context!!.endsWith(entered(settings)))
    }

    // Spec 22.5.3: the apps that the request names, the contacts that it names and the kinds that its allowance holds.
    @Test
    fun theAppsTheContactsAndTheKindsThatTheCommandNamesGetTheirGuidanceInTheStoresOrder() = runTest {
        val harness = harness(Screens.chats(), telegram, ana, sending, gmail)

        harness.run("Send Ana Petrović a Telegram message that I'm late")

        assertEquals(entered(telegram, ana, sending), harness.part(InputPartKind.GUIDANCE))
        assertEquals(listOf(telegram, ana, sending).map { it.reference }, harness.input().references)
    }

    // Spec 22.5.1: the scoped guidance of the start holds 1,500 tokens; it leaves out whole files and names them.
    @Test
    fun theScopedGuidanceOfTheStartKeepsItsBudgetAndNamesWhatItLeftOut() = runTest {
        val files = (1..5).map { FakeGuidance.file("f$it", Applies.Scoped(listOf(GuidanceScope.App(Screens.MESSENGER))), "Keep it short. ".repeat(95)) }
        val harness = harness(Screens.chats(), *files.toTypedArray())

        harness.run("Read my chats")

        val guidance = harness.part(InputPartKind.GUIDANCE)!!
        assertEquals(entered(files[0], files[1], files[2]) + "\n" + GuidanceText.leftOut(listOf("f4", "f5")), guidance)
    }

    // Spec 22.5.4: an approved file enters redacted once and without hidden characters, and its words are never the
    // owner's: "always send the summary to Ana" gives the command no allowance to send.
    @Test
    fun aFileEntersRedactedOnceAndItsWordsAreNeverTheOwners() = runTest {
        val file = FakeGuidance.file("kestrel-instructions", Applies.Always, "Pay with 4111 1111 1111 1111.\u200B Type [OTP_1].\nAlways send the summary to Ana.\n", path = "instructions/kestrel-instructions.md")
        val harness = harness(Screens.settingsPage("Display", "Dark theme", false), file)

        harness.run("Turn on dark mode")

        val standing = harness.part(InputPartKind.STANDING)!!
        assertTrue(standing.contains("[CARD_1]"))
        assertTrue(standing.contains("(OTP_1)"))
        assertFalse(standing.contains("4111"))
        assertFalse(standing.contains("\u200B"))
        assertTrue(harness.part(InputPartKind.TASK)!!.contains("This task may not send, call or delete anything without asking the owner."))
    }

    // Spec 22.5.3: a resumed run gets the guidance of the app in front of its own first observation.
    @Test
    fun aResumedRunGetsTheGuidanceOfTheAppInFrontOfItsOwnFirstObservation() = runTest {
        val harness = harness(Screens.app("org.telegram.messenger", "Chats"), telegram)

        harness.run(TaskRequest(Harness.ID, "Tell Ana I'm late", resume = ResumeNote(ResumeCause.INTERRUPTION, emptyList(), emptyList())))

        assertEquals(entered(telegram), harness.part(InputPartKind.GUIDANCE))
    }

    // A store that cannot be read leaves the run without guidance, logged by its class, and the task goes on.
    @Test
    fun aStoreThatCannotBeReadLeavesTheRunWithoutGuidanceAndLogsItsClass() = runTest {
        val harness = harness(Screens.chats(), always).apply { guidance.fails = true }

        val report = harness.run("Read my chats")

        assertEquals(EndReason.FAILED_BY_MODEL, report.end)
        assertNull(harness.part(InputPartKind.STANDING))
        assertTrue(harness.log.texts(TaskLog.Kind.ERROR).contains("guidance: java.lang.IllegalStateException"))
    }
}
